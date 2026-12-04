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
enum class Provider(
    val label: String,
    val defaultModel: String,
    val defaultBaseUrl: String,
    val needsKey: Boolean,
    val needsUrl: Boolean,
    /** Default model for "Create image"; blank when the provider can't make images. */
    val defaultImageModel: String = ""
) {
    Gemini("Google Gemini", "gemini-3.6-flash", "https://generativelanguage.googleapis.com", true, false, "gemini-3.1-flash-image"),
    OpenAI("OpenAI", "gpt-5.2", "https://api.openai.com/v1", true, false, "gpt-image-2"),
    Ollama("Ollama server (e.g. Oracle Cloud)", "qwen3.5:2b-q4_K_M", "http://100.x.y.z:11434", false, true),
    Compatible("OpenAI-compatible server", "", "https://your-server.example.com/v1", false, true);

    val canCreateImages: Boolean get() = this != Ollama
}

data class AiConfig(
    val provider: Provider,
    val model: String,
    val baseUrl: String,
    val apiKey: String,
    /** Extra models offered in the top-bar model switcher. */
    val otherModels: List<String> = emptyList(),
    /** Who makes images; null = the chat provider (when it can). */
    val imageProvider: Provider? = null,
    val imageModel: String = "",
    /** Only needed when images use a different provider than chat (e.g. chat on Ollama, images on Gemini). */
    val imageApiKey: String = "",
    /** Address of a local/self-hosted image server (OpenAI-style, e.g. LocalAI), when images use one. */
    val imageBaseUrl: String = ""
) {
    val allModels: List<String> get() = (listOf(model) + otherModels).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** The configuration used for image creation, or null when it isn't set up. */
    fun imageConfig(): AiConfig? {
        val p = imageProvider ?: provider
        if (!p.canCreateImages) return null
        val sameProvider = p == provider
        val key = imageApiKey.trim().ifBlank { if (sameProvider) apiKey else "" }
        if (p.needsKey && key.isBlank()) return null
        val base = if (p.needsUrl) imageBaseUrl.trim().ifBlank { if (sameProvider) baseUrl else "" }
            else if (sameProvider) baseUrl else p.defaultBaseUrl
        if (p.needsUrl && base.isBlank()) return null
        val m = imageModel.trim().ifBlank { if (imageProvider == Provider.Compatible) LOCAL_IMAGE_MODEL else p.defaultImageModel }
        if (m.isBlank()) return null
        return AiConfig(p, m, base, key)
    }

    companion object {
        /** Default model name on LocalAI-style local image servers. */
        const val LOCAL_IMAGE_MODEL = "stablediffusion"
    }
}

class AiConfigStore(context: Context) {
    private val store = SecureStore(context, "ai_config")

    fun load(): AiConfig? = store.read()?.let { text ->
        runCatching {
            val json = JSONObject(text)
            AiConfig(
                provider = Provider.valueOf(json.getString("provider")),
                model = json.getString("model"),
                baseUrl = json.optString("baseUrl"),
                apiKey = json.optString("apiKey"),
                otherModels = json.optJSONArray("otherModels")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                imageProvider = json.optString("imageProvider").takeIf { it.isNotBlank() }
                    ?.let { name -> runCatching { Provider.valueOf(name) }.getOrNull() },
                imageModel = json.optString("imageModel"),
                imageApiKey = json.optString("imageApiKey"),
                imageBaseUrl = json.optString("imageBaseUrl")
            )
        }.getOrNull()
    }

    fun save(config: AiConfig) = store.write(
        JSONObject()
            .put("provider", config.provider.name)
            .put("model", config.model)
            .put("baseUrl", config.baseUrl)
            .put("apiKey", config.apiKey)
            .put("otherModels", JSONArray(config.otherModels))
            .put("imageProvider", config.imageProvider?.name ?: "")
            .put("imageModel", config.imageModel)
            .put("imageApiKey", config.imageApiKey)
            .put("imageBaseUrl", config.imageBaseUrl)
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

/** Custom instructions, like ChatGPT's "Customize" / Claude's profile preferences. */
data class Profile(val name: String = "", val about: String = "", val style: String = "") {
    val isEmpty: Boolean get() = name.isBlank() && about.isBlank() && style.isBlank()
}

class ProfileStore(context: Context) {
    private val store = SecureStore(context, "profile")

    fun load(): Profile = store.read()?.let { text ->
        runCatching {
            val json = JSONObject(text)
            Profile(json.optString("name"), json.optString("about"), json.optString("style"))
        }.getOrNull()
    } ?: Profile()

    fun save(profile: Profile) = store.write(
        JSONObject().put("name", profile.name).put("about", profile.about).put("style", profile.style).toString()
    )
}

/**
 * Encrypted storage for attachments and created images, one file each: images, PDFs,
 * audio and video as base64; long text files as plain text.
 */
class AttachmentStore(private val context: Context) {
    fun save(id: String, content: String) = SecureStore(context, "img_$id").write(content)
    fun loadBase64(id: String): String? = SecureStore(context, "img_$id").read()
    fun delete(id: String) = SecureStore(context, "img_$id").delete()
}
