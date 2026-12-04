package ai.pranavpadidala.jarvisphone

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

enum class Screen { Chat, Settings }

data class UiState(
    val threads: List<ChatThread> = emptyList(),
    val currentThreadId: String? = null,
    val screen: Screen = Screen.Chat,
    val config: AiConfig? = null,
    val generating: Boolean = false,
    val memories: List<String> = emptyList(),
    val profile: Profile = Profile(),
    val webSearch: Boolean = false,
    val temporaryNext: Boolean = false,
    val draftImages: List<String> = emptyList(),
    val draftFiles: List<FileAttachment> = emptyList(),
    val notice: String? = null
) {
    val currentThread: ChatThread? get() = threads.firstOrNull { it.id == currentThreadId }
    val historyThreads: List<ChatThread> get() = threads.filterNot { it.temporary }
    val isTemporary: Boolean get() = currentThread?.temporary ?: temporaryNext
    val canSearchWeb: Boolean get() = config?.provider == Provider.Gemini
}

/**
 * Everything happens on the phone: chats, memory and calls to the AI provider.
 * The phone app is fully independent of the laptop app.
 */
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ChatRepository(application)
    private val configStore = AiConfigStore(application)
    private val memoryStore = MemoryStore(application)
    private val profileStore = ProfileStore(application)
    private val attachments = AttachmentStore(application)
    private val saveDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var generation: Job? = null
    private var activeClient: AiClient? = null

    init {
        val config = configStore.load()
        _state.value = UiState(
            threads = sorted(repository.load()),
            config = config,
            screen = if (config == null) Screen.Settings else Screen.Chat,
            memories = memoryStore.load(),
            profile = profileStore.load()
        )
    }

    // ---------------------------------------------------------------- navigation

    fun openSettings() = _state.update { it.copy(screen = Screen.Settings) }

    fun closeSettings() {
        if (_state.value.config != null) _state.update { it.copy(screen = Screen.Chat) }
    }

    fun newChat(temporary: Boolean = false) {
        if (_state.value.generating) stop()
        _state.update {
            it.copy(
                threads = dropTemporary(it.threads),
                currentThreadId = null,
                screen = Screen.Chat,
                temporaryNext = temporary
            )
        }
    }

    /** Toggle "temporary chat" for the empty new-chat screen. */
    fun toggleTemporary() {
        if (_state.value.currentThread?.messages?.isNotEmpty() == true) newChat(temporary = true)
        else _state.update { it.copy(temporaryNext = !it.temporaryNext) }
    }

    fun openThread(id: String) {
        if (_state.value.generating) stop()
        _state.update { it.copy(threads = dropTemporary(it.threads), currentThreadId = id, screen = Screen.Chat, temporaryNext = false) }
    }

    fun renameThread(id: String, title: String) {
        val clean = title.trim().take(80)
        if (clean.isNotEmpty()) mutateThread(id) { it.copy(title = clean) }
    }

    fun togglePin(id: String) = mutateThread(id) { it.copy(pinned = !it.pinned) }

    fun deleteThread(id: String) {
        if (_state.value.currentThreadId == id && _state.value.generating) stop()
        val removed = _state.value.threads.firstOrNull { it.id == id }
        _state.update { s ->
            s.copy(
                threads = s.threads.filterNot { it.id == id },
                currentThreadId = if (s.currentThreadId == id) null else s.currentThreadId
            )
        }
        removed?.let { deleteImagesOf(listOf(it)) }
        persist()
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    /** The whole chat as Markdown, for sharing/exporting. */
    fun exportMarkdown(id: String): String {
        val thread = _state.value.threads.firstOrNull { it.id == id } ?: return ""
        return buildString {
            append("# ").append(thread.title).append("\n\n")
            thread.messages.forEach { m ->
                append(if (m.role == Role.User) "**You:**\n\n" else "**JARVIS:**\n\n")
                append(m.text.trim())
                m.files.forEach { append("\n\n_Attached file: ").append(it.name).append('_') }
                if (m.images.isNotEmpty()) append("\n\n_").append(m.images.size).append(" image(s) attached_")
                append("\n\n---\n\n")
            }
        }
    }

    // ---------------------------------------------------------------- settings

    /** Validates, tests with a tiny request, and saves the provider settings. */
    fun saveConfig(config: AiConfig, onResult: (String?) -> Unit) {
        val error = validate(config)
        if (error != null) {
            onResult(error)
            return
        }
        viewModelScope.launch {
            try {
                AiClient(config).stream("Reply with the single word: ready", listOf(Turn(Role.User, "ping"))) {}
                configStore.save(config)
                _state.update { it.copy(config = config, screen = Screen.Chat, webSearch = it.webSearch && config.provider == Provider.Gemini) }
                onResult(null)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                onResult("Couldn't reach the AI: " + (ex.message ?: ex.javaClass.simpleName))
            }
        }
    }

    /** Switch to another saved model from the top bar (no test request). */
    fun selectModel(model: String) {
        val config = _state.value.config ?: return
        if (model == config.model) return
        val updated = config.copy(model = model, otherModels = (listOf(config.model) + config.otherModels).filter { it != model }.distinct())
        configStore.save(updated)
        _state.update { it.copy(config = updated) }
    }

    fun forgetConfig() {
        configStore.clear()
        _state.update { it.copy(config = null, screen = Screen.Settings) }
    }

    fun saveProfile(profile: Profile) {
        _state.update { it.copy(profile = profile, notice = "Personalization saved") }
        viewModelScope.launch(saveDispatcher) { runCatching { profileStore.save(profile) } }
    }

    fun deleteMemory(index: Int) {
        val updated = _state.value.memories.filterIndexed { i, _ -> i != index }
        setMemories(updated)
    }

    fun toggleWebSearch() = _state.update { it.copy(webSearch = !it.webSearch && it.canSearchWeb) }

    private fun validate(config: AiConfig): String? {
        if (config.model.isBlank()) return "Enter a model name."
        if (config.provider.needsKey && config.apiKey.isBlank()) return "Enter your ${config.provider.label} API key."
        if (config.provider.needsUrl) {
            val url = config.baseUrl.trim()
            if (!url.startsWith("http://") && !url.startsWith("https://")) return "Enter the server address, starting with http:// or https://."
            if (url.contains("100.x.y.z") || url.contains("your-server.example.com")) return "Replace the example address with your server's address."
        }
        return null
    }

    // ---------------------------------------------------------------- attachments

    fun attachImage(uri: Uri) {
        if (_state.value.draftImages.size >= MAX_IMAGES) {
            _state.update { it.copy(notice = "You can attach up to $MAX_IMAGES images per message.") }
            return
        }
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = getApplication<Application>().contentResolver
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= MAX_IMAGE_SIDE || bounds.outHeight / (sample * 2) >= MAX_IMAGE_SIDE) sample *= 2
                    val decoded = resolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                    } ?: return@runCatching null
                    val scale = MAX_IMAGE_SIDE.toFloat() / maxOf(decoded.width, decoded.height)
                    val bitmap = if (scale < 1f) {
                        Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true)
                    } else decoded
                    val bytes = ByteArrayOutputStream().use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        out.toByteArray()
                    }
                    val newId = UUID.randomUUID().toString().replace("-", "")
                    attachments.save(newId, Base64.encodeToString(bytes, Base64.NO_WRAP))
                    newId
                }.getOrNull()
            }
            if (id == null) _state.update { it.copy(notice = "Couldn't read that image.") }
            else _state.update { it.copy(draftImages = it.draftImages + id) }
        }
    }

    fun attachFile(uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = getApplication<Application>().contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: "file.txt"
                    val text = resolver.openInputStream(uri)?.use { stream ->
                        stream.bufferedReader(Charsets.UTF_8).readText()
                    } ?: return@runCatching null
                    if (text.contains('\u0000')) return@runCatching null // binary file
                    FileAttachment(name, if (text.length > MAX_FILE_CHARS) text.take(MAX_FILE_CHARS) + "\n…(truncated)" else text)
                }.getOrNull()
            }
            if (file == null) _state.update { it.copy(notice = "Only text files (txt, md, csv, json, code…) can be attached.") }
            else _state.update { it.copy(draftFiles = it.draftFiles + file) }
        }
    }

    fun removeDraftImage(id: String) {
        attachments.delete(id)
        _state.update { it.copy(draftImages = it.draftImages - id) }
    }

    fun removeDraftFile(file: FileAttachment) = _state.update { it.copy(draftFiles = it.draftFiles - file) }

    /** Loads an attached image (base64 JPEG) for display. */
    suspend fun loadImage(id: String): ByteArray? = withContext(Dispatchers.IO) {
        attachments.loadBase64(id)?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
    }

    // ---------------------------------------------------------------- messaging

    /**
     * Sends a message. With [editOf], the conversation is rewound to that earlier
     * message and continues from the edited text (like editing in ChatGPT/Claude).
     */
    fun send(text: String, editOf: String? = null) {
        val prompt = text.trim()
        val s = _state.value
        if ((prompt.isEmpty() && s.draftImages.isEmpty() && s.draftFiles.isEmpty()) || s.generating) return
        if (s.config == null) {
            openSettings()
            return
        }

        val threadId = ensureThread(prompt.ifBlank { s.draftFiles.firstOrNull()?.name ?: "Image" })
        if (editOf != null) {
            mutateThread(threadId) { thread ->
                val index = thread.messages.indexOfFirst { it.id == editOf }
                if (index < 0) thread else thread.copy(messages = thread.messages.take(index))
            }
        }
        val message = ChatMessage(role = Role.User, text = prompt, images = s.draftImages, files = s.draftFiles)
        _state.update { it.copy(draftImages = emptyList(), draftFiles = emptyList()) }
        mutateThread(threadId) { it.copy(messages = it.messages + message, updatedAt = now()) }

        val local = if (message.images.isEmpty() && message.files.isEmpty()) handleLocalCommand(prompt) else null
        if (local != null) {
            mutateThread(threadId) { it.copy(messages = it.messages + ChatMessage(role = Role.Assistant, text = local, model = ON_DEVICE)) }
            return
        }
        generate(threadId)
    }

    /** Replace the last reply with a new one. */
    fun regenerate() {
        val thread = _state.value.currentThread ?: return
        if (_state.value.generating) return
        val lastUser = thread.messages.indexOfLast { it.role == Role.User }
        if (lastUser < 0) return
        mutateThread(thread.id) { it.copy(messages = it.messages.take(lastUser + 1)) }
        generate(thread.id)
    }

    fun stop() {
        generation?.cancel()
        activeClient?.abort()
    }

    private fun generate(threadId: String) {
        val config = _state.value.config ?: return
        val thread = _state.value.threads.first { it.id == threadId }
        val context = thread.messages
            .filter { it.status == MessageStatus.Done && it.model != ON_DEVICE }
            .takeLast(MAX_CONTEXT_MESSAGES)
        val reply = ChatMessage(role = Role.Assistant, text = "", status = MessageStatus.Streaming, model = config.model)
        mutateThread(threadId) { it.copy(messages = it.messages + reply) }

        val client = AiClient(config)
        val webSearch = _state.value.webSearch && config.provider == Provider.Gemini
        activeClient = client
        _state.update { it.copy(generating = true) }
        generation = viewModelScope.launch {
            val buffer = StringBuilder()
            var lastPush = 0L
            try {
                val turns = buildTurns(context)
                client.stream(systemPrompt(), turns, webSearch) { delta ->
                    synchronized(buffer) { buffer.append(delta) }
                    val t = System.currentTimeMillis()
                    if (t - lastPush > 50) {
                        lastPush = t
                        val snapshot = synchronized(buffer) { buffer.toString() }
                        updateMessage(threadId, reply.id, save = false) { it.copy(text = snapshot) }
                    }
                }
                val finalText = synchronized(buffer) { buffer.toString() }.ifBlank { "(The model returned an empty reply.)" }
                updateMessage(threadId, reply.id) { it.copy(text = finalText, status = MessageStatus.Done) }
                maybeGenerateTitle(threadId, config)
            } catch (ex: CancellationException) {
                updateMessage(threadId, reply.id) { it.copy(text = synchronized(buffer) { buffer.toString() }, status = MessageStatus.Stopped) }
            } catch (ex: Exception) {
                if (generation?.isCancelled == true) {
                    updateMessage(threadId, reply.id) { it.copy(text = synchronized(buffer) { buffer.toString() }, status = MessageStatus.Stopped) }
                } else {
                    updateMessage(threadId, reply.id) {
                        it.copy(text = ex.message ?: "Something went wrong.", status = MessageStatus.Error)
                    }
                }
            } finally {
                if (activeClient === client) activeClient = null
                _state.update { it.copy(generating = false) }
            }
        }
    }

    /** Images are sent only for recent messages to keep requests small. */
    private suspend fun buildTurns(messages: List<ChatMessage>): List<Turn> = withContext(Dispatchers.IO) {
        messages.mapIndexed { index, m ->
            val recent = index >= messages.size - RECENT_IMAGE_MESSAGES
            val text = buildString {
                append(m.text)
                m.files.forEach { f -> append("\n\n[Attached file: ").append(f.name).append("]\n```\n").append(f.text).append("\n```") }
                if (m.images.isNotEmpty() && !recent) append("\n\n[").append(m.images.size).append(" earlier image(s) not resent]")
            }.ifBlank { "(image)" }
            val images = if (recent) m.images.mapNotNull { attachments.loadBase64(it) } else emptyList()
            Turn(m.role, text, images)
        }
    }

    /** After the first exchange, ask the model for a short title, as ChatGPT/Claude do. */
    private fun maybeGenerateTitle(threadId: String, config: AiConfig) {
        val thread = _state.value.threads.firstOrNull { it.id == threadId } ?: return
        if (thread.temporary || thread.messages.count { it.role == Role.Assistant && it.model != ON_DEVICE } != 1) return
        val first = thread.messages.firstOrNull { it.role == Role.User }?.text?.take(500) ?: return
        if (first.isBlank()) return
        viewModelScope.launch {
            runCatching {
                val title = AiClient(config).stream(
                    "You write very short chat titles. Reply with 2 to 6 words, no quotes, no punctuation at the end.",
                    listOf(Turn(Role.User, "Title for a chat that starts with: $first"))
                ) {}.lines().firstOrNull { it.isNotBlank() }?.trim()?.trim('"', '*', '#', ' ')?.take(60)
                if (!title.isNullOrBlank()) mutateThread(threadId) { it.copy(title = title) }
            }
        }
    }

    private fun systemPrompt(): String {
        val date = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.getDefault()).format(Date())
        val s = _state.value
        return buildString {
            append("You are JARVIS, a helpful, concise personal AI assistant running in the user's phone app. ")
            append("Answer clearly, use Markdown for structure when useful, and say when you are unsure. ")
            if (s.webSearch && s.canSearchWeb) append("Use Google Search for current information and cite what you find. ")
            else append("You cannot browse the web from the phone unless the user turns on web search. ")
            append("Current local date and time: $date.")
            if (s.profile.name.isNotBlank()) append("\n\nThe user's name: ").append(s.profile.name.trim())
            if (s.profile.about.isNotBlank()) append("\n\nAbout the user:\n").append(s.profile.about.trim())
            if (s.profile.style.isNotBlank()) append("\n\nHow the user wants you to respond:\n").append(s.profile.style.trim())
            if (s.memories.isNotEmpty()) {
                append("\n\nThings the user asked you to remember:\n")
                s.memories.forEach { append("- ").append(it).append('\n') }
            }
        }
    }

    /** /remember, /memories, /forget and /help are handled on the phone without calling the AI. */
    private fun handleLocalCommand(prompt: String): String? {
        val lower = prompt.lowercase()
        return when {
            lower.startsWith("/remember ") -> {
                val fact = prompt.substringAfter(' ').trim()
                if (fact.isEmpty()) "Usage: /remember followed by a fact."
                else {
                    setMemories(_state.value.memories + fact.take(500))
                    "Saved to memory on this phone. I'll use it in future chats. Use /memories to review."
                }
            }
            lower == "/memories" -> {
                val facts = _state.value.memories
                if (facts.isEmpty()) "You haven't taught me anything yet. Use /remember followed by a fact."
                else "**What I remember** (remove one with /forget followed by its number):\n\n" +
                    facts.mapIndexed { i, fact -> "${i + 1}. $fact" }.joinToString("\n")
            }
            lower.startsWith("/forget ") -> {
                val index = prompt.substringAfter(' ').trim().toIntOrNull()?.minus(1)
                val facts = _state.value.memories
                if (index == null || index !in facts.indices) "No memory with that number. Use /memories to see the list."
                else {
                    setMemories(facts.filterIndexed { i, _ -> i != index })
                    "Forgot: ${facts[index]}"
                }
            }
            lower == "/help" || lower == "/" -> """
                **Commands**
                - `/remember <fact>` — save something about you
                - `/memories` — list what I remember
                - `/forget <number>` — remove one memory

                **Tips**
                - Long-press your message to edit and resend it.
                - Tap **+** to attach photos or text files.
                - Tap the headphones for hands-free voice mode.
                - Set custom instructions in Settings → Personalization.

                Everything else is answered by ${_state.value.config?.provider?.label ?: "your configured AI"}.
            """.trimIndent()
            else -> null
        }
    }

    private fun setMemories(facts: List<String>) {
        _state.update { it.copy(memories = facts) }
        viewModelScope.launch(saveDispatcher) { runCatching { memoryStore.save(facts) } }
    }

    // ---------------------------------------------------------------- helpers

    private fun ensureThread(prompt: String): String {
        _state.value.currentThread?.let { return it.id }
        val thread = ChatThread(title = ChatRepository.suggestTitle(prompt), temporary = _state.value.temporaryNext)
        _state.update { it.copy(threads = listOf(thread) + it.threads, currentThreadId = thread.id) }
        return thread.id
    }

    private fun dropTemporary(threads: List<ChatThread>): List<ChatThread> {
        val (temporary, kept) = threads.partition { it.temporary }
        deleteImagesOf(temporary)
        return kept
    }

    private fun deleteImagesOf(threads: List<ChatThread>) {
        val ids = threads.flatMap { t -> t.messages.flatMap { it.images } }
        if (ids.isNotEmpty()) viewModelScope.launch(saveDispatcher) { ids.forEach { attachments.delete(it) } }
    }

    private fun updateMessage(threadId: String, messageId: String, save: Boolean = true, transform: (ChatMessage) -> ChatMessage) {
        _state.update { s ->
            s.copy(threads = s.threads.map { t ->
                if (t.id != threadId) t
                else t.copy(messages = t.messages.map { if (it.id == messageId) transform(it) else it })
            })
        }
        if (save) persist()
    }

    private fun mutateThread(id: String, transform: (ChatThread) -> ChatThread) {
        _state.update { s -> s.copy(threads = sorted(s.threads.map { if (it.id == id) transform(it) else it })) }
        persist()
    }

    private fun persist() {
        val snapshot = _state.value.threads
        viewModelScope.launch(saveDispatcher) { runCatching { repository.save(snapshot) } }
    }

    private fun sorted(threads: List<ChatThread>) =
        threads.sortedWith(compareByDescending<ChatThread> { it.pinned }.thenByDescending { it.updatedAt })

    private fun now() = System.currentTimeMillis()

    override fun onCleared() {
        stop()
        saveDispatcher.close()
        super.onCleared()
    }

    companion object {
        const val ON_DEVICE = "on-device"
        private const val MAX_CONTEXT_MESSAGES = 30
        private const val RECENT_IMAGE_MESSAGES = 6
        private const val MAX_IMAGES = 4
        private const val MAX_IMAGE_SIDE = 1280
        private const val MAX_FILE_CHARS = 60_000
    }
}
