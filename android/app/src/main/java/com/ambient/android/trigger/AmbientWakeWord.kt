package com.ambient.android.trigger

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.ambient.android.display.ProbeLog
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wake-word / one-shot speech capture built on the platform [SpeechRecognizer].
 *
 * PRIVACY RULES (mirrored in the Dart settings UI):
 *  - The microphone is NEVER started implicitly. [start] must be called by an explicit user action
 *    (a toggle in Ambient settings, a Quick Settings tile tap, or the notification action).
 *  - The acknowledgement word defaults to "ambient" and is configurable; it is *only* checked
 *    against values the platform already transcribed and returned to us, we never record silently.
 *  - [stop] always releases the recognizer; [destroy] is called when the owner service dies.
 */
class AmbientWakeWord(private val locale: Locale = Locale.getDefault()) {

    private var recognizer: SpeechRecognizer? = null
    private val listening = AtomicBoolean(false)
    private var listener: Listener? = null
    private var taskListener: ((String) -> Unit)? = null
    private var wakeWord: String = DEFAULT_WAKE_WORD

    interface Listener {
        fun onListeningChanged(listening: Boolean)
        fun onHeard(text: String)
        fun onError(message: String)
    }

    fun setListener(listener: Listener?) { this.listener = listener }

    /** Task text captured after the wake word is peeled off, e.g. "Ambient, pay my rent" -> "pay my rent". */
    fun setTaskListener(listener: ((String) -> Unit)?) { this.taskListener = listener }

    fun configure(wakeWord: String?) {
        this.wakeWord = wakeWord?.trim()?.takeIf { it.isNotEmpty() }?.lowercase() ?: DEFAULT_WAKE_WORD
    }

    fun isListening(): Boolean = listening.get()

    /**
     * Starts listening. Returns false when the device has no recognizer or the caller did not
     * request it — we do not retry silently.
     */
    fun start(activityContext: android.content.Context): Boolean {
        if (listening.get()) return true
        if (!SpeechRecognizer.isRecognitionAvailable(activityContext)) {
            listener?.onError("Speech recognition is not available on this device.")
            return false
        }
        val created = SpeechRecognizer.createSpeechRecognizer(activityContext)
        recognizer = created
        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { }
            override fun onBeginningOfSpeech() { }
            override fun onRmsChanged(rmsdB: Float) { }
            override fun onBufferReceived(buffer: ByteArray?) { }
            override fun onEndOfSpeech() { }
            override fun onEvent(eventType: Int, params: Bundle?) { }

            override fun onPartialResults(partialResults: Bundle?) { handle(partialResults, partial = true) }
            override fun onResults(results: Bundle?) { handle(results, partial = false) }

            override fun onError(error: Int) {
                listening.set(false)
                listener?.onListeningChanged(false)
                if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    listener?.onError("Speech recognition error $error")
                }
            }

            private fun handle(bundle: Bundle?, partial: Boolean) {
                val matches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
                val text = matches.firstOrNull()?.trim().orEmpty()
                if (text.isEmpty()) return
                listener?.onHeard(text)
                val stripped = stripWakeWord(text) ?: return
                if (stripped.isNotEmpty()) {
                    listening.set(false)
                    listener?.onListeningChanged(false)
                    taskListener?.invoke(stripped.take(2000))
                } else if (!partial) {
                    // Heard only the wake word: keep the mic open for the actual task.
                    ProbeLog.info("WAKE_WORD_ONLY")
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        return try {
            created.startListening(intent)
            listening.set(true)
            listener?.onListeningChanged(true)
            true
        } catch (exception: Exception) {
            ProbeLog.warn("WAKE_WORD start failed ${exception.javaClass.simpleName}")
            listener?.onError("Could not start the microphone: ${exception.javaClass.simpleName}")
            false
        }
    }

    fun stop() {
        if (!listening.getAndSet(false)) return
        try { recognizer?.stopListening() } catch (exception: Exception) { ProbeLog.warn("WAKE_WORD stop failed") }
        listener?.onListeningChanged(false)
    }

    /** Releases the recognizer. Call from Service.onDestroy / tile teardown. */
    fun destroy() {
        listening.set(false)
        try { recognizer?.destroy() } catch (exception: Exception) { ProbeLog.warn("WAKE_WORD destroy failed") }
        recognizer = null
    }

    /**
     * Returns the task text when [text] contains the wake word, else null.
     * "ambient" alone returns "" (the caller keeps listening for the task).
     */
    private fun stripWakeWord(text: String): String? {
        val lower = text.lowercase()
        val index = lower.indexOf(wakeWord)
        if (index < 0) return null
        return text.substring(index + wakeWord.length).trim().trimStart(',', '.', '!', '?', ':').trim()
    }

    companion object {
        const val DEFAULT_WAKE_WORD = "ambient"

        /** True when the platform can do on-device recognition at all. */
        fun available(context: android.content.Context): Boolean = SpeechRecognizer.isRecognitionAvailable(context)
    }
}
