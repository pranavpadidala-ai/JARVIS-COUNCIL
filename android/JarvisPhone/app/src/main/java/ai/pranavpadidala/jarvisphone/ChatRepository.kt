package ai.pranavpadidala.jarvisphone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Role { User, Assistant }

/** Delivery state of a phone request (mirrors the laptop inbox, plus local states). */
enum class DeliveryStatus { Sending, SendFailed, Queued, Processing, Completed, Failed, Cancelled }

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val requestId: String? = null,
    val commandId: String? = null,
    val status: DeliveryStatus = DeliveryStatus.Completed,
    val isError: Boolean = false
) {
    val isPending: Boolean
        get() = role == Role.User && status in setOf(DeliveryStatus.Sending, DeliveryStatus.Queued, DeliveryStatus.Processing)
}

data class ChatThread(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New chat",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
    val messages: List<ChatMessage> = emptyList()
)

/**
 * Stores chat threads in app-private storage, encrypted with an AES-256-GCM key
 * held by Android Keystore (excluded from backup).
 */
class ChatRepository(context: Context) {
    private val file = File(context.filesDir, "chats.enc")

    fun load(): List<ChatThread> {
        if (!file.exists()) return emptyList()
        return try {
            val parts = file.readText().split(':')
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            val json = String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
            val array = JSONArray(json)
            (0 until array.length()).map { threadFromJson(array.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(threads: List<ChatThread>) {
        val array = JSONArray()
        threads.take(MAX_THREADS).forEach { array.put(threadToJson(it)) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(array.toString().toByteArray(Charsets.UTF_8))
        val temp = File(file.parentFile, "chats.enc.tmp")
        temp.writeText(
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP)
        )
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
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
                        .put("requestId", message.requestId ?: JSONObject.NULL)
                        .put("commandId", message.commandId ?: JSONObject.NULL)
                        .put("status", message.status.name)
                        .put("isError", message.isError)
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
                    requestId = m.optString("requestId").takeIf { it.isNotBlank() && it != "null" },
                    commandId = m.optString("commandId").takeIf { it.isNotBlank() && it != "null" },
                    status = runCatching { DeliveryStatus.valueOf(m.getString("status")) }.getOrDefault(DeliveryStatus.Completed),
                    isError = m.optBoolean("isError")
                )
            }
        )
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val KEY_ALIAS = "jarvis_phone_chats_aes"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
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
