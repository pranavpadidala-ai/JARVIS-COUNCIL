package ai.pranavpadidala.jarvisphone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small encrypted file store: AES-256-GCM with a key held in Android Keystore.
 * Files live in app-private storage, which is excluded from backup.
 */
class SecureStore(context: Context, private val name: String) {
    private val file = File(context.filesDir, "$name.enc")

    fun read(): String? {
        if (!file.exists()) return null
        return try {
            val parts = file.readText().split(':')
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun write(plain: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val temp = File(file.parentFile, "$name.enc.tmp")
        temp.writeText(Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP))
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    fun delete() {
        file.delete()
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

    private companion object {
        const val KEY_ALIAS = "jarvis_phone_local_aes"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/** Which AI the phone talks to. Everything runs from the phone; no laptop is involved. */
enum class Provider(val label: String, val defaultModel: String, val defaultBaseUrl: String, val needsKey: Boolean, val needsUrl: Boolean) {
    Gemini("Google Gemini", "gemini-3.6-flash", "https://generativelanguage.googleapis.com", true, false),
    OpenAI("OpenAI", "gpt-5.2", "https://api.openai.com/v1", true, false),
    Ollama("Ollama server (e.g. Oracle Cloud)", "qwen3.5:2b-q4_K_M", "http://100.x.y.z:11434", false, true),
    Compatible("OpenAI-compatible server", "", "https://your-server.example.com/v1", false, true)
}

data class AiConfig(
    val provider: Provider,
    val model: String,
    val baseUrl: String,
    val apiKey: String
)

class AiConfigStore(context: Context) {
    private val store = SecureStore(context, "ai_config")

    fun load(): AiConfig? = store.read()?.let { text ->
        runCatching {
            val json = JSONObject(text)
            AiConfig(
                provider = Provider.valueOf(json.getString("provider")),
                model = json.getString("model"),
                baseUrl = json.optString("baseUrl"),
                apiKey = json.optString("apiKey")
            )
        }.getOrNull()
    }

    fun save(config: AiConfig) = store.write(
        JSONObject()
            .put("provider", config.provider.name)
            .put("model", config.model)
            .put("baseUrl", config.baseUrl)
            .put("apiKey", config.apiKey)
            .toString()
    )

    fun clear() = store.delete()
}

/** Facts taught with /remember. Kept on the phone and added to every request's instructions. */
class MemoryStore(context: Context) {
    private val store = SecureStore(context, "memories")

    fun load(): List<String> = store.read()?.let { text ->
        runCatching {
            val array = JSONArray(text)
            (0 until array.length()).map { array.getString(it) }
        }.getOrNull()
    } ?: emptyList()

    fun save(facts: List<String>) = store.write(JSONArray(facts).toString())
}
