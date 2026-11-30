@file:OptIn(ExperimentalWasmJsInterop::class)

package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.InferenceSource
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.connect.HealthProvider
import com.olyxit.mellow.shared.connect.HealthRead
import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.store.SnapshotStorage
import com.olyxit.mellow.shared.sync.SyncTransport
import com.olyxit.mellow.shared.sync.TransportReply
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// ---- JS interop: firebaseBridge.mjs publishes window.mellowBridge ----

private fun jsBridgeLoaded(): Boolean = js("typeof window.mellowBridge !== 'undefined'")
private fun jsGenerate(request: String): Promise<JsString> = js("window.mellowBridge.generate(request)")
private fun jsStatus(): Promise<JsString> = js("window.mellowBridge.status()")
private fun jsIdToken(): Promise<JsString?> = js("window.mellowBridge.idToken()")
private fun jsHttpPost(url: String, bearer: String, body: String): Promise<JsString> = js("window.mellowBridge.httpPost(url, bearer, body)")
private fun jsAccount(): Promise<JsString> = js("window.mellowBridge.account()")
private fun jsSignInWithGoogle(): Promise<JsString> = js("window.mellowBridge.signInWithGoogle()")
private fun jsSignOut(): Promise<JsString> = js("window.mellowBridge.signOut()")
private fun jsWantsLocalSync(): Boolean = js("new URLSearchParams(window.location.search).has('localSync')")
private fun jsIsLocalhost(): Boolean = js("['localhost', '127.0.0.1', '[::1]'].includes(window.location.hostname)")
private fun jsOnline(): Boolean = js("window.navigator.onLine !== false")
private fun jsStorageGet(key: String): String? = js("window.localStorage.getItem(key)")
private fun jsStorageSet(key: String, value: String): Unit = js("window.localStorage.setItem(key, value)")

/** The bridge is an ES module, which the browser runs after the app's own script. */
private suspend fun awaitBridge() {
    var waited = 0
    while (!jsBridgeLoaded()) {
        if (waited >= 10_000) throw InferenceException(InferenceException.Kind.OTHER, "firebaseBridge.mjs did not load.")
        delay(50)
        waited += 50
    }
}

class WebInferenceBridge : InferenceBridge {
    override suspend fun generate(request: InferenceRequest): InferenceResult {
        awaitBridge()
        val payload = buildJsonObject {
            put("mode", request.mode.name)
            put("cloudModel", request.cloudModel)
            put("prompt", request.prompt)
            put("responseJsonSchema", request.responseJsonSchema)
            request.thinking?.let { put("thinking", it) }
            if (request.plainText) put("plainText", true)
        }.toString()

        val reply = Json.parseToJsonElement(jsGenerate(payload).await<JsString>().toString()).jsonObject
        if (!reply.getValue("ok").jsonPrimitive.boolean) {
            val kind = runCatching { InferenceException.Kind.valueOf(reply["kind"]?.jsonPrimitive?.contentOrNull ?: "OTHER") }
                .getOrDefault(InferenceException.Kind.OTHER)
            throw InferenceException(kind, reply["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown error")
        }
        return InferenceResult(
            text = reply.getValue("text").jsonPrimitive.content,
            source = InferenceSource.valueOf(reply.getValue("source").jsonPrimitive.content),
            modelVersion = reply["modelVersion"]?.jsonPrimitive?.contentOrNull
        )
    }
}

class LocalStorageSnapshot(private val key: String = "mellow.snapshot.v1") : SnapshotStorage {
    override fun read(): String? = runCatching { jsStorageGet(key) }.getOrNull()
    override fun write(json: String) {
        runCatching { jsStorageSet(key, json) }
    }

