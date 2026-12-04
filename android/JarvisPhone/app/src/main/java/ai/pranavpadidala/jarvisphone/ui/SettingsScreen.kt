@file:OptIn(ExperimentalMaterial3Api::class)

package ai.pranavpadidala.jarvisphone.ui

import ai.pranavpadidala.jarvisphone.AiConfig
import ai.pranavpadidala.jarvisphone.ChatViewModel
import ai.pranavpadidala.jarvisphone.Provider
import ai.pranavpadidala.jarvisphone.UiState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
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

/** Choose the AI the phone talks to directly. No laptop is involved. */
@Composable
fun SettingsScreen(state: UiState, viewModel: ChatViewModel) {
    val configured = state.config != null
    var provider by remember { mutableStateOf(state.config?.provider ?: Provider.Gemini) }
    var model by remember { mutableStateOf(state.config?.model ?: provider.defaultModel) }
    var baseUrl by remember { mutableStateOf(state.config?.baseUrl ?: "") }
    var apiKey by remember { mutableStateOf(state.config?.apiKey ?: "") }
    var otherModels by remember { mutableStateOf(state.config?.otherModels?.joinToString(", ") ?: "") }
    var name by remember { mutableStateOf(state.profile.name) }
    var about by remember { mutableStateOf(state.profile.about) }
    var style by remember { mutableStateOf(state.profile.style) }
    var showKey by remember { mutableStateOf(false) }
    // Image creation: null = same provider as chat.
    var imageProvider by remember { mutableStateOf(state.config?.imageProvider) }
    var imageModel by remember { mutableStateOf(state.config?.imageModel ?: "") }
    var imageKey by remember { mutableStateOf(state.config?.imageApiKey ?: "") }
    var imageUrl by remember { mutableStateOf(state.config?.imageBaseUrl ?: "") }
    var showImageKey by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = configured) { viewModel.closeSettings() }

    Scaffold(
        containerColor = JarvisColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = JarvisColors.Background),
                title = { Text(if (configured) "Settings" else "Set up JARVIS") },
                navigationIcon = {
                    if (configured) {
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
                    Text("Works on its own — no laptop needed", fontSize = 13.sp, color = JarvisColors.TextSecondary)
                }
            }

            SectionTitle("AI provider")
            Provider.entries.forEach { option ->
                ProviderOption(
                    provider = option,
                    selected = option == provider,
                    onClick = {
                        if (provider != option) {
                            provider = option
                            model = option.defaultModel
                            baseUrl = if (option.needsUrl) "" else option.defaultBaseUrl
                            apiKey = ""
                            otherModels = ""
                            error = null
                        }
                    }
                )
            }

            SectionTitle("Connection")
            if (provider.needsUrl) {
                Field(
                    label = "Server address",
                    value = baseUrl,
                    onChange = { baseUrl = it.trim(); error = null },
                    placeholder = provider.defaultBaseUrl,
                    keyboard = KeyboardType.Uri
                )
                Text(
                    if (provider == Provider.Ollama)
                        "Your Ollama server, for example an Oracle Cloud VM reached over Tailscale (http://100.x.y.z:11434) or behind HTTPS."
                    else
                        "Base URL ending in /v1, for example vLLM, LM Studio, OmniRoute or OpenRouter.",
                    fontSize = 12.sp,
                    color = JarvisColors.TextTertiary,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            Field("Model", model, { model = it.trim(); error = null }, provider.defaultModel.ifBlank { "model name" }, KeyboardType.Text)
            Field("More models for the switcher (optional)", otherModels, { otherModels = it; error = null }, "comma-separated, e.g. gemini-3.6-pro", KeyboardType.Text)
            Field(
                label = if (provider.needsKey) "API key" else "API key (optional)",
                value = apiKey,
                onChange = { apiKey = it.trim(); error = null },
                placeholder = if (provider.needsKey) "Paste your key" else "Only if your server requires one",
                keyboard = KeyboardType.Password,
                visual = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showKey) "Hide key" else "Show key"
                        )
                    }
                }
            )
            Text(
                "Keys are encrypted on this phone with Android Keystore and sent only to the provider you choose.",
                fontSize = 12.sp,
                color = JarvisColors.TextTertiary
            )

            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = JarvisColors.Danger, fontSize = 13.sp)
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    busy = true
                    val extra = otherModels.split(',').map { it.trim() }.filter { it.isNotEmpty() && it != model }
                    viewModel.saveConfig(AiConfig(provider, model, baseUrl, apiKey, extra, imageProvider, imageModel, imageKey)) { result ->
                        busy = false
                        error = result
                    }
                },
                enabled = !busy,
                shape = RoundedCornerShape(28.dp),
                colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.TextPrimary, contentColor = Color(0xFF0D0D0D)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color(0xFF0D0D0D))
                    Spacer(Modifier.width(10.dp))
                    Text("Testing…", fontSize = 16.sp)
                } else {
                    Text("Save and test", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (configured) {
                TextButton(onClick = viewModel::forgetConfig, modifier = Modifier.fillMaxWidth()) {
                    Text("Remove saved provider and key", color = JarvisColors.Danger)
                }
            }

            SectionTitle("Image creation")
            Text(
                "Create and edit pictures in chat (tap + → Create image, or say \"draw…\"). " +
                    "Gemini and OpenAI make images in the cloud. \"Local\" uses your own image server " +
                    "(OpenAI-style, e.g. LocalAI or stable-diffusion.cpp on your PC or Oracle Cloud). Ollama chat can't make images.",
                fontSize = 12.sp,
                color = JarvisColors.TextTertiary,
                modifier = Modifier.padding(bottom = 4.dp)
            )
            val effectiveImageProvider = imageProvider ?: provider
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                listOf<Provider?>(null, Provider.Gemini, Provider.OpenAI, Provider.Compatible).forEach { option ->
                    FilterChip(
                        selected = imageProvider == option,
                        onClick = { imageProvider = option; imageModel = "" },
                        label = {
                            Text(
                                when (option) {
                                    null -> "Same as chat"
                                    Provider.Gemini -> "Gemini"
                                    Provider.OpenAI -> "OpenAI"
                                    else -> "Local"
                                }
                            )
                        },
                        shape = RoundedCornerShape(18.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = JarvisColors.Accent.copy(alpha = 0.18f),
                            selectedLabelColor = JarvisColors.Accent
                        )
                    )
                }
            }
            if (!effectiveImageProvider.canCreateImages) {
                Text(
                    "${provider.label} can't create images — choose Gemini or OpenAI above.",
                    fontSize = 12.sp,
                    color = JarvisColors.Warning
                )
            } else {
                Field(
                    "Image model",
                    imageModel,
                    { imageModel = it.trim() },
                    if (imageProvider == Provider.Compatible) AiConfig.LOCAL_IMAGE_MODEL else effectiveImageProvider.defaultImageModel.ifBlank { "image model name" },
                    KeyboardType.Text
                )
                if (imageProvider == Provider.Compatible) {
                    Field(
                        "Local image server address",
                        imageUrl,
                        { imageUrl = it.trim() },
                        "http://100.x.y.z:8080/v1",
                        KeyboardType.Uri
                    )
                }
                if (imageProvider != null && imageProvider != provider) {
                    Field(
                        label = if (imageProvider == Provider.Compatible) "Server key (optional)" else "${effectiveImageProvider.label} API key for images",
                        value = imageKey,
                        onChange = { imageKey = it.trim() },
                        placeholder = "Paste your key",
                        keyboard = KeyboardType.Password,
                        visual = if (showImageKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailing = {
                            IconButton(onClick = { showImageKey = !showImageKey }) {
                                Icon(
                                    if (showImageKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = if (showImageKey) "Hide key" else "Show key"
                                )
                            }
                        }
                    )
                }
                Text(
                    "Leave the model empty for the default (${
                        if (imageProvider == Provider.Compatible) AiConfig.LOCAL_IMAGE_MODEL else effectiveImageProvider.defaultImageModel.ifBlank { "set one" }
                    }). " +
                        "Image models are billed by your provider per image.",
                    fontSize = 12.sp,
                    color = JarvisColors.TextTertiary
                )
            }
            if (configured) {
                OutlinedButton(
                    onClick = { viewModel.saveImageSettings(imageProvider, imageModel, imageKey, imageUrl) },
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                ) {
                    Text("Save image settings", color = JarvisColors.TextPrimary)
                }
            }

            SectionTitle("Personalization")
            Text(
                "Custom instructions JARVIS follows in every chat.",
                fontSize = 12.sp,
                color = JarvisColors.TextTertiary,
                modifier = Modifier.padding(bottom = 4.dp)
            )
            Field("What should JARVIS call you?", name, { name = it.take(60) }, "Your name or nickname", KeyboardType.Text)
            MultiField("What should JARVIS know about you?", about, { about = it.take(1500) }, "Work, interests, location, goals…")
            MultiField("How should JARVIS respond?", style, { style = it.take(1500) }, "e.g. Be concise, use metric units, explain with examples")
            OutlinedButton(
                onClick = { viewModel.saveProfile(ai.pranavpadidala.jarvisphone.Profile(name.trim(), about.trim(), style.trim())) },
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            ) {
                Text("Save personalization", color = JarvisColors.TextPrimary)
            }
            state.notice?.takeIf { it == "Personalization saved" }?.let {
                Text("Saved ✓", color = JarvisColors.Success, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }

            SectionTitle("Memory")
            if (state.memories.isEmpty()) {
                Text(
                    "Nothing saved yet. In a chat, type /remember followed by something about you.",
                    fontSize = 13.sp,
                    color = JarvisColors.TextSecondary
                )
            } else {
                state.memories.forEachIndexed { index, fact ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(JarvisColors.Surface)
                            .padding(start = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(fact, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = { viewModel.deleteMemory(index) }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Forget", tint = JarvisColors.TextSecondary)
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = JarvisColors.TextSecondary,
        modifier = Modifier.padding(top = 24.dp, bottom = 8.dp)
    )
}

@Composable
private fun ProviderOption(provider: Provider, selected: Boolean, onClick: () -> Unit) {
    val subtitle = when (provider) {
        Provider.Gemini -> "Cloud · needs a Gemini API key"
        Provider.OpenAI -> "Cloud · needs an OpenAI API key"
        Provider.Ollama -> "Your own server · e.g. Oracle Cloud free VM"
        Provider.Compatible -> "Any server with an OpenAI-style API"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) JarvisColors.Surface else Color.Transparent)
            .border(1.dp, if (selected) JarvisColors.Accent else JarvisColors.Border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(selectedColor = JarvisColors.Accent)
        )
        Spacer(Modifier.width(6.dp))
        Column {
            Text(provider.label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 12.sp, color = JarvisColors.TextSecondary)
        }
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

@Composable
private fun MultiField(label: String, value: String, onChange: (String) -> Unit, placeholder: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = JarvisColors.TextTertiary) },
        minLines = 2,
        maxLines = 6,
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
