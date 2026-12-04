package ai.pranavpadidala.jarvisphone

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import kotlin.coroutines.resume

/** Text-to-speech used for "Read aloud" and voice mode. */
class Speaker(context: Context) {
    private val ready = CompletableDeferred<Boolean>()
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready.complete(status == TextToSpeech.SUCCESS)
    }

    /** Speaks [text] and returns when finished (or immediately if TTS is unavailable). */
    suspend fun speak(text: String): Boolean {
        if (!ready.await()) return false
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) return true
        return suspendCancellableCoroutine { continuation ->
            val id = UUID.randomUUID().toString()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == id && continuation.isActive) continuation.resume(true)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == id && continuation.isActive) continuation.resume(false)
                }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId == id && continuation.isActive) continuation.resume(false)
                }
            })
            tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, id)
            continuation.invokeOnCancellation { tts.stop() }
        }
    }

    fun stop() {
        tts.stop()
    }

    fun shutdown() {
        tts.shutdown()
    }

    private fun cleanForSpeech(text: String) = text
        .substringBefore("\n\n**Sources**")
        .replace(Regex("```[\\s\\S]*?```"), " I've put the code in the chat. ")
        .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        .replace(Regex("[*_`#>|]"), "")
}

/** One-shot speech recognition on the device (Google or the phone's recognizer). */
class Listener(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null

    val isAvailable: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    /**
     * Listens for one utterance. Returns the recognized text, "" if nothing was heard,
     * or null if recognition failed. [onLevel] reports microphone level (0..1) for animation.
     */
    suspend fun listen(onPartial: (String) -> Unit, onLevel: (Float) -> Unit): String? =
        suspendCancellableCoroutine { continuation ->
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) = onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    val result = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> ""
                        else -> null
                    }
                    finish(result)
                }
                override fun onResults(results: Bundle?) {
                    finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        ?.let(onPartial)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}

                private fun finish(value: String?) {
                    sr.destroy()
                    if (recognizer === sr) recognizer = null
                    if (continuation.isActive) continuation.resume(value)
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            sr.startListening(intent)
            continuation.invokeOnCancellation {
                sr.cancel()
                sr.destroy()
                if (recognizer === sr) recognizer = null
            }
        }
}
