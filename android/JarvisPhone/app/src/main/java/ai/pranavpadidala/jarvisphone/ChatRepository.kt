package ai.pranavpadidala.jarvisphone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Role { User, Assistant }

enum class MessageStatus { Done, Streaming, Error, Stopped }

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val status: MessageStatus = MessageStatus.Done,
    val model: String? = null,
    /** Ids of encrypted images attached by the user (see [AttachmentStore]). */
    val images: List<String> = emptyList(),
    /** Files attached by the user (text, documents, PDFs, audio, video). */
    val files: List<FileAttachment> = emptyList(),
    /** The user asked for an image ("Create image"); regenerate makes a new image. */
    val imageRequest: Boolean = false,
    /** Shown while an image is being created (never saved). */
    val creatingImage: Boolean = false
)

/**
 * An attached file. Short text is kept inline in [text]; long text and binary files
 * (PDF, audio, video) live in [AttachmentStore] under [blobId].
 */
data class FileAttachment(
    val name: String,
    val text: String,
    val mime: String = "text/plain",
    val blobId: String? = null,
    val size: Long = text.length.toLong()
) {
    /** True when the stored blob is base64 binary data rather than text. */
    val isBinary: Boolean get() = blobId != null && !mime.startsWith("text/")
    val isPdf: Boolean get() = mime == "application/pdf"
}

data class ChatThread(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New chat",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
    /** Temporary chats are never saved and don't appear in history. */
    val temporary: Boolean = false,
    val messages: List<ChatMessage> = emptyList()
)

/**
 * Stores chat threads in app-private storage, encrypted with an AES-256-GCM key
 * held by Android Keystore (excluded from backup).
 */
class ChatRepository(context: Context) {
    private val store = SecureStore(context, "chats")

    fun load(): List<ChatThread> = store.read()?.let { json ->
        runCatching {
            val array = JSONArray(json)
            (0 until array.length()).map { threadFromJson(array.getJSONObject(it)) }
        }.getOrNull()
    } ?: emptyList()

    fun save(threads: List<ChatThread>) {
        val array = JSONArray()
        threads.filterNot { it.temporary }.take(MAX_THREADS).forEach { array.put(threadToJson(it)) }
        store.write(array.toString())
    }

    private fun threadToJson(thread: ChatThread) = JSONObject()
        .put("id", thread.id)
        .put("title", thread.title)
        .put("createdAt", thread.createdAt)
        .put("updatedAt", thread.updatedAt)
        .put("pinned", thread.pinned)
        .put("messages", JSONArray().apply {
            thread.messages.takeLast(MAX_MESSAGES).forEach { message ->
                put(
                    JSONObject()
                        .put("id", message.id)
                        .put("role", message.role.name)
                        .put("text", message.text)
                        .put("createdAt", message.createdAt)
                        .put("status", message.status.name)
                        .put("model", message.model ?: "")
                        .put("images", JSONArray(message.images))
                        .put("imageRequest", message.imageRequest)
                        .put("files", JSONArray().apply {
                            message.files.forEach {
                                put(
                                    JSONObject().put("name", it.name).put("text", it.text).put("mime", it.mime)
                                        .put("blobId", it.blobId ?: "").put("size", it.size)
                                )
                            }
                        })
                )
            }
        })

    private fun threadFromJson(json: JSONObject): ChatThread {
        val messages = json.optJSONArray("messages") ?: JSONArray()
        return ChatThread(
            id = json.getString("id"),
            title = json.optString("title", "New chat"),
            createdAt = json.optLong("createdAt"),
            updatedAt = json.optLong("updatedAt"),
            pinned = json.optBoolean("pinned"),
            messages = (0 until messages.length()).map { index ->
                val m = messages.getJSONObject(index)
                ChatMessage(
                    id = m.getString("id"),
                    role = runCatching { Role.valueOf(m.getString("role")) }.getOrDefault(Role.Assistant),
                    text = m.optString("text"),
                    createdAt = m.optLong("createdAt"),
                    // A reply interrupted by closing the app is shown as stopped.
                    status = runCatching { MessageStatus.valueOf(m.getString("status")) }.getOrDefault(MessageStatus.Done)
                        .let { if (it == MessageStatus.Streaming) MessageStatus.Stopped else it },
                    model = m.optString("model").takeIf { it.isNotBlank() },
                    images = m.optJSONArray("images")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                    imageRequest = m.optBoolean("imageRequest"),
                    files = m.optJSONArray("files")?.let { a ->
                        (0 until a.length()).map { i ->
                            val f = a.getJSONObject(i)
                            val text = f.optString("text")
                            FileAttachment(
                                name = f.optString("name"),
                                text = text,
                                mime = f.optString("mime").ifBlank { "text/plain" },
                                blobId = f.optString("blobId").takeIf { it.isNotBlank() },
                                size = f.optLong("size", text.length.toLong())
                            )
                        }
                    } ?: emptyList()
                )
            }
        )
    }

    companion object {
        private const val MAX_THREADS = 200
        private const val MAX_MESSAGES = 400

        fun suggestTitle(prompt: String): String {
            var text = prompt.trim().split(Regex("\\s+")).joinToString(" ").trimStart('/')
            if (text.isBlank()) return "New chat"
            text = text.replaceFirstChar { it.uppercaseChar() }
            return if (text.length <= 40) text else text.take(37).trimEnd() + "…"
        }
    }
}
