package ai.pranavpadidala.jarvisphone

import android.app.Application
import android.net.Uri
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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
    /** Attachments still being read/compressed. */
    val attaching: Int = 0,
    /** "Create image" mode: the next message makes a picture. */
    val imageMode: Boolean = false,
    val notice: String? = null
) {
    val currentThread: ChatThread? get() = threads.firstOrNull { it.id == currentThreadId }
    val historyThreads: List<ChatThread> get() = threads.filterNot { it.temporary }
    val isTemporary: Boolean get() = currentThread?.temporary ?: temporaryNext
    val canSearchWeb: Boolean get() = config?.provider == Provider.Gemini
    val canCreateImages: Boolean get() = config?.imageConfig() != null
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

    private val attachPermits = Semaphore(2)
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
                if (m.images.isNotEmpty()) {
                    append("\n\n_").append(m.images.size)
                    append(if (m.role == Role.User) " image(s) attached_" else " image(s) created_")
                }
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

    /** Saves "Image creation" settings (no test request; the first image is the test). */
    fun saveImageSettings(provider: Provider?, model: String, apiKey: String, baseUrl: String = "") {
        val config = _state.value.config ?: return
        val updated = config.copy(
            imageProvider = provider,
            imageModel = model.trim(),
            imageApiKey = apiKey.trim(),
            imageBaseUrl = baseUrl.trim().trimEnd('/')
        )
        configStore.save(updated)
        _state.update {
            it.copy(
                config = updated,
                notice = if (updated.imageConfig() != null) "Image creation is ready" else "Image creation needs a Gemini or OpenAI key, or a local server address"
            )
        }
    }

    fun toggleImageMode() {
        if (!_state.value.canCreateImages) {
            _state.update { it.copy(imageMode = false, notice = "Set up image creation in Settings → Image creation.") }
            return
        }
        _state.update { it.copy(imageMode = !it.imageMode) }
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

    /** Adds a photo. There is no limit on how many; each is resized to keep requests fast. */
    fun attachImage(uri: Uri) {
        _state.update { it.copy(attaching = it.attaching + 1) }
        viewModelScope.launch {
            val id = attachPermits.withPermit {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val app = getApplication<Application>()
                        val bytes = Attachments.compressImage(app, uri, MAX_IMAGE_SIDE) ?: return@runCatching null
                        val newId = newId()
                        attachments.save(newId, Base64.encodeToString(bytes, Base64.NO_WRAP))
                        // Keep the full-quality original for on-device edits (resize, convert, compress…).
                        runCatching {
                            val size = Attachments.info(app, uri).size
                            if (size in 1..MAX_ORIGINAL_BYTES) {
                                app.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { original ->
                                    attachments.save(originalOf(newId), Base64.encodeToString(original, Base64.NO_WRAP))
                                }
                            }
                        }
                        newId
                    }.getOrNull()
                }
            }
            _state.update {
                if (id == null) it.copy(attaching = it.attaching - 1, notice = "Couldn't read one of the images.")
                else it.copy(attaching = it.attaching - 1, draftImages = it.draftImages + id)
            }
        }
    }

    /**
     * Adds any file: images, PDFs, Word/PowerPoint/Excel, text and code, audio and video.
     * There is no limit on the number of files.
     */
    fun attachFile(uri: Uri) {
        val app = getApplication<Application>()
        val info = runCatching { Attachments.info(app, uri) }.getOrNull()
        if (info != null && info.mime.startsWith("image/")) {
            attachImage(uri)
            return
        }
        _state.update { it.copy(attaching = it.attaching + 1) }
        viewModelScope.launch {
            val result: Result<FileAttachment> = attachPermits.withPermit {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val meta = info ?: throw IllegalStateException("Couldn't open that file.")
                        if (meta.size > Attachments.MAX_FILE_BYTES) {
                            throw IllegalStateException("${meta.name} is larger than ${Attachments.MAX_FILE_BYTES / (1024 * 1024)} MB.")
                        }
                        val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IllegalStateException("Couldn't open ${meta.name}.")
                        when {
                            Attachments.isBinaryForModel(meta.mime) -> {
                                val id = newId()
                                attachments.save(id, Base64.encodeToString(bytes, Base64.NO_WRAP))
                                FileAttachment(meta.name, "", meta.mime, id, bytes.size.toLong())
                            }
                            Attachments.isOfficeDocument(meta.mime) || meta.name.lowercase().let { n ->
                                n.endsWith(".docx") || n.endsWith(".pptx") || n.endsWith(".xlsx")
                            } -> {
                                val mime = if (Attachments.isOfficeDocument(meta.mime)) meta.mime else Attachments.mimeFromName(meta.name)
                                textAttachment(meta.name, Attachments.extractOfficeText(bytes, mime)
                                    .ifBlank { throw IllegalStateException("${meta.name} has no readable text.") })
                            }
                            else -> {
                                val text = bytes.toString(Charsets.UTF_8)
                                if (text.contains('\u0000')) {
                                    throw IllegalStateException("${meta.name}: this file type can't be read. Try PDF, Office, text, audio or video.")
                                }
                                textAttachment(meta.name, text)
                            }
                        }
                    }
                }
            }
            _state.update { s ->
                result.fold(
                    onSuccess = { s.copy(attaching = s.attaching - 1, draftFiles = s.draftFiles + it) },
                    onFailure = { s.copy(attaching = s.attaching - 1, notice = it.message ?: "Couldn't attach that file.") }
                )
            }
        }
    }

    private fun textAttachment(name: String, text: String): FileAttachment =
        if (text.length <= Attachments.INLINE_TEXT_CHARS) FileAttachment(name, text)
        else {
            val id = newId()
            attachments.save(id, text)
            FileAttachment(name, "", "text/plain", id, text.length.toLong())
        }

    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    fun removeDraftImage(id: String) {
        attachments.delete(id)
        attachments.delete(originalOf(id))
        _state.update { it.copy(draftImages = it.draftImages - id) }
    }

    fun removeDraftFile(file: FileAttachment) {
        file.blobId?.let(attachments::delete)
        _state.update { it.copy(draftFiles = it.draftFiles - file) }
    }

    /** Loads an attached or created image for display. */
    suspend fun loadImage(id: String): ByteArray? = withContext(Dispatchers.IO) {
        attachments.loadBase64(id)?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
    }

    /** Saves a created image to the phone's gallery (Pictures/JARVIS). */
    fun saveImage(id: String, onFallbackShare: (Uri) -> Unit) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val b64 = attachments.loadBase64(id) ?: return@runCatching null
                    val bytes = Base64.decode(b64, Base64.NO_WRAP)
                    val mime = Attachments.imageMime(b64)
                    if (Attachments.saveToGallery(app, bytes, mime)) null else Attachments.shareableImage(app, bytes, mime)
                }
            }
            outcome.fold(
                onSuccess = { shareUri ->
                    if (shareUri == null) _state.update { it.copy(notice = "Saved to Pictures/JARVIS") }
                    else onFallbackShare(shareUri)
                },
                onFailure = { _state.update { it.copy(notice = "Couldn't save the image.") } }
            )
        }
    }

    /** A content:// link to an image, for the share sheet. */
    fun shareImage(id: String, onReady: (Uri) -> Unit) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val b64 = attachments.loadBase64(id) ?: return@runCatching null
                    Attachments.shareableImage(app, Base64.decode(b64, Base64.NO_WRAP), Attachments.imageMime(b64))
                }.getOrNull()
            }
            if (uri != null) onReady(uri) else _state.update { it.copy(notice = "Couldn't share the image.") }
        }
    }

    /** Saves a file JARVIS made (PDF, video, audio…) to the phone: gallery or Downloads/JARVIS. */
    fun saveFile(file: FileAttachment, onFallbackShare: (Uri) -> Unit) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = fileBytes(file) ?: throw IOException("missing")
                    if (Attachments.saveFile(app, bytes, file.name, file.mime)) null else Attachments.shareableFile(app, bytes, file.name)
                }
            }
            outcome.fold(
                onSuccess = { shareUri ->
                    if (shareUri != null) onFallbackShare(shareUri)
                    else _state.update {
                        it.copy(notice = "Saved to " + when {
                            file.mime.startsWith("video/") -> "Movies/JARVIS"
                            file.mime.startsWith("audio/") -> "Music/JARVIS"
                            else -> "Downloads/JARVIS"
                        })
                    }
                },
                onFailure = { _state.update { it.copy(notice = "Couldn't save ${file.name}.") } }
            )
        }
    }

    fun shareFile(file: FileAttachment, onReady: (Uri) -> Unit) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val uri = withContext(Dispatchers.IO) {
                runCatching { fileBytes(file)?.let { Attachments.shareableFile(app, it, file.name) } }.getOrNull()
            }
            if (uri != null) onReady(uri) else _state.update { it.copy(notice = "Couldn't share ${file.name}.") }
        }
    }

    private fun fileBytes(file: FileAttachment): ByteArray? {
        val blobId = file.blobId
        return when {
            blobId == null -> file.text.toByteArray()
            file.isBinary -> attachments.loadBase64(blobId)?.let { Base64.decode(it, Base64.NO_WRAP) }
            else -> attachments.loadBase64(blobId)?.toByteArray()
        }
    }

    /** "Edit image": puts a created image into the composer and switches to image mode. */
    fun editImage(id: String) {
        viewModelScope.launch {
            val copy = withContext(Dispatchers.IO) {
                attachments.loadBase64(id)?.let { b64 -> newId().also { attachments.save(it, b64) } }
            }
            if (copy != null) _state.update { it.copy(draftImages = it.draftImages + copy, imageMode = it.canCreateImages) }
        }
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
        if (s.attaching > 0) {
            _state.update { it.copy(notice = "Still adding attachments…") }
            return
        }
        if (s.config == null) {
            openSettings()
            return
        }
        if (prompt.equals("/image", ignoreCase = true)) {
            toggleImageMode()
            return
        }
        val explicitImage = s.imageMode || prompt.lowercase().startsWith("/image ")
        // Resize/convert/compress/trim… is done on the phone itself, with no AI needed.
        val media = if (explicitImage || editOf != null) null
            else mediaPlan(prompt, s.draftImages, s.draftFiles, s.currentThread?.messages.orEmpty())
        val imageRequest = media == null && prompt.isNotBlank() && (explicitImage || (s.canCreateImages && looksLikeImageRequest(prompt)))

        val threadId = ensureThread(prompt.ifBlank { s.draftFiles.firstOrNull()?.name ?: "Image" })
        if (editOf != null) {
            mutateThread(threadId) { thread ->
                val index = thread.messages.indexOfFirst { it.id == editOf }
                if (index < 0) thread else thread.copy(messages = thread.messages.take(index))
            }
        }
        val shownPrompt = if (prompt.lowercase().startsWith("/image ")) prompt.substring(7).trim() else prompt
        val message = ChatMessage(
            role = Role.User,
            text = shownPrompt,
            images = s.draftImages,
            files = s.draftFiles,
            imageRequest = imageRequest
        )
        _state.update { it.copy(draftImages = emptyList(), draftFiles = emptyList()) }
        mutateThread(threadId) { it.copy(messages = it.messages + message, updatedAt = now()) }

        if (media != null) {
            runMedia(threadId, media.first, media.second)
            return
        }
        if (imageRequest) {
            generateImage(threadId)
            return
        }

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
        val user = thread.messages[lastUser]
        val media = if (thread.messages.getOrNull(lastUser + 1)?.model == ON_DEVICE && !user.imageRequest) {
            mediaPlan(user.text, user.images, user.files, thread.messages.take(lastUser))
        } else null
        mutateThread(thread.id) { it.copy(messages = it.messages.take(lastUser + 1)) }
        when {
            media != null -> runMedia(thread.id, media.first, media.second)
            user.imageRequest -> generateImage(thread.id)
            else -> generate(thread.id)
        }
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
                val turns = buildTurns(context, config.provider)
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

    /**
     * Converts chat messages to model turns. Attachments are sent in full for the
     * most recent messages; older ones are referred to by name to keep requests fast.
     * PDFs become page images for models that can't read PDFs.
     */
    private suspend fun buildTurns(
        messages: List<ChatMessage>,
        provider: Provider,
        includeCreatedImages: Boolean = false
    ): List<Turn> = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        messages.mapIndexed { index, m ->
            val recent = index >= messages.size - RECENT_ATTACHMENT_MESSAGES
            val images = ArrayList<Blob>()
            val files = ArrayList<Blob>()
            val text = StringBuilder(m.text)
            if (m.role == Role.User || includeCreatedImages) {
                if (recent) m.images.forEach { id ->
                    attachments.loadBase64(id)?.let { images += Blob(id, Attachments.imageMime(it), it) }
                }
                else if (m.images.isNotEmpty()) text.append("\n\n[").append(m.images.size).append(" earlier image(s) not resent]")
            } else if (m.images.isNotEmpty()) {
                text.append("\n\n[JARVIS created ").append(m.images.size).append(" image(s) here]")
            }
            m.files.forEach { f ->
                val blobId = f.blobId
                when {
                    !f.isBinary -> {
                        val content = if (blobId != null) attachments.loadBase64(blobId).orEmpty() else f.text
                        if (recent || content.length <= 4000) {
                            text.append("\n\n[Attached file: ").append(f.name).append("]\n```\n").append(content).append("\n```")
                        } else {
                            text.append("\n\n[Earlier attached file: ").append(f.name).append(" — not resent]")
                        }
                    }
                    !recent -> text.append("\n\n[Earlier attached file: ").append(f.name).append(" — not resent]")
                    else -> {
                        val data = blobId?.let { attachments.loadBase64(it) }
                        when {
                            blobId == null || data == null -> text.append("\n\n[Attached file ").append(f.name).append(" is missing]")
                            provider == Provider.Gemini -> files += Blob(blobId, f.mime, data, f.name)
                            f.isPdf && provider == Provider.OpenAI -> files += Blob(blobId, f.mime, data, f.name)
                            f.isPdf -> {
                                val pages = runCatching { Attachments.renderPdfPages(app, data, MAX_PDF_PAGES_AS_IMAGES) }.getOrDefault(emptyList())
                                pages.forEachIndexed { page, jpeg -> images += Blob("${blobId}_p$page", "image/jpeg", jpeg) }
                                text.append("\n\n[Attached PDF: ").append(f.name).append(" — ").append(pages.size).append(" page image(s) follow]")
                            }
                            else -> text.append("\n\n[Attached ").append(f.name)
                                .append(" — this model can't listen to audio or watch video; use Gemini for that]")
                        }
                    }
                }
            }
            Turn(m.role, text.toString().ifBlank { if (images.isNotEmpty() || files.isNotEmpty()) " " else "(empty)" }, images, files)
        }
    }

    // ---------------------------------------------------------------- on-device media editing

    private data class MediaSources(val images: List<String>, val files: List<FileAttachment>)

    /**
     * Decides whether a message is an on-device edit ("resize to 1080", "convert to PDF",
     * "compress this video to 720p") of the attached files — or, with nothing attached,
     * of the files in the last few messages. Returns null for everything else.
     */
    private fun mediaPlan(
        prompt: String,
        images: List<String>,
        files: List<FileAttachment>,
        history: List<ChatMessage>
    ): Pair<MediaSources, List<MediaOp>>? {
        val p = prompt.trim().lowercase()
        if (p.isEmpty() || p.startsWith("/") ||
            Regex("^(how|what|why|when|where|which|who|explain|describe|summari[sz]e|tell me|translate)\\b").containsMatchIn(p)
        ) return null
        val sources = if (images.isNotEmpty() || files.isNotEmpty()) MediaSources(images, files)
        else history.takeLast(4).lastOrNull { m -> m.images.isNotEmpty() || m.files.isNotEmpty() }
            ?.let { MediaSources(it.images, it.files) } ?: return null
        val ops = MediaTools.parse(
            prompt,
            hasImages = sources.images.isNotEmpty(),
            hasPdf = sources.files.any { it.isPdf },
            hasVideo = sources.files.any { it.mime.startsWith("video/") },
            hasText = sources.files.any { !it.isBinary }
        ) ?: return null
        return sources to ops
    }

    private fun runMedia(threadId: String, sources: MediaSources, ops: List<MediaOp>) {
        val reply = ChatMessage(role = Role.Assistant, text = "", status = MessageStatus.Streaming, model = ON_DEVICE)
        mutateThread(threadId) { it.copy(messages = it.messages + reply) }
        _state.update { it.copy(generating = true) }
        generation = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) { processMedia(sources, ops) }
                val (imageIds, files) = withContext(Dispatchers.IO) {
                    result.images.map { b64 -> newId().also { attachments.save(it, b64) } } to
                        result.files.map { f ->
                            val id = newId()
                            attachments.save(id, Base64.encodeToString(f.bytes, Base64.NO_WRAP))
                            FileAttachment(f.name, "", f.mime, id, f.bytes.size.toLong())
                        }
                }
                updateMessage(threadId, reply.id) {
                    it.copy(text = result.summary, images = imageIds, files = files, status = MessageStatus.Done)
                }
            } catch (ex: CancellationException) {
                updateMessage(threadId, reply.id) { it.copy(status = MessageStatus.Stopped) }
            } catch (ex: Throwable) {
                updateMessage(threadId, reply.id) {
                    it.copy(
                        text = (ex.message ?: "Couldn't edit that file.") +
                            if (ex is OutOfMemoryError) " The file is too large to edit on this phone." else "",
                        status = MessageStatus.Error
                    )
                }
            } finally {
                _state.update { it.copy(generating = false) }
            }
        }
    }

    private suspend fun processMedia(src: MediaSources, ops: List<MediaOp>): MediaResult {
        val app = getApplication<Application>()
        val label = MediaTools.describe(ops)
        fun kb(n: Int) = if (n >= 1024 * 1024) String.format(Locale.US, "%.1f MB", n / (1024.0 * 1024)) else "${n / 1024} KB"

        src.files.firstOrNull { it.mime.startsWith("video/") }?.let { video ->
            val b64 = video.blobId?.let { attachments.loadBase64(it) } ?: throw IOException("${video.name} is no longer on this phone.")
            val input = File(app.cacheDir, "jarvis_in_${now()}." + video.name.substringAfterLast('.', "mp4"))
            try {
                withContext(Dispatchers.IO) { input.writeBytes(Base64.decode(b64, Base64.NO_WRAP)) }
                val out = MediaTools.editVideo(app, input, ops)
                return MediaResult(emptyList(), listOf(out),
                    "Done on your phone — $label.\n\n**${out.name}** · ${kb(out.bytes.size)} (was ${kb(video.size.toInt())}). Tap Save or Share below.")
            } finally {
                input.delete()
            }
        }

        val first = ops.first()
        if (first == MediaOp.PdfToImages) {
            val pdf = src.files.first { it.isPdf }
            val b64 = pdf.blobId?.let { attachments.loadBase64(it) } ?: throw IOException("${pdf.name} is no longer on this phone.")
            val pages = Attachments.renderPdfPages(app, b64, MAX_PDF_EXPORT_PAGES, 1600)
            if (pages.isEmpty()) throw IOException("${pdf.name} has no pages I can render.")
            return MediaResult(pages, emptyList(), "Done on your phone — ${pages.size} page image(s) from **${pdf.name}**." +
                if (pages.size == MAX_PDF_EXPORT_PAGES) " (Only the first $MAX_PDF_EXPORT_PAGES pages.)" else "")
        }
        if (first == MediaOp.ToPdf) {
            val bytes: ByteArray
            val name: String
            if (src.images.isNotEmpty()) {
                val images = src.images.mapNotNull { id -> attachments.loadBase64(originalOf(id)) ?: attachments.loadBase64(id) }
                bytes = MediaTools.imagesToPdf(images)
                name = "JARVIS_${now()}.pdf"
            } else {
                val doc = src.files.first { !it.isBinary }
                val text = doc.blobId?.let { attachments.loadBase64(it) } ?: doc.text
                bytes = MediaTools.textToPdf(doc.name, text)
                name = doc.name.substringBeforeLast('.') + ".pdf"
            }
            return MediaResult(emptyList(), listOf(OutputFile(name, "application/pdf", bytes)),
                "Done on your phone — **$name** · ${kb(bytes.size)}. Tap Save or Share below.")
        }

        if (src.images.isEmpty()) throw IOException("Attach a photo, PDF or video to edit.")
        val outputs = ArrayList<String>()
        val details = ArrayList<String>()
        for (id in src.images) {
            val source = attachments.loadBase64(originalOf(id)) ?: attachments.loadBase64(id) ?: continue
            val (b64, format) = MediaTools.editImage(source, ops)
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            outputs += b64
            details += "${bounds.outWidth}×${bounds.outHeight} · ${format.uppercase()} · ${kb(bytes.size)}"
        }
        if (outputs.isEmpty()) throw IOException("The photos are no longer on this phone.")
        return MediaResult(outputs, emptyList(),
            "Done on your phone — $label.\n\n" + details.joinToString("\n") { "- $it" } + "\n\nTap an image to save or share it.")
    }

    // ---------------------------------------------------------------- image creation

    private fun generateImage(threadId: String) {
        val config = _state.value.config ?: return
        val thread = _state.value.threads.first { it.id == threadId }
        val request = thread.messages.lastOrNull { it.role == Role.User } ?: return
        val imageConfig = config.imageConfig()
        if (imageConfig == null) {
            mutateThread(threadId) {
                it.copy(messages = it.messages + ChatMessage(
                    role = Role.Assistant,
                    status = MessageStatus.Error,
                    text = "Image creation isn't set up. Open Settings → Image creation and choose Gemini, OpenAI or a Local image server " +
                        "(your Ollama server can keep handling chat). Resizing, converting and compressing photos, PDFs and videos " +
                        "works on the phone without it."
                ))
            }
            return
        }
        val reply = ChatMessage(role = Role.Assistant, text = "", status = MessageStatus.Streaming, model = imageConfig.model, creatingImage = true)
        mutateThread(threadId) { it.copy(messages = it.messages + reply) }
        val client = AiClient(imageConfig)
        activeClient = client
        _state.update { it.copy(generating = true) }
        generation = viewModelScope.launch {
            try {
                val before = thread.messages.dropLast(1)
                    .filter { it.status == MessageStatus.Done && it.model != ON_DEVICE }
                    .takeLast(IMAGE_CONTEXT_MESSAGES)
                val userTurn = buildTurns(listOf(request), imageConfig.provider).first()
                var inputs = userTurn.images
                val history = if (imageConfig.provider == Provider.Gemini) {
                    buildTurns(before, Provider.Gemini, includeCreatedImages = true)
                } else {
                    // OpenAI has no conversation for images: "make it blue" edits the last picture.
                    if (inputs.isEmpty() && looksLikeImageEdit(request.text)) {
                        before.lastOrNull { it.role == Role.Assistant && it.images.isNotEmpty() }?.images?.lastOrNull()
                            ?.let { id -> attachments.loadBase64(id)?.let { inputs = listOf(Blob(id, Attachments.imageMime(it), it)) } }
                    }
                    emptyList()
                }
                val prompt = userTurn.text.trim()
                val result = client.generateImage(prompt, history, inputs, aspectRatioFor(request.text))
                val ids = withContext(Dispatchers.IO) {
                    result.images.map { b64 -> newId().also { attachments.save(it, b64) } }
                }
                updateMessage(threadId, reply.id) {
                    it.copy(text = result.text, images = ids, status = MessageStatus.Done, creatingImage = false)
                }
                maybeGenerateTitle(threadId, config)
            } catch (ex: CancellationException) {
                updateMessage(threadId, reply.id) { it.copy(status = MessageStatus.Stopped, creatingImage = false) }
            } catch (ex: Exception) {
                val stopped = generation?.isCancelled == true
                updateMessage(threadId, reply.id) {
                    if (stopped) it.copy(status = MessageStatus.Stopped, creatingImage = false)
                    else it.copy(text = ex.message ?: "Couldn't create the image.", status = MessageStatus.Error, creatingImage = false)
                }
            } finally {
                if (activeClient === client) activeClient = null
                _state.update { it.copy(generating = false) }
            }
        }
    }

    /** Natural requests like "draw a cat" or "create an image of…" make a picture automatically. */
    private fun looksLikeImageRequest(prompt: String): Boolean {
        val p = prompt.lowercase().trim()
        if (p.length > 600 || p.startsWith("how ") || p.startsWith("what ") || p.startsWith("why ") || p.contains("prompt for")) return false
        if (Regex("^(please\\s+)?(draw|paint|sketch|illustrate|imagine)\\b").containsMatchIn(p)) return true
        return Regex(
            "^(please\\s+|can you\\s+|could you\\s+)?(generate|create|make|design|render|produce|give me)\\b.{0,40}\\b" +
                "(image|picture|photo|pic|drawing|illustration|logo|poster|wallpaper|artwork|painting|sketch|icon|sticker|banner|thumbnail|cartoon|portrait)\\b"
        ).containsMatchIn(p)
    }

    private fun looksLikeImageEdit(prompt: String) = Regex(
        "^(now |ok |okay |please )?(make|change|add|remove|turn|put|replace|edit|recolou?r|zoom|crop|but|instead|try|more|less|same|keep|give (it|him|her|them))\\b"
    ).containsMatchIn(prompt.lowercase().trim())

    private fun aspectRatioFor(prompt: String): String? {
        val p = prompt.lowercase()
        Regex("\\b(1:1|16:9|9:16|4:3|3:4|3:2|2:3|21:9|5:4|4:5)\\b").find(p)?.let { return it.value }
        return when {
            p.contains("phone wallpaper") || p.contains("portrait") || p.contains("vertical") || p.contains("story") || p.contains("poster") -> "9:16"
            p.contains("wallpaper") || p.contains("landscape") || p.contains("widescreen") || p.contains("banner") || p.contains("thumbnail") || p.contains("cinematic") -> "16:9"
            p.contains("square") || p.contains("logo") || p.contains("icon") || p.contains("profile picture") || p.contains("sticker") -> "1:1"
            else -> null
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
                - `/image <description>` — create an image

                **Edit on your phone** (no AI or internet needed) — attach, then say:
                - "resize to 1080" · "resize to 1920x1080" · "resize to 50%"
                - "convert to png / jpg / webp" · "compress under 200 KB"
                - "rotate left" · "flip" · "black and white" · "crop square / 16:9"
                - "make a PDF" (photos or documents) · "PDF to images"
                - Video: "compress to 720p" · "under 20 MB" · "trim from 0:05 to 0:30" · "extract audio" · "mute" · "convert to mp4"

                **Tips**
                - Long-press your message to edit and resend it.
                - Tap **+** to attach photos and files — PDFs, Word, PowerPoint, Excel, text, code, audio, video. No limit on how many.
                - Tap **+** → **Create image**, or just say "draw…" / "create an image of…". Say "make it…" to edit the last picture.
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
        val ids = threads.flatMap { t -> t.messages.flatMap { m -> m.images + m.images.map(::originalOf) + m.files.mapNotNull { it.blobId } } }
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
        private const val RECENT_ATTACHMENT_MESSAGES = 6
        private const val IMAGE_CONTEXT_MESSAGES = 6
        private const val MAX_IMAGE_SIDE = 1536
        private const val MAX_PDF_PAGES_AS_IMAGES = 40
        private const val MAX_PDF_EXPORT_PAGES = 50
        private const val MAX_ORIGINAL_BYTES = 20L * 1024 * 1024

        /** Storage id of the full-quality original of an attached photo. */
        fun originalOf(id: String) = id + "_orig"
    }
}