    /** The unreadable snapshot, kept under a second key so it can be recovered by hand. */
    override fun backup(raw: String) {
        runCatching { jsStorageSet("$key.unreadable", raw) }
    }
}

actual fun currentPlatform(): Platform = Platform.WEB
actual fun createInferenceBridge(): InferenceBridge = WebInferenceBridge()
actual fun createSnapshotStorage(): SnapshotStorage = LocalStorageSnapshot()

actual suspend fun describeBridgeStatus(): String = try {
    awaitBridge()
    val status = Json.parseToJsonElement(jsStatus().await<JsString>().toString()).jsonObject
    fun text(key: String) = status[key]?.jsonPrimitive?.contentOrNull
    val config = status["config"]?.jsonObject
    listOf(
        "configured=${text("configured")}",
        "onDevice=${text("onDevice")}",
        "appCheck=${text("appCheck")}",
        "auth=${if (text("uid") == null) "none" else if (text("guest") == "false") "google" else "guest"}",
        "fast=${config?.get("fast_model")?.jsonPrimitive?.contentOrNull}",
        "deep=${config?.get("deep_model")?.jsonPrimitive?.contentOrNull}"
    ).joinToString(" · ") + (text("error")?.let { " · error=$it" } ?: "")
} catch (e: Throwable) {
    "bridge unavailable: ${e.message}"
}

actual fun isDeveloperBuild(): Boolean = runCatching { jsIsLocalhost() }.getOrDefault(false)

actual fun isOnline(): Boolean = runCatching { jsOnline() }.getOrDefault(true)

actual suspend fun fetchRemoteAiConfig(): AiConfig? = try {
    awaitBridge()
    val status = Json.parseToJsonElement(jsStatus().await<JsString>().toString()).jsonObject
    val remote = status["config"]?.jsonObject
    val defaults = AiConfig()
    fun text(key: String) = remote?.get(key)?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    fun int(key: String) = remote?.get(key)?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
    if (remote == null) null else defaults.copy(
        fastModel = text("fast_model") ?: defaults.fastModel,
        deepModel = text("deep_model") ?: defaults.deepModel,
        // Blank is an answer here (the model's own default), so it is not replaced by the fallback.
        cloudThinking = remote?.get("cloud_thinking")?.jsonPrimitive?.contentOrNull ?: defaults.cloudThinking,
        iosInputTokenBudget = int("ios_input_token_budget") ?: defaults.iosInputTokenBudget,
        androidInputTokenBudget = int("android_input_token_budget") ?: defaults.androidInputTokenBudget,
        webInputTokenBudget = int("web_input_token_budget") ?: defaults.webInputTokenBudget
    )
} catch (e: Throwable) {
    null
}

// ---- Voice and reminders: webPlatform.mjs, loaded on first use ----
// The module is imported by URL next to the page. webpackIgnore keeps the bundler from trying to
// resolve it at build time; the promise is cached on window so every call shares one module.

private fun jsVoiceAvailable(): Boolean =
    js("typeof (window.SpeechRecognition || window.webkitSpeechRecognition) === 'function'")
// Phone browsers (Chrome on Android) only show notifications from a service worker, which this
// app does not have, so they count as having none.
private fun jsNotificationsAvailable(): Boolean =
    js("'Notification' in window && !/Android|iPhone|iPad|iPod|Mobile/i.test(navigator.userAgent)")
private fun jsNotificationPermission(): String = js("('Notification' in window) ? Notification.permission : 'unsupported'")
// Older Safari only has the callback form; newer browsers call the callback and resolve the
// promise, so the answer is passed on once.
private fun jsRequestNotifications(onResult: (Boolean) -> Unit): Unit = js(
    """(function () {
        var answered = false;
        var done = function (p) { if (!answered) { answered = true; onResult(p === 'granted'); } };
        try {
            var r = Notification.requestPermission(done);
            if (r && typeof r.then === 'function') r.then(done, function () { done('denied'); });
        } catch (e) { done('denied'); }
    })()"""
)
private fun jsStartVoice(onPartial: (String) -> Unit, onDone: (String?, String?) -> Unit): Unit = js(
    """(window.mellowWebPlatform = window.mellowWebPlatform || import(/* webpackIgnore: true */ new URL('webPlatform.mjs', document.baseURI).href))
        .then(function (m) { m.startVoice(onPartial, onDone); })
        .catch(function (e) { console.warn('[mellow] webPlatform.mjs', e); onDone(null, 'Voice input could not start in this browser.'); })"""
)
private fun jsStopVoice(): Unit = js(
    "void (window.mellowWebPlatform && window.mellowWebPlatform.then(function (m) { m.stopVoice(); }).catch(function () {}))"
)
private fun jsScheduleReminders(json: String): Promise<JsString> = js(
    """(window.mellowWebPlatform = window.mellowWebPlatform || import(/* webpackIgnore: true */ new URL('webPlatform.mjs', document.baseURI).href))
        .then(function (m) { return m.scheduleReminders(json); })"""
)

// Web Speech API: Chrome, Edge and Safari have it; Firefox does not.
actual fun voiceAvailable(): Boolean = runCatching { jsVoiceAvailable() }.getOrDefault(false)

actual fun startVoice(onPartial: (String) -> Unit, onDone: (text: String?, error: String?) -> Unit) {
    if (!voiceAvailable()) return onDone(null, "Voice input is not available in this browser.")
    try {
        jsStartVoice(onPartial, onDone)
    } catch (e: Throwable) {
        onDone(null, "Voice input could not start in this browser.")
    }
}

actual fun stopVoice() {
    runCatching { jsStopVoice() }
}

// Browsers have no health API, so health sync stays phone-only.
actual suspend fun readHealth(days: Int): HealthRead = HealthRead(emptyList(), "Health sync is not available on the web yet.")

actual fun healthAvailable(): Boolean = false

actual fun healthProvider(): HealthProvider? = null

// Notification API timers in this tab; there is no service worker, so they only fire while Mellow is open.
actual fun remindersAvailable(): Boolean = runCatching { jsNotificationsAvailable() }.getOrDefault(false)

private fun jsNotificationsGranted(): Boolean = js("typeof Notification !== 'undefined' && Notification.permission === 'granted'")

actual suspend fun askForNotifications(): Boolean = remindersAvailable() && runCatching { jsNotificationsGranted() }.getOrDefault(false)

actual fun notificationsNeedATap(): Boolean =
    remindersAvailable() && runCatching { jsNotificationPermission() == "default" }.getOrDefault(false)

actual fun askForNotificationsFromTap(onResult: (Boolean) -> Unit) {
    if (!remindersAvailable()) return onResult(false)
    try {
        jsRequestNotifications(onResult)
    } catch (e: Throwable) {
        onResult(false)
    }
}

actual suspend fun scheduleReminders(reminders: List<PlannedReminder>): String {
    if (!remindersAvailable()) return "Notifications are not supported in this browser."
    val json = buildJsonArray {
        for (reminder in reminders) {
            val parts = reminder.time.split(":").map { it.trim().toIntOrNull() ?: 0 }
            add(buildJsonObject {
                put("id", reminder.id)
                put("title", reminder.title)
                put("body", "Due at ${reminder.time}. Tap to log it in Mellow.")
                put("year", reminder.date.year)
                put("month", reminder.date.monthNumber)
                put("day", reminder.date.day)
                put("hour", parts.getOrElse(0) { 0 })
                put("minute", parts.getOrElse(1) { 0 })
            })
        }
    }.toString()
    return try {
        jsScheduleReminders(json).await<JsString>().toString()
    } catch (e: Throwable) {
        "Could not schedule reminders: ${e.message ?: "webPlatform.mjs did not load"}."
    }
}

// The live server allows localhost:8080, so local runs share data with the phones. Open the page
// with ?localSync=1 to use a sync server running on this machine (port 8081) instead.
actual fun syncBaseUrl(): String = if (jsIsLocalhost() && jsWantsLocalSync()) "http://localhost:8081" else PRODUCTION_SYNC_URL

actual fun createSyncTransport(): SyncTransport = SyncTransport { url, bearerToken, jsonBody ->
    awaitBridge()
    val reply = Json.parseToJsonElement(jsHttpPost(url, bearerToken, jsonBody).await<JsString>().toString()).jsonObject
    TransportReply(
        status = reply["status"]?.jsonPrimitive?.intOrNull ?: 0,
        body = reply["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
    )
}

actual suspend fun currentIdToken(): String? = try {
    awaitBridge()
    jsIdToken().await<JsString?>()?.toString()
} catch (e: Throwable) {
    null
}

private suspend fun accountCall(call: () -> Promise<JsString>): SignInResult = try {
    awaitBridge()
    val reply = Json.parseToJsonElement(call().await<JsString>().toString()).jsonObject
    val account = (reply["account"] as? kotlinx.serialization.json.JsonObject)?.let {
        Account(
            uid = it.getValue("uid").jsonPrimitive.content,
            isGuest = it.getValue("isGuest").jsonPrimitive.boolean,
            label = it["label"]?.jsonPrimitive?.contentOrNull
        )
    }
    SignInResult(account, reply["error"]?.jsonPrimitive?.contentOrNull)
} catch (e: Throwable) {
    SignInResult(null, e.message ?: "The Firebase bridge is unavailable.")
}

actual suspend fun currentAccount(): Account? = accountCall(::jsAccount).account
actual suspend fun signInWithGoogle(): SignInResult = accountCall(::jsSignInWithGoogle)
actual suspend fun signOutToGuest(): SignInResult = accountCall(::jsSignOut)
