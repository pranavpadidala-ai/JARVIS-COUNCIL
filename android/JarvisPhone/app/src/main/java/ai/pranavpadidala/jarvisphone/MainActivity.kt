package ai.pranavpadidala.jarvisphone

import ai.pranavpadidala.jarvisphone.ui.JarvisApp
import ai.pranavpadidala.jarvisphone.ui.JarvisTheme
import ai.pranavpadidala.jarvisphone.ui.PlatformActions
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * JARVIS phone app: a ChatGPT/Claude-style chat client for the laptop's
 * queue-only phone bridge. Requests run only after approval on the laptop.
 */
class MainActivity : ComponentActivity() {
    private val viewModel: ChatViewModel by viewModels()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(0xFF212121.toInt())

        setContent {
            JarvisTheme {
                var input by rememberSaveable { mutableStateOf("") }
                val speechLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    val spoken = result.data
                        ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                        ?.firstOrNull()
                    if (!spoken.isNullOrBlank()) {
                        input = if (input.isBlank()) spoken else "$input $spoken"
                    }
                }
                val platform = PlatformActions(
                    speak = this@MainActivity::speak,
                    share = this@MainActivity::share,
                    startVoiceInput = {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask JARVIS")
                        try {
                            speechLauncher.launch(intent)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(this, "Speech recognition isn't available on this phone.", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                JarvisApp(viewModel, platform, input) { input = it }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setForeground(true)
    }

    override fun onStop() {
        viewModel.setForeground(false)
        tts?.stop()
        super.onStop()
    }

    override fun onDestroy() {
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun speak(text: String) {
        val clean = text.replace(Regex("```[\\s\\S]*?```"), " code omitted. ")
            .replace(Regex("[*_`#>]"), "")
        val existing = tts
        if (existing != null && ttsReady) {
            existing.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "jarvis-reply")
            return
        }
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "jarvis-reply")
            else Toast.makeText(this, "Text-to-speech isn't available.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share reply"))
    }
}
