package com.olyxit.mellow.server

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.Notification
import com.olyxit.mellow.shared.MellowInfo
import com.olyxit.mellow.shared.engine.AttachmentRules
import com.olyxit.mellow.shared.model.DeviceRegistration
import com.olyxit.mellow.shared.model.SyncRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

@Serializable
data class HealthResponse(val status: String, val service: String, val app: String, val version: String)

@Serializable
data class ErrorResponse(val error: String)

/**
 * What deleting an account did. [signInRemoved] is false when the server could not remove the
 * sign-in itself (no service-account key, or Firebase refused); the data is gone either way.
 */
@Serializable
data class AccountDeleted(val rows: Int, val photos: Int, val signInRemoved: Boolean)

/** Removes a Firebase user (their sign-in), given their user id. */
fun interface AccountRemover {
    fun remove(userId: String)
}

/** Everything the routes depend on, so tests can swap in fakes. */
class ServerDeps(
    val store: SyncStore,
    val verifier: TokenVerifier,
    /** Where photos are kept. Tests that do not touch photos get a folder that is never written to. */
    val media: MediaStore = MediaStore(File(System.getProperty("java.io.tmpdir"), "mellow-media-unused")),
    /** Removes the sign-in when an account is deleted; null when there is no service-account key. */
    val accounts: AccountRemover? = null
)

private const val MAX_ROWS_PER_REQUEST = 5_000

/**
 * The largest /sync body read. The apps send at most 1,000 rows per request, so this leaves
 * about 8 KB a row, far more than a task or a log takes; anything longer is refused unread.
 */
internal const val MAX_SYNC_BODY_BYTES = 8L * 1024 * 1024

/** The largest /devices body read: three short strings and a push token. */
internal const val MAX_DEVICE_BODY_BYTES = 16L * 1024

private const val MAX_PLATFORM_LENGTH = 32
private const val MAX_TIMEZONE_LENGTH = 64
private const val MAX_PUSH_TOKEN_LENGTH = 4096
private val log = LoggerFactory.getLogger("com.olyxit.mellow.server")
private val bodyJson = Json { ignoreUnknownKeys = true }

fun Application.module(deps: ServerDeps = productionDeps()) {
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true })
    }

    install(CORS) {
        allowHost("mellow.olyxit.com", schemes = listOf("https"))
        allowHost("mellow-by-olyxit.web.app", schemes = listOf("https"))
        allowHost("mellow-by-olyxit.firebaseapp.com", schemes = listOf("https"))
        allowHost("localhost:8080", schemes = listOf("http"))
        allowHost("localhost:5000", schemes = listOf("http"))
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowMethod(HttpMethod.Options)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
    }

    install(StatusPages) {
        exception<Throwable> { call, cause ->
            // Malformed bodies are the caller's fault; anything else is ours and stays out of the reply.
            val bad = cause is io.ktor.server.plugins.BadRequestException || cause is kotlinx.serialization.SerializationException
            if (!bad) log.error("Request failed", cause)
            call.respond(
                if (bad) HttpStatusCode.BadRequest else HttpStatusCode.InternalServerError,
                ErrorResponse(if (bad) "The request body is not valid." else "Something went wrong.")
            )
        }
    }

    /** The verified Firebase user, or null after replying 401. */
    suspend fun ApplicationCall.user(): VerifiedUser? {
        val header = request.headers[HttpHeaders.Authorization].orEmpty()
        val token = header.removePrefix("Bearer ").trim().takeIf { header.startsWith("Bearer ") && it.isNotEmpty() }
        val userId = token?.let(deps.verifier::verify)
        if (userId == null) respond(HttpStatusCode.Unauthorized, ErrorResponse("Sign in to sync."))
        return userId?.let { VerifiedUser(it, deps.verifier.isGuest(token)) }
    }

    suspend fun ApplicationCall.userId(): String? = user()?.userId

    /**
     * The JSON body as text, or null after replying 413 when it is longer than [limit]. A stated
     * Content-Length over the limit is refused before anything is read; without one, reading
     * stops as soon as the limit is passed.
     */
    suspend fun ApplicationCall.jsonBodyUpTo(limit: Long): String? {
        val bytes = bodyUpTo(limit)
        if (bytes == null) respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("The request is too large."))
        return bytes?.toString(Charsets.UTF_8)
    }

    routing {
        get("/health") {
            call.respond(HealthResponse("ok", "mellow-sync", MellowInfo.APP_NAME, MellowInfo.VERSION))
        }

        post("/sync") {
            val userId = call.userId() ?: return@post
            val body = call.jsonBodyUpTo(MAX_SYNC_BODY_BYTES) ?: return@post
            val request = bodyJson.decodeFromString(SyncRequest.serializer(), body)
            if (request.targets.size + request.logs.size + request.settings.size > MAX_ROWS_PER_REQUEST) {
                call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("Send at most $MAX_ROWS_PER_REQUEST rows per sync."))
                return@post
            }
            // The apps check this too; here it stops a modified client storing links that are not web links.
            val attachmentProblem = (request.targets.asSequence().filter { !it.isDeleted }.map { it.attachments } +
                request.logs.asSequence().filter { !it.isDeleted }.map { it.attachments })
                .firstNotNullOfOrNull(AttachmentRules::problemWith)
            if (attachmentProblem != null) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse(attachmentProblem))
                return@post
            }
            call.respond(deps.store.sync(userId, request))
        }

        post("/devices") {
            val userId = call.userId() ?: return@post
            val body = call.jsonBodyUpTo(MAX_DEVICE_BODY_BYTES) ?: return@post
            val device = bodyJson.decodeFromString(DeviceRegistration.serializer(), body)
            if (device.deviceId.isBlank() || device.deviceId.length > 128) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse("deviceId is required."))
                return@post
            }
            if (device.platform.length > MAX_PLATFORM_LENGTH || device.timezone.length > MAX_TIMEZONE_LENGTH ||
                (device.fcmToken?.length ?: 0) > MAX_PUSH_TOKEN_LENGTH
            ) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse("platform, timezone or fcmToken is too long."))
                return@post
            }
            if (!deps.store.registerDevice(userId, device, System.currentTimeMillis())) {
                call.respond(HttpStatusCode.Conflict, ErrorResponse("This device is registered to another account."))
                return@post
            }
            call.respond(HttpStatusCode.NoContent)
        }

        // Deletes the caller's account: every row, device, photo and, when the server can, the
        // sign-in itself. The app asks twice before calling this; it cannot be undone.
        post("/account/delete") {
            val user = call.user() ?: return@post
            val rows = deps.store.deleteUser(user.userId)
            val photos = deps.media.deleteUser(user.userId)
            val signInRemoved = deps.accounts?.let { remover ->
                runCatching { remover.remove(user.userId) }
                    .onFailure { log.warn("Could not remove the sign-in for a deleted account: {}", it.message) }
                    .isSuccess
            } ?: false
            log.info("Deleted an account: {} rows, {} photos, sign-in removed: {}", rows, photos, signInRemoved)
            call.respond(AccountDeleted(rows, photos, signInRemoved))
        }

        mediaRoutes(deps.media, deps.store) { user() }
    }
}

