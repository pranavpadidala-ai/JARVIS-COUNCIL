package ai.pranavpadidala.jarvisphone

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

enum class ConnectionState { NotPaired, Checking, Online, Offline }
enum class Screen { Chat, Settings }

data class UiState(
    val threads: List<ChatThread> = emptyList(),
    val currentThreadId: String? = null,
    val screen: Screen = Screen.Chat,
    val connection: ConnectionState = ConnectionState.NotPaired,
    val connectionMessage: String = "",
    val config: BridgeConfigStore.Config? = null,
    val pendingCount: Int = 0
) {
    val currentThread: ChatThread? get() = threads.firstOrNull { it.id == currentThreadId }
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ChatRepository(application)
    private val configStore = BridgeConfigStore(application)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var pollJob: Job? = null
    // Single thread so encrypted saves are written in order.
    private val saveDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    init {
        val threads = sorted(repository.load())
        val config = try {
            configStore.load()
        } catch (_: Exception) {
            configStore.clear()
            null
        }
        _state.value = UiState(
            threads = threads,
            config = config,
            connection = if (config == null) ConnectionState.NotPaired else ConnectionState.Checking,
            screen = if (config == null) Screen.Settings else Screen.Chat,
            pendingCount = threads.sumOf { t -> t.messages.count { it.isPending } }
        )
    }

    // ---------------------------------------------------------------- lifecycle

    /** Poll the laptop only while the app is visible. */
    fun setForeground(foreground: Boolean) {
        pollJob?.cancel()
        if (!foreground) return
        pollJob = viewModelScope.launch {
            while (isActive) {
                refresh()
                delay(if (_state.value.pendingCount > 0) 3_000L else 20_000L)
            }
        }
    }

    // ---------------------------------------------------------------- navigation

    fun openSettings() = _state.update { it.copy(screen = Screen.Settings) }

    fun closeSettings() {
        if (_state.value.config != null) _state.update { it.copy(screen = Screen.Chat) }
    }

    fun newChat() = _state.update { it.copy(currentThreadId = null, screen = Screen.Chat) }

    fun openThread(id: String) = _state.update { it.copy(currentThreadId = id, screen = Screen.Chat) }

    fun renameThread(id: String, title: String) {
        val clean = title.trim().take(80)
        if (clean.isNotEmpty()) mutateThread(id) { it.copy(title = clean) }
    }

    fun togglePin(id: String) = mutateThread(id) { it.copy(pinned = !it.pinned) }

    fun deleteThread(id: String) {
        _state.update { s ->
            s.copy(
                threads = s.threads.filterNot { it.id == id },
                currentThreadId = if (s.currentThreadId == id) null else s.currentThreadId
            )
        }
        persist()
    }

    // ---------------------------------------------------------------- pairing

    fun saveConnection(host: String, port: Int, token: String, onResult: (String?) -> Unit) {
        val config = BridgeConfigStore.Config(host.trim(), port, token.trim())
        val error = when {
            !BridgeClient.isTailscaleIpv4(config.host) -> "Use the laptop's Tailscale IPv4 address (100.64.x.x to 100.127.x.x)."
            config.port !in 1024..65535 -> "Enter a port from 1024 to 65535."
            config.token.toByteArray(Charsets.UTF_8).size < 32 -> "The bridge token must be at least 32 characters."
            else -> null
        }
        if (error != null) {
            onResult(error)
            return
        }
        _state.update { it.copy(connection = ConnectionState.Checking, connectionMessage = "Connecting…") }
        viewModelScope.launch {
            try {
                BridgeClient(config).health()
                configStore.save(config)
                _state.update {
                    it.copy(config = config, connection = ConnectionState.Online, connectionMessage = "Connected", screen = Screen.Chat)
                }
                onResult(null)
                refresh()
            } catch (ex: Exception) {
                _state.update { it.copy(connection = ConnectionState.Offline, connectionMessage = ex.message ?: "Connection failed") }
                onResult("Couldn't reach JARVIS: " + (ex.message ?: ex.javaClass.simpleName))
            }
        }
    }

    fun forgetConnection() {
        configStore.clear()
        _state.update {
            it.copy(config = null, connection = ConnectionState.NotPaired, connectionMessage = "", screen = Screen.Settings)
        }
    }

    // ---------------------------------------------------------------- messaging

    fun send(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty()) return
        val config = _state.value.config ?: run { openSettings(); return }

        val existing = _state.value.currentThread
        val id: String = if (existing != null) {
            existing.id
        } else {
            val thread = ChatThread(title = ChatRepository.suggestTitle(prompt))
            _state.update { it.copy(threads = listOf(thread) + it.threads, currentThreadId = thread.id) }
            thread.id
        }

        val requestId = UUID.randomUUID().toString()
        val message = ChatMessage(role = Role.User, text = prompt.take(2000), requestId = requestId, status = DeliveryStatus.Sending)
        mutateThread(id) { it.copy(messages = it.messages + message, updatedAt = System.currentTimeMillis()) }

        viewModelScope.launch {
            try {
                val command = BridgeClient(config).enqueue(requestId, message.text)
                updateMessage(message.id) { it.copy(commandId = command.id, status = DeliveryStatus.Queued) }
                _state.update { it.copy(connection = ConnectionState.Online) }
                restartFastPolling()
            } catch (ex: Exception) {
                updateMessage(message.id) { it.copy(status = DeliveryStatus.SendFailed) }
                _state.update { it.copy(connection = ConnectionState.Offline, connectionMessage = ex.message ?: "Offline") }
            }
        }
    }

    fun retry(messageId: String) {
        val message = findMessage(messageId) ?: return
        val threadId = _state.value.threads.firstOrNull { t -> t.messages.any { it.id == messageId } }?.id ?: return
        // Drop the failed attempt (and any error reply after it) and send again.
        mutateThread(threadId) { thread ->
            val index = thread.messages.indexOfFirst { it.id == messageId }
            thread.copy(messages = thread.messages.take(index))
        }
        _state.update { it.copy(currentThreadId = threadId) }
        send(message.text)
    }

    fun cancel(messageId: String) {
        val message = findMessage(messageId) ?: return
        val config = _state.value.config ?: return
        val commandId = message.commandId ?: return
        viewModelScope.launch {
            try {
                BridgeClient(config).cancel(commandId)
                updateMessage(messageId) { it.copy(status = DeliveryStatus.Cancelled) }
            } catch (ex: Exception) {
                _state.update { it.copy(connectionMessage = "Couldn't cancel: " + (ex.message ?: "error")) }
                refresh()
            }
        }
    }

    fun refresh() {
        val config = _state.value.config ?: return
        viewModelScope.launch {
            try {
                val remote = BridgeClient(config).list().associateBy { it.requestId }
                _state.update { it.copy(connection = ConnectionState.Online, connectionMessage = "Connected") }
                reconcile(remote)
            } catch (ex: Exception) {
                _state.update { it.copy(connection = ConnectionState.Offline, connectionMessage = ex.message ?: "Laptop unreachable") }
            }
        }
    }

    private fun reconcile(remote: Map<String, RemoteCommand>) {
        var changed = false
        val threads = _state.value.threads.map { thread ->
            val updated = mutableListOf<ChatMessage>()
            var threadChanged = false
            for (message in thread.messages) {
                val command = message.requestId?.let { remote[it] }
                if (message.role != Role.User || command == null ||
                    message.status !in setOf(DeliveryStatus.Queued, DeliveryStatus.Processing, DeliveryStatus.Sending)
                ) {
                    updated += message
                    continue
                }
                val newStatus = when (command.status.lowercase()) {
                    "queued" -> DeliveryStatus.Queued
                    "processing" -> DeliveryStatus.Processing
                    "completed" -> DeliveryStatus.Completed
                    "failed" -> DeliveryStatus.Failed
                    "cancelled" -> DeliveryStatus.Cancelled
                    else -> message.status
                }
                updated += message.copy(status = newStatus, commandId = command.id)
                if (newStatus == DeliveryStatus.Completed || newStatus == DeliveryStatus.Failed) {
                    updated += ChatMessage(
                        role = Role.Assistant,
                        text = command.result ?: if (newStatus == DeliveryStatus.Failed) "JARVIS couldn't complete this request." else "(No reply text)",
                        isError = newStatus == DeliveryStatus.Failed
                    )
                }
                if (newStatus != message.status) threadChanged = true
            }
            if (threadChanged) {
                changed = true
                thread.copy(messages = updated, updatedAt = System.currentTimeMillis())
            } else thread
        }
        if (changed) {
            _state.update { it.copy(threads = sorted(threads)) }
            persist()
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun restartFastPolling() {
        if (pollJob?.isActive == true) setForeground(true)
    }

    private fun findMessage(id: String): ChatMessage? =
        _state.value.threads.asSequence().flatMap { it.messages.asSequence() }.firstOrNull { it.id == id }

    private fun updateMessage(id: String, transform: (ChatMessage) -> ChatMessage) {
        _state.update { s ->
            s.copy(threads = s.threads.map { t ->
                if (t.messages.none { it.id == id }) t
                else t.copy(messages = t.messages.map { if (it.id == id) transform(it) else it })
            })
        }
        persist()
    }

    private fun mutateThread(id: String, transform: (ChatThread) -> ChatThread) {
        _state.update { s -> s.copy(threads = sorted(s.threads.map { if (it.id == id) transform(it) else it })) }
        persist()
    }

    private fun persist() {
        _state.update { s -> s.copy(pendingCount = s.threads.sumOf { t -> t.messages.count { it.isPending } }) }
        val snapshot = _state.value.threads
        viewModelScope.launch(saveDispatcher) {
            runCatching { repository.save(snapshot) }
        }
    }

    override fun onCleared() {
        saveDispatcher.close()
        super.onCleared()
    }

    private fun sorted(threads: List<ChatThread>) =
        threads.sortedWith(compareByDescending<ChatThread> { it.pinned }.thenByDescending { it.updatedAt })
}
