package ai.pranavpadidala.jarvisphone.ui

import ai.pranavpadidala.jarvisphone.ChatViewModel
import ai.pranavpadidala.jarvisphone.Listener
import ai.pranavpadidala.jarvisphone.MessageStatus
import ai.pranavpadidala.jarvisphone.Role
import ai.pranavpadidala.jarvisphone.Speaker
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private enum class VoicePhase { Listening, Thinking, Speaking, Paused }

/**
 * Hands-free conversation, like ChatGPT/Claude voice mode: listen → answer →
 * speak → listen again. Messages are added to the current chat as normal.
 */
@Composable
fun VoiceModeOverlay(viewModel: ChatViewModel, speaker: Speaker, onClose: () -> Unit) {
    val context = LocalContext.current
    val listener = remember { Listener(context) }
    var phase by remember { mutableStateOf(VoicePhase.Listening) }
    var caption by remember { mutableStateOf("") }
    var level by remember { mutableFloatStateOf(0f) }
    var paused by remember { mutableStateOf(false) }
    var skipSpeech by remember { mutableIntStateOf(0) }

    BackHandler(onBack = onClose)
    DisposableEffect(Unit) {
        onDispose {
            speaker.stop()
            viewModel.stop()
        }
    }

    LaunchedEffect(paused) {
        if (paused) {
            phase = VoicePhase.Paused
            caption = "Paused — tap the microphone to continue"
            return@LaunchedEffect
        }
        if (!listener.isAvailable) {
            caption = "Speech recognition isn't available on this phone."
            phase = VoicePhase.Paused
            return@LaunchedEffect
        }
        var misses = 0
        while (true) {
            phase = VoicePhase.Listening
            caption = "Listening…"
            level = 0f
            val heard = listener.listen(onPartial = { caption = it }, onLevel = { level = it })
            level = 0f
            if (heard == null) {
                caption = "Couldn't hear you. Trying again…"
                delay(800)
                if (++misses >= 3) { paused = true; break }
                continue
            }
            if (heard.isBlank()) {
                if (++misses >= 3) { paused = true; break }
                continue
            }
            misses = 0
            caption = heard
            phase = VoicePhase.Thinking
            viewModel.send(heard)
            // Wait for the reply to finish streaming.
            viewModel.state.first { !it.generating }
            val reply = viewModel.state.value.currentThread?.messages?.lastOrNull()
            if (reply == null || reply.role != Role.Assistant) continue
            phase = VoicePhase.Speaking
            caption = reply.text.substringBefore("\n\n**Sources**").take(280)
            if (reply.status == MessageStatus.Error) {
                speaker.speak("Sorry, that didn't work. " + reply.text.take(140))
            } else {
                val skipAt = skipSpeech
                speaker.speak(reply.text)
                if (skipSpeech != skipAt) delay(150)
            }
        }
    }

    val transition = rememberInfiniteTransition(label = "orb")
    val breathe by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(tween(if (phase == VoicePhase.Thinking) 500 else 1400), RepeatMode.Reverse),
        label = "breathe"
    )
    val orbScale by animateFloatAsState(
        targetValue = when (phase) {
            VoicePhase.Listening -> 1f + level * 0.25f
            VoicePhase.Paused -> 0.85f
            else -> breathe
        },
        label = "orbScale"
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0B0B))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                // Tap anywhere while JARVIS is speaking to interrupt and talk.
                if (phase == VoicePhase.Speaking) {
                    skipSpeech++
                    speaker.stop()
                }
            }
            .systemBarsPadding()
    ) {
        Text(
            when (phase) {
                VoicePhase.Listening -> "Listening"
                VoicePhase.Thinking -> "Thinking"
                VoicePhase.Speaking -> "Speaking · tap to interrupt"
                VoicePhase.Paused -> "Paused"
            },
            color = JarvisColors.TextSecondary,
            fontSize = 14.sp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 24.dp)
        )

        Box(
            Modifier
                .align(Alignment.Center)
                .size(200.dp)
                .scale(orbScale)
                .clip(CircleShape)
                .background(JarvisColors.AvatarGradient)
        )

        Text(
            caption,
            color = JarvisColors.TextPrimary,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
            maxLines = 6,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(top = 300.dp, start = 32.dp, end = 32.dp)
        )

        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(48.dp)
        ) {
            IconButton(
                onClick = { paused = !paused; speaker.stop() },
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(JarvisColors.Surface)
            ) {
                Icon(if (paused) Icons.Outlined.Mic else Icons.Outlined.MicOff, contentDescription = if (paused) "Resume" else "Pause")
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(JarvisColors.Danger.copy(alpha = 0.85f))
            ) {
                Icon(Icons.Outlined.Close, contentDescription = "End voice mode")
            }
        }
    }
}