/**
 * Wiring from the environment: MELLOW_DB (SQLite file), FIREBASE_PROJECT_ID and MELLOW_MEDIA_DIR
 * (the photo folder; by default a `media` folder beside the database, so both live on one volume).
 */
fun productionDeps(): ServerDeps {
    val projectId = System.getenv("FIREBASE_PROJECT_ID") ?: "mellow-by-olyxit"
    val database = System.getenv("MELLOW_DB") ?: "mellow.db"
    val mediaDir = System.getenv("MELLOW_MEDIA_DIR")?.let(::File) ?: File(File(database).absoluteFile.parentFile, "media")
    log.info("Photos are kept in {}", mediaDir)
    val accounts = firebaseAppOrNull()?.let { app -> AccountRemover { userId -> FirebaseAuth.getInstance(app).deleteUser(userId) } }
    if (accounts == null) log.info("No service-account key found: deleting an account removes its data, not its sign-in.")
    return ServerDeps(SqliteSyncStore(database), FirebaseIdTokenVerifier(projectId), MediaStore(mediaDir), accounts)
}

/**
 * The Firebase Admin app, available only when a service-account key is present
 * (GOOGLE_APPLICATION_CREDENTIALS or ./service-account.json).
 */
fun firebaseAppOrNull(): FirebaseApp? {
    val path = System.getenv("GOOGLE_APPLICATION_CREDENTIALS") ?: "service-account.json"
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        FirebaseApp.getApps().firstOrNull() ?: run {
            val options = FirebaseOptions.builder().setCredentials(file.inputStream().use(GoogleCredentials::fromStream)).build()
            FirebaseApp.initializeApp(options)
        }
    }.onFailure { log.warn("Firebase Admin is not available: {}", it.message) }.getOrNull()
}

/**
 * FCM delivery, available only when a service-account key is present (GOOGLE_APPLICATION_CREDENTIALS
 * or ./service-account.json). Without one the server still syncs; reminders are just not pushed.
 */
fun fcmSenderOrNull(): PushSender? {
    val app = firebaseAppOrNull() ?: return null
    return runCatching {
        val messaging = FirebaseMessaging.getInstance(app)
        PushSender { device, reminder ->
            messaging.send(
                Message.builder()
                    .setToken(device.fcmToken)
                    .setNotification(Notification.builder().setTitle(reminder.title).setBody("Due at ${reminder.time}. Tap to log it in Mellow.").build())
                    .putData("reminderId", reminder.id)
                    .putData("targetId", reminder.targetId)
                    .build()
            )
        }
    }.onFailure { log.warn("FCM is not available: {}", it.message) }.getOrNull()
}

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val deps = productionDeps()
    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        module(deps)
        val sender = fcmSenderOrNull()
        if (sender != null) {
            ReminderPusher(deps.store, sender).start(this)
            log.info("FCM reminder scheduler started.")
        } else {
            log.info("No service-account key found: syncing only, reminders are not pushed.")
        }
    }.start(wait = true)
}
