package com.olyxit.mellow

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.olyxit.mellow.shared.connect.HealthRead
import com.olyxit.mellow.shared.connect.HealthSample
import com.olyxit.mellow.shared.model.DataSource
import java.lang.ref.WeakReference
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "MellowHealth"

/**
 * Reads steps, active calories, sleep and weight from Health Connect, bucketed like the iOS
 * HealthKit bridge. [MainActivity] calls [register] so the permission screen can be shown.
 */
object AndroidHealthConnect {

    private const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
    private const val PREFS = "mellow_health_connect"
    private const val KEY_ASKED = "asked_permissions"
    private const val KEY_STORE_OPENED = "store_opened"

    private val STEPS = HealthPermission.getReadPermission(StepsRecord::class)
    private val CALORIES = HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)
    private val SLEEP = HealthPermission.getReadPermission(SleepSessionRecord::class)
    private val WEIGHT = HealthPermission.getReadPermission(WeightRecord::class)

    /** Read-only, and exactly what is declared in the manifest. */
    val permissions: Set<String> = linkedSetOf(STEPS, CALORIES, SLEEP, WEIGHT)

    private val names = mapOf(STEPS to "steps", CALORIES to "active calories", SLEEP to "sleep", WEIGHT to "weight")

    private var launcherRef = WeakReference<ActivityResultLauncher<Set<String>>>(null)
    private var pending: CompletableDeferred<Set<String>>? = null

    /** Must run in the activity's onCreate (before it starts), as activity results require. */
    fun register(activity: ComponentActivity) {
        val launcher = activity.registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            pending?.complete(granted)
            pending = null
        }
        launcherRef = WeakReference(launcher)
    }

    private fun status(context: Context): Int =
        runCatching { HealthConnectClient.getSdkStatus(context, PROVIDER_PACKAGE) }.getOrDefault(HealthConnectClient.SDK_UNAVAILABLE)

    /**
     * True where Health Connect is usable, and also where it only needs installing or updating
     * (Android 13 and below): the choice still shows, and [read] explains what to do.
     */
    fun available(context: Context?): Boolean {
        context ?: return false
        val status = status(context)
        return status == HealthConnectClient.SDK_AVAILABLE || status == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED
    }

    /** Never throws: every failure becomes [HealthRead.message]. */
    suspend fun read(context: Context?, days: Int): HealthRead {
        context ?: return HealthRead(emptyList(), "Health data is not available on this device.")
        return try {
            readChecked(context.applicationContext, days.coerceAtLeast(1))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Health Connect read failed", e)
            HealthRead(emptyList(), "Health Connect could not be read: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun readChecked(context: Context, days: Int): HealthRead {
        when (status(context)) {
            HealthConnectClient.SDK_AVAILABLE -> Unit
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                openStoreOnce(context)
                return HealthRead(
                    emptyList(),
                    "Health Connect needs to be installed or updated from the Play Store. Once it is, come back and Mellow will read from it."
                )
            }
            else -> return HealthRead(emptyList(), "Health data is not available on this device.")
        }

        val client = HealthConnectClient.getOrCreate(context)
        var granted = client.permissionController.getGrantedPermissions().intersect(permissions)
        if (granted != permissions) {
            granted = granted + requestOnce(context, permissions - granted)
        }
        if (granted.isEmpty()) {
            return HealthRead(emptyList(), "Mellow is not allowed to read Health Connect. You can allow it in Health Connect → App permissions → Mellow.")
        }

        val zone = ZoneId.systemDefault()
        val end = Instant.now()
        val start = HealthConnectMapping.windowStart(end, days, zone)
        val samples = ArrayList<HealthSample>()
        val problems = ArrayList<String>()

        suspend fun attempt(permission: String, block: suspend () -> List<HealthSample>) {
            if (permission !in granted) return
            try {
                samples += block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Reading ${names[permission]} failed", e)
                problems += "${names[permission]}: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        attempt(STEPS) {
            hourly(client, start, end, zone, DataSource.HEALTH_STEPS) { it[StepsRecord.COUNT_TOTAL]?.toDouble() }
        }
        attempt(CALORIES) {
            hourly(client, start, end, zone, DataSource.HEALTH_CALORIES) { it[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories }
        }
        attempt(WEIGHT) {
            val readings = readAll(client, WeightRecord::class, start, end).map { it.time to it.weight.inKilograms }
            HealthConnectMapping.latestPerDay(readings, zone)
        }
        attempt(SLEEP) {
            val sessions = readAll(client, SleepSessionRecord::class, HealthConnectMapping.sleepQueryStart(start), end)
            val stretches = sessions.flatMap { session ->
                HealthConnectMapping.asleepStretches(
                    session.startTime,
                    session.endTime,
                    session.stages.map { HealthConnectMapping.Stage(it.startTime, it.endTime, it.stage in ASLEEP_STAGES) }
                )
            }
            HealthConnectMapping.sleepByDay(stretches, start, zone)
        }

        val parts = ArrayList<String>()
        if (problems.isNotEmpty()) parts += problems.joinToString("; ")
        val missing = permissions - granted
        if (missing.isNotEmpty()) {
            val list = missing.mapNotNull { names[it] }.joinWithOr()
            parts += "Mellow cannot read $list. You can allow ${if (missing.size == 1) "it" else "them"} in Health Connect → App permissions → Mellow."
        }
        if (samples.isEmpty() && parts.isEmpty()) {
            parts += "No health data was found in Health Connect for the last $days days."
        }
        return HealthRead(samples, parts.takeIf { it.isNotEmpty() }?.joinToString(" "))
    }

    private val ASLEEP_STAGES = setOf(
        SleepSessionRecord.STAGE_TYPE_SLEEPING,
        SleepSessionRecord.STAGE_TYPE_LIGHT,
        SleepSessionRecord.STAGE_TYPE_DEEP,
        SleepSessionRecord.STAGE_TYPE_REM
    )

    private suspend fun hourly(
        client: HealthConnectClient,
        start: Instant,
        end: Instant,
        zone: ZoneId,
        source: DataSource,
        value: (androidx.health.connect.client.aggregate.AggregationResult) -> Double?
    ): List<HealthSample> {
        val metric = if (source == DataSource.HEALTH_STEPS) StepsRecord.COUNT_TOTAL else ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL
        val buckets = client.aggregateGroupByDuration(
            AggregateGroupByDurationRequest(
                metrics = setOf(metric),
                timeRangeFilter = TimeRangeFilter.between(start, end),
                timeRangeSlicer = Duration.ofHours(1)
            )
        )
        return buckets.mapNotNull { bucket -> value(bucket.result)?.let { HealthConnectMapping.hourly(source, bucket.startTime, it, zone) } }
    }

    private suspend fun <T : Record> readAll(client: HealthConnectClient, type: KClass<T>, start: Instant, end: Instant): List<T> {
        val out = ArrayList<T>()
        var token: String? = null
        do {
            val response = client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.between(start, end), pageToken = token))
            out += response.records
            token = response.pageToken
        } while (!token.isNullOrEmpty())
        return out
    }

    /**
     * Shows Health Connect's permission screen for [wanted], but only for permissions Mellow has
     * not asked for before on this install. Like iOS, a refusal is not asked again on every
     * return to the app; the message points to Health Connect's settings instead (Android also
     * stops showing the screen after it has been refused twice).
     */
    private suspend fun requestOnce(context: Context, wanted: Set<String>): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val asked = prefs.getStringSet(KEY_ASKED, emptySet()).orEmpty()
        if ((wanted - asked).isEmpty()) return emptySet()
        val launcher = launcherRef.get() ?: return emptySet()
        val result = withContext(Dispatchers.Main) {
            val waiting = pending ?: CompletableDeferred<Set<String>>().also { deferred ->
                pending = deferred
                try {
                    launcher.launch(wanted)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not show the Health Connect permission screen", e)
                    pending = null
                    deferred.complete(emptySet())
                }
            }
            waiting.await()
        }
        prefs.edit().putStringSet(KEY_ASKED, asked + wanted).apply()
        return result.intersect(wanted)
    }

    /** Opens Health Connect's Play Store page, once per install, so the app does not keep jumping there. */
    private fun openStoreOnce(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_STORE_OPENED, false)) return
        val activity = AndroidServices.activity ?: return
        prefs.edit().putBoolean(KEY_STORE_OPENED, true).apply()
        val uri = Uri.parse("market://details?id=$PROVIDER_PACKAGE&url=healthconnect%3A%2F%2Fonboarding")
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending").putExtra("overlay", true)
            .putExtra("callerId", context.packageName)
        activity.runOnUiThread {
            try {
                activity.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "No Play Store to open", e)
            }
        }
    }

    private fun List<String>.joinWithOr(): String = when (size) {
        0 -> ""
        1 -> first()
        else -> dropLast(1).joinToString(", ") + " or " + last()
    }
}
