package com.olyxit.mellow

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Voice input with Android's speech recognizer. On-device recognition is preferred, so audio stays
 * on the phone where it can; otherwise the default recognizer is asked to work offline if it can.
 * Everything runs on the main thread, and onDone fires exactly once per [start].
 */
object AndroidVoice {
    private const val TAG = "MellowVoice"
    private const val MIC_OFF = "Microphone access is off. Turn it on in Settings → Apps → Mellow."
    private const val NOTHING_HEARD = "Nothing was heard."
    /** How long [stop] waits for the final result before handing back what was heard so far. */
    private const val STOP_GRACE_MS = 2_000L

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var onPartial: ((String) -> Unit)? = null
    private var onDone: ((String?, String?) -> Unit)? = null
    private var latest = ""
    /** Counts recordings, so a late callback from one cannot end the next. */
    private var session = 0

    fun available(context: Context?): Boolean {
        context ?: return false
        return runCatching {
            SpeechRecognizer.isRecognitionAvailable(context) ||
                (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
        }.getOrDefault(false)
    }

    fun start(context: Context?, onPartial: (String) -> Unit, onDone: (String?, String?) -> Unit) {
        main.post {
            if (this.onDone != null) {
                onDone(null, "Already listening.")
                return@post
            }
            val app = context?.applicationContext
            if (app == null) {
                onDone(null, "Voice input is not available right now.")
                return@post
            }
            this.onPartial = onPartial
            this.onDone = onDone
            latest = ""
            session += 1
            val mine = session
            AndroidPermissions.request(app, Manifest.permission.RECORD_AUDIO) { granted ->
                if (session != mine || this.onDone == null) return@request
                if (granted) begin(app, onDevice = true) else finish(null, MIC_OFF)
            }
        }
    }

    /** Stops the microphone; the recognizer then delivers its final transcript. */
    fun stop() {
        main.post {
            if (onDone == null) return@post
            runCatching { recognizer?.stopListening() }
            val mine = session
            main.postDelayed({ if (session == mine && onDone != null) finishWithHeard() }, STOP_GRACE_MS)
        }
    }

    private fun begin(app: Context, onDevice: Boolean) {
        val useOnDevice = onDevice && Build.VERSION.SDK_INT >= 31 &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(app) }.getOrDefault(false)
        val created = runCatching {
            if (useOnDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(app) else SpeechRecognizer.createSpeechRecognizer(app)
        }.onFailure { Log.w(TAG, "Could not create a speech recognizer", it) }.getOrNull()
        if (created == null) {
            finish(null, "Speech recognition is not available right now.")
            return
        }
        recognizer = created
        created.setRecognitionListener(Listener(session, app, useOnDevice))
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
            // Long enough to think of a number mid-sentence; some recognizers ignore it.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_500L)
        runCatching { created.startListening(intent) }.onFailure {
            Log.w(TAG, "Could not start listening", it)
            finish(null, "Could not start the microphone.")
        }
    }

    private class Listener(private val mine: Int, private val app: Context, private val onDevice: Boolean) : RecognitionListener {
        private val live get() = session == mine && onDone != null

        override fun onPartialResults(partialResults: Bundle?) {
            if (!live) return
            val text = partialResults.firstResult() ?: return
            if (text.isBlank()) return
            latest = text
            onPartial?.invoke(latest)
        }

        override fun onResults(results: Bundle?) {
            if (!live) return
            results.firstResult()?.takeIf { it.isNotBlank() }?.let { latest = it }
            finishWithHeard()
        }

        override fun onError(error: Int) {
            if (!live) return
            // Stopping or a short silence can surface as an error after speech was already captured.
            if (latest.isNotBlank()) {
                finish(latest, null)
                return
            }
            // The on-device model may not have this language yet: try the default recognizer once.
            if (onDevice && Build.VERSION.SDK_INT >= 31 &&
                (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
            ) {
                release()
                begin(app, onDevice = false)
                return
            }
            finish(null, describe(error))
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun Bundle?.firstResult(): String? =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    /** A calm line for each recognizer error; null and the no-speech errors read as nothing heard. */
    private fun describe(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT -> NOTHING_HEARD
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> MIC_OFF
        SpeechRecognizer.ERROR_AUDIO -> "Could not start the microphone."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognition is busy. Try again in a moment."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
            "Speech recognition needs a connection on this phone. Try again when you are online."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            "Speech recognition for English is not available on this phone yet."
        else -> "Speech recognition stopped unexpectedly."
    }

    private fun finishWithHeard() {
        if (latest.isNotBlank()) finish(latest, null) else finish(null, NOTHING_HEARD)
    }

    private fun release() {
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
    }

    private fun finish(text: String?, error: String?) {
        val done = onDone ?: return
        onDone = null
        onPartial = null
        release()
        done(text, error)
    }
}
