package com.opendarts.ui.camera

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Listens continuously for a trigger word ("click", "capture", ...) and calls [onWord]. Must be started and stopped on the main thread. */
class VoiceTrigger(private val context: Context, private val onWord: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var lastFired = 0L

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start() {
        if (running || !available) return
        running = true
        listen()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
    }

    private fun listen() {
        if (!running) return
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partialResults: Bundle?) = check(partialResults)
            override fun onResults(results: Bundle?) { check(results); restart(200) }
            override fun onError(error: Int) = restart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1000 else 300)
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3),
        )
    }

    private fun restart(delayMs: Long) {
        if (!running) return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ listen() }, delayMs)
    }

    private fun check(bundle: Bundle?) {
        if (!running) return
        val heard = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.any { text ->
            text.lowercase().split(' ').any { it in WORDS }
        } == true
        val now = System.currentTimeMillis()
        if (heard && now - lastFired > COOLDOWN_MS) {
            lastFired = now
            onWord()
            // Start a fresh listen so the same word is not matched again from the old buffer.
            recognizer?.cancel()
            restart(300)
        }
    }

    private companion object {
        val WORDS = setOf("click", "clicks", "clique", "capture", "snap", "photo")
        const val COOLDOWN_MS = 1500L
    }
}
