package ai.pranavpadidala.jarvisphone

import ai.pranavpadidala.jarvisphone.ui.JarvisApp
import ai.pranavpadidala.jarvisphone.ui.JarvisTheme
import ai.pranavpadidala.jarvisphone.ui.PlatformActions
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * JARVIS phone app: a ChatGPT/Claude-style chat app that talks directly to
 * the AI provider chosen in Settings. It works independently of the laptop.
 */
class MainActivity : ComponentActivity() {
    private val viewModel: ChatViewModel by viewModels()
    private lateinit var speaker: Speaker
    private var speaking: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(0xFF212121.toInt())
        speaker = Speaker(this)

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
                    speaker = speaker,
                    speak = this@MainActivity::speak,
                    share = this@MainActivity::share,
                    shareImage = this@MainActivity::shareImage,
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

    override fun onStop() {
        speaking?.cancel()
        speaker.stop()
        super.onStop()
    }

    override fun onDestroy() {
        speaker.shutdown()
        super.onDestroy()
    }

    /** "Read aloud": tapping again on another reply replaces the current speech. */
    private fun speak(text: String) {
        speaking?.cancel()
        speaking = lifecycleScope.launch {
            if (!speaker.speak(text)) {
                Toast.makeText(this@MainActivity, "Text-to-speech isn't available.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun shareImage(uri: android.net.Uri) {
        val send = Intent(Intent.ACTION_SEND)
            .setType(contentResolver.getType(uri) ?: "image/*")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Share image"))
    }

    private fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share"))
    }
}
