@file:OptIn(ExperimentalWasmJsInterop::class)

package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.InferenceSource
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.store.SnapshotStorage
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// ---- JS interop: firebaseBridge.mjs publishes window.mellowBridge ----

private fun jsBridgeLoaded(): Boolean = js("typeof window.mellowBridge !== 'undefined'")
private fun jsGenerate(request: String): Promise<JsString> = js("window.mellowBridge.generate(request)")
private fun jsStatus(): Promise<JsString> = js("window.mellowBridge.status()")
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
        "auth=${if (text("uid") != null) "guest" else "none"}",
        "fast=${config?.get("fast_model")?.jsonPrimitive?.contentOrNull}",
        "deep=${config?.get("deep_model")?.jsonPrimitive?.contentOrNull}"
    ).joinToString(" · ") + (text("error")?.let { " · error=$it" } ?: "")
} catch (e: Throwable) {
    "bridge unavailable: ${e.message}"
}
