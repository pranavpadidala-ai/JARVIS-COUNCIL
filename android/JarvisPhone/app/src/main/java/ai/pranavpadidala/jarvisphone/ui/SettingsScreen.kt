@file:OptIn(ExperimentalMaterial3Api::class)

package ai.pranavpadidala.jarvisphone.ui

import ai.pranavpadidala.jarvisphone.ChatViewModel
import ai.pranavpadidala.jarvisphone.ConnectionState
import ai.pranavpadidala.jarvisphone.UiState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Pair the phone with the laptop's JARVIS phone bridge. */
@Composable
fun SettingsScreen(state: UiState, viewModel: ChatViewModel) {
    val paired = state.config != null
    var host by remember { mutableStateOf(state.config?.host ?: "") }
    var port by remember { mutableStateOf(state.config?.port?.toString() ?: "47821") }
    var token by remember { mutableStateOf(state.config?.token ?: "") }
    var showToken by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = paired) { viewModel.closeSettings() }

    Scaffold(
        containerColor = JarvisColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = JarvisColors.Background),
                title = { Text(if (paired) "Laptop connection" else "Connect to your laptop") },
                navigationIcon = {
                    if (paired) {
                        IconButton(onClick = viewModel::closeSettings) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                JarvisAvatar(size = 44)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("JARVIS on your phone", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (state.connection == ConnectionState.Online) "Connected" else "Talks to JARVIS on your laptop",
                        fontSize = 13.sp,
                        color = if (state.connection == ConnectionState.Online) JarvisColors.Success else JarvisColors.TextSecondary
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(JarvisColors.Surface)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("How it works", fontWeight = FontWeight.SemiBold)
                Step("1", "Install Tailscale on your laptop and phone and sign in to the same account.")
                Step("2", "On the laptop, run scripts\\Configure-JarvisPhoneBridge.ps1 once. It shows the address and token.")
                Step("3", "Enter them below. The token is encrypted with Android Keystore on this phone.")
                Step("4", "Every request you send waits for your approval in JARVIS on the laptop.")
            }

            Spacer(Modifier.height(20.dp))
            Field("Laptop Tailscale address", host, { host = it; error = null }, "100.x.y.z", KeyboardType.Uri)
            Field("Port", port, { port = it.filter(Char::isDigit).take(5); error = null }, "47821", KeyboardType.Number)
            Field(
                label = "Bridge token",
                value = token,
                onChange = { token = it; error = null },
                placeholder = "Paste the token from your laptop",
                keyboard = KeyboardType.Password,
                visual = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    IconButton(onClick = { showToken = !showToken }) {
                        Icon(
                            if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showToken) "Hide token" else "Show token"
                        )
                    }
                }
            )

            error?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = JarvisColors.Danger, fontSize = 13.sp)
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    busy = true
                    viewModel.saveConnection(host, port.toIntOrNull() ?: 0, token) { result ->
                        busy = false
                        error = result
                    }
                },
                enabled = !busy && host.isNotBlank() && token.isNotBlank(),
                shape = RoundedCornerShape(28.dp),
                colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.TextPrimary, contentColor = Color(0xFF0D0D0D)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color(0xFF0D0D0D))
                } else {
                    Text(if (paired) "Save and reconnect" else "Connect", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (paired) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = viewModel::forgetConnection, modifier = Modifier.fillMaxWidth()) {
                    Text("Forget this laptop", color = JarvisColors.Danger)
                }
            }

            Spacer(Modifier.height(24.dp))
            Text(
                "The bridge only accepts Tailscale addresses. Never expose it to the public internet or forward its port on your router.",
                fontSize = 12.sp,
                color = JarvisColors.TextTertiary
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Step(number: String, text: String) {
    Row {
        Text(number, color = JarvisColors.Accent, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(20.dp))
        Text(text, fontSize = 14.sp, color = JarvisColors.TextSecondary)
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardType,
    visual: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = JarvisColors.TextTertiary) },
        singleLine = true,
        visualTransformation = visual,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        trailingIcon = trailing,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = JarvisColors.Accent,
            unfocusedBorderColor = JarvisColors.Border,
            focusedLabelColor = JarvisColors.Accent,
            cursorColor = JarvisColors.Accent
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    )
}
