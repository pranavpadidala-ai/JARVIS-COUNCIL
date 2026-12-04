package ai.pranavpadidala.jarvisphone

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

enum class Screen { Chat, Settings }

data class UiState(
    val threads: List<ChatThread> = emptyList(),
    val currentThreadId: String? = null,
    val screen: Screen = Screen.Chat,
    val config: AiConfig? = null,
    val generating: Boolean = false,
    val memories: List<String> = emptyList()
) {
    val currentThread: ChatThread? get() = threads.firstOrNull { it.id == currentThreadId }
}

/**
 * Everything happens on the phone: chats, memory and calls to the AI provider.
 * The phone app is fully independent of the laptop app.
 */
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ChatRepository(application)
    private val configStore = AiConfigStore(application)
    private val memoryStore = MemoryStore(application)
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
            memories = memoryStore.load()
        )
    }

    // ---------------------------------------------------------------- navigation

    fun openSettings() = _state.update { it.copy(screen = Screen.Settings) }

    fun closeSettings() {
        if (_state.value.config != null) _state.update { it.copy(screen = Screen.Chat) }
    }

    fun newChat() {
        if (_state.value.generating) stop()
        _state.update { it.copy(currentThreadId = null, screen = Screen.Chat) }
    }

    fun openThread(id: String) {
        if (_state.value.generating) stop()
        _state.update { it.copy(currentThreadId = id, screen = Screen.Chat) }
    }

    fun renameThread(id: String, title: String) {
        val clean = title.trim().take(80)
        if (clean.isNotEmpty()) mutateThread(id) { it.copy(title = clean) }
    }

    fun togglePin(id: String) = mutateThread(id) { it.copy(pinned = !it.pinned) }

    fun deleteThread(id: String) {
        if (_state.value.currentThreadId == id && _state.value.generating) stop()
        _state.update { s ->
            s.copy(
                threads = s.threads.filterNot { it.id == id },
                currentThreadId = if (s.currentThreadId == id) null else s.currentThreadId
            )
        }
        persist()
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
                _state.update { it.copy(config = config, screen = Screen.Chat) }
                onResult(null)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                onResult("Couldn't reach the AI: " + (ex.message ?: ex.javaClass.simpleName))
            }
        }
    }

    fun forgetConfig() {
        configStore.clear()
        _state.update { it.copy(config = null, screen = Screen.Settings) }
    }

    fun deleteMemory(index: Int) {
        val updated = _state.value.memories.filterIndexed { i, _ -> i != index }
        setMemories(updated)
    }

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

    // ---------------------------------------------------------------- messaging

    fun send(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty() || _state.value.generating) return
        if (_state.value.config == null) {
            openSettings()
            return
        }

        val threadId = ensureThread(prompt)
        mutateThread(threadId) { it.copy(messages = it.messages + ChatMessage(role = Role.User, text = prompt), updatedAt = now()) }

        val local = handleLocalCommand(prompt)
        if (local != null) {
            mutateThread(threadId) { it.copy(messages = it.messages + ChatMessage(role = Role.Assistant, text = local, model = "on-device")) }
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
        val history = thread.messages
            .filter { it.status == MessageStatus.Done && !(it.role == Role.Assistant && it.model == "on-device") }
            .takeLast(MAX_CONTEXT_MESSAGES)
            .map { Turn(it.role, it.text) }
        val reply = ChatMessage(role = Role.Assistant, text = "", status = MessageStatus.Streaming, model = config.model)
        mutateThread(threadId) { it.copy(messages = it.messages + reply) }

        val client = AiClient(config)
        activeClient = client
        _state.update { it.copy(generating = true) }
        generation = viewModelScope.launch {
            val buffer = StringBuilder()
            var lastPush = 0L
            try {
                client.stream(systemPrompt(), history) { delta ->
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

    private fun systemPrompt(): String {
        val date = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.getDefault()).format(Date())
        val memories = _state.value.memories
        return buildString {
            append("You are JARVIS, a helpful, concise personal AI assistant running in the user's phone app. ")
            append("Answer clearly, use Markdown for structure when useful, and say when you are unsure. ")
            append("You cannot browse the web, open files or control devices from the phone. ")
            append("Current local date and time: $date.")
            if (memories.isNotEmpty()) {
                append("\n\nThings the user asked you to remember:\n")
                memories.forEach { append("- ").append(it).append('\n') }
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

                Everything else is answered by your configured AI (${_state.value.config?.provider?.label ?: "not set"}).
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
        val thread = ChatThread(title = ChatRepository.suggestTitle(prompt))
        _state.update { it.copy(threads = listOf(thread) + it.threads, currentThreadId = thread.id) }
        return thread.id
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

    private companion object {
        const val MAX_CONTEXT_MESSAGES = 30
    }
}
