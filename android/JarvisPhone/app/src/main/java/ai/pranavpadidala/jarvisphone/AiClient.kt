package ai.pranavpadidala.jarvisphone

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Binary content sent to the model: an image, PDF, audio or video file, as base64. */
data class Blob(val id: String, val mime: String, val base64: String, val name: String = "") {
    /** Approximate decoded size in bytes. */
    val bytes: Long get() = base64.length.toLong() * 3 / 4
}

/** One message sent to the model. */
data class Turn(
    val role: Role,
    val text: String,
    val images: List<Blob> = emptyList(),
    val files: List<Blob> = emptyList()
)

/** What an image model returned: optional text and one or more images (base64). */
data class ImageResult(val text: String, val images: List<String>)

/**
 * Talks straight to the configured AI provider. The phone talks to the provider
 * directly; it never contacts the laptop.
 */
class AiClient(private val config: AiConfig) {
    @Volatile
    private var active: HttpURLConnection? = null

    /** Stops an in-flight request immediately (safe to call from any thread). */
    fun abort() {
        active?.disconnect()
    }

    // ------------------------------------------------------------------ chat

    /** Streams the reply, calling [onDelta] with each new piece of text. Returns the full reply. */
    suspend fun stream(system: String, turns: List<Turn>, webSearch: Boolean = false, onDelta: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            sources.clear()
            val (url, body, headers) = buildRequest(system, turns, webSearch)
            val connection = open(url, headers)
            val reply = StringBuilder()
            try {
                send(connection, body.toString().toByteArray(Charsets.UTF_8))
                val status = connection.responseCode
                if (status !in 200..299) {
                    val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IOException(describeError(status, error))
                }

                connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val line = reader.readLine() ?: break
                        val delta = parseLine(line.trim()) ?: continue
                        if (delta === DONE) break
                        if (delta.isNotEmpty()) {
                            reply.append(delta)
                            onDelta(delta)
                        }
                    }
                }
                if (sources.isNotEmpty()) {
                    val list = sources.entries.mapIndexed { i, (uri, title) -> "${i + 1}. [${title.ifBlank { uri }}]($uri)" }
                    val block = "\n\n**Sources**\n" + list.joinToString("\n")
                    reply.append(block)
                    onDelta(block)
                }
                reply.toString()
            } finally {
                active = null
                connection.disconnect()
            }
        }

    /** Web sources returned by Gemini search grounding: uri -> title. */
    private val sources = LinkedHashMap<String, String>()

    private fun buildRequest(system: String, turns: List<Turn>, webSearch: Boolean): Triple<String, JSONObject, Map<String, String>> {
        val base = config.baseUrl.trim().trimEnd('/')
        return when (config.provider) {
            Provider.Gemini -> {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    .put("contents", geminiContents(turns))
                if (webSearch) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                Triple(
                    "${geminiBase()}/v1beta/models/${config.model.trim()}:streamGenerateContent?alt=sse",
                    body,
                    geminiHeaders()
                )
            }
            Provider.OpenAI, Provider.Compatible -> {
                val body = JSONObject()
                    .put("model", config.model.trim())
                    .put("stream", true)
                    .put("messages", openAiMessages(system, turns))
                Triple(openAiBase() + "/chat/completions", body, bearer())
            }
            Provider.Ollama -> {
                val body = JSONObject()
                    .put("model", config.model.trim())
                    .put("stream", true)
                    .put("think", false)
                    .put("messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", system))
                        turns.forEach { turn ->
                            val message = JSONObject()
                                .put("role", if (turn.role == Role.User) "user" else "assistant")
                                .put("content", turn.text)
                            if (turn.images.isNotEmpty()) message.put("images", JSONArray(turn.images.map { it.base64 }))
                            put(message)
                        }
                    })
                Triple("$base/api/chat", body, bearer())
            }
        }
    }

    /**
     * Gemini contents. Small attachments are sent inline; when a request would be too
     * big for one call, the largest files are uploaded with the Gemini Files API first
     * (up to 2 GB each), so there is no practical limit on how much you attach.
     */
    private fun geminiContents(turns: List<Turn>): JSONArray {
        val all = turns.flatMap { it.images + it.files }
        var inlineBytes = all.sumOf { it.bytes }
        val uploadIds = HashSet<String>()
        for (blob in all.sortedByDescending { it.bytes }) {
            if (inlineBytes <= GEMINI_INLINE_LIMIT && blob.bytes <= GEMINI_SINGLE_INLINE_LIMIT) break
            uploadIds += blob.id
            inlineBytes -= blob.bytes
        }
        // Anything above the single-file limit must be uploaded regardless.
        all.filter { it.bytes > GEMINI_SINGLE_INLINE_LIMIT }.forEach { uploadIds += it.id }

        val contents = JSONArray()
        turns.forEach { turn ->
            val parts = JSONArray()
            if (turn.text.isNotBlank() || (turn.images.isEmpty() && turn.files.isEmpty())) {
                parts.put(JSONObject().put("text", turn.text.ifBlank { " " }))
            }
            (turn.images + turn.files).forEach { blob ->
                if (blob.id in uploadIds) {
                    val uri = uploadToGemini(blob)
                    parts.put(JSONObject().put("fileData", JSONObject().put("mimeType", blob.mime).put("fileUri", uri)))
                } else {
                    parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", blob.mime).put("data", blob.base64)))
                }
            }
            contents.put(
                JSONObject()
                    .put("role", if (turn.role == Role.User) "user" else "model")
                    .put("parts", parts)
            )
        }
        return contents
    }

    /** Resumable upload to the Gemini Files API. Uploaded files are reused for 47 hours. */
    private fun uploadToGemini(blob: Blob): String {
        uploadedFiles[blob.id]?.let { (uri, at) ->
            if (System.currentTimeMillis() - at < 47L * 3600 * 1000) return uri
        }
        val bytes = Base64.decode(blob.base64, Base64.NO_WRAP)
        val start = open(
            "${geminiBase()}/upload/v1beta/files",
            geminiHeaders() + mapOf(
                "X-Goog-Upload-Protocol" to "resumable",
                "X-Goog-Upload-Command" to "start",
                "X-Goog-Upload-Header-Content-Length" to bytes.size.toString(),
                "X-Goog-Upload-Header-Content-Type" to blob.mime
            )
        )
        val uploadUrl = try {
            send(start, JSONObject().put("file", JSONObject().put("display_name", blob.name.ifBlank { blob.id })).toString().toByteArray())
            if (start.responseCode !in 200..299) {
                throw IOException("Upload of ${blob.name.ifBlank { "attachment" }} failed: " +
                    describeError(start.responseCode, start.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()))
            }
            start.getHeaderField("x-goog-upload-url") ?: throw IOException("Gemini didn't return an upload address.")
        } finally {
            start.disconnect()
        }

        val upload = open(uploadUrl, mapOf("X-Goog-Upload-Offset" to "0", "X-Goog-Upload-Command" to "upload, finalize"), json = false)
        val file = try {
            send(upload, bytes)
            val text = readResponse(upload)
            JSONObject(text).getJSONObject("file")
        } finally {
            upload.disconnect()
        }
        val uri = file.getString("uri")
        val name = file.optString("name")
        // Video and large audio files need processing before they can be used.
        var state = file.optString("state", "ACTIVE")
        var waited = 0
        while (state == "PROCESSING" && waited < 300) {
            Thread.sleep(2000)
            waited += 2
            val poll = open("${geminiBase()}/v1beta/$name", geminiHeaders(), method = "GET")
            state = try {
                JSONObject(readResponse(poll)).optString("state", "ACTIVE")
            } finally {
                poll.disconnect()
            }
        }
        if (state == "FAILED") throw IOException("Gemini couldn't process ${blob.name.ifBlank { "the attachment" }}.")
        uploadedFiles[blob.id] = uri to System.currentTimeMillis()
        return uri
    }

    private fun openAiMessages(system: String, turns: List<Turn>) = JSONArray().apply {
        put(JSONObject().put("role", "system").put("content", system))
        turns.forEach { turn ->
            val role = if (turn.role == Role.User) "user" else "assistant"
            if (turn.role == Role.Assistant || (turn.images.isEmpty() && turn.files.isEmpty())) {
                put(JSONObject().put("role", role).put("content", turn.text))
            } else {
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", turn.text.ifBlank { " " }))
                turn.images.forEach { image ->
                    content.put(
                        JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:${image.mime};base64,${image.base64}"))
                    )
                }
                turn.files.filter { it.mime == "application/pdf" }.forEach { pdf ->
                    content.put(
                        JSONObject().put("type", "file").put(
                            "file",
                            JSONObject().put("filename", pdf.name.ifBlank { "document.pdf" })
                                .put("file_data", "data:application/pdf;base64,${pdf.base64}")
                        )
                    )
                }
                put(JSONObject().put("role", role).put("content", content))
            }
        }
    }

    /** Returns the text delta in one streamed line, [DONE] at the end, or null to skip the line. */
    private fun parseLine(line: String): String? {
        if (line.isEmpty()) return null
        return try {
            when (config.provider) {
                Provider.Ollama -> {
                    val json = JSONObject(line)
                    json.optString("error").takeIf { it.isNotBlank() }?.let { throw IOException(it) }
                    val text = json.optJSONObject("message")?.optString("content").orEmpty()
                    if (json.optBoolean("done") && text.isEmpty()) DONE else text
                }
                Provider.Gemini -> {
                    if (!line.startsWith("data:")) return null
                    val json = JSONObject(line.removePrefix("data:").trim())
                    val candidate = json.optJSONArray("candidates")?.optJSONObject(0) ?: return null
                    candidate.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")?.let { chunks ->
                        for (i in 0 until chunks.length()) {
                            val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                            val uri = web.optString("uri")
                            if (uri.isNotBlank()) sources[uri] = web.optString("title")
                        }
                    }
                    val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return ""
                    buildString {
                        for (i in 0 until parts.length()) {
                            val part = parts.getJSONObject(i)
                            if (!part.optBoolean("thought")) append(part.optString("text"))
                        }
                    }
                }
                Provider.OpenAI, Provider.Compatible -> {
                    if (!line.startsWith("data:")) return null
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") return DONE
                    val json = JSONObject(data)
                    json.optJSONObject("error")?.let { throw IOException(it.optString("message", "Provider error")) }
                    json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content").orEmpty()
                        .let { if (it == "null") "" else it }
                }
            }
        } catch (ex: org.json.JSONException) {
            null
        }
    }

    // ------------------------------------------------------------------ image creation

    /**
     * Creates (or edits) an image. [history] gives Gemini the recent conversation,
     * including earlier images, so "make it blue" edits the last picture.
     * [inputs] are images to edit or use as reference.
     */
    suspend fun generateImage(prompt: String, history: List<Turn>, inputs: List<Blob>, aspectRatio: String?): ImageResult =
        withContext(Dispatchers.IO) {
            when (config.provider) {
                Provider.Gemini -> geminiImage(prompt, history, inputs, aspectRatio)
                Provider.OpenAI, Provider.Compatible -> openAiImage(prompt, inputs, aspectRatio)
                Provider.Ollama -> throw IOException("Ollama can't create images. Choose Gemini or OpenAI under Settings → Image creation.")
            }
        }

    private fun geminiImage(prompt: String, history: List<Turn>, inputs: List<Blob>, aspectRatio: String?): ImageResult {
        val turns = history + Turn(Role.User, prompt, images = inputs)
        val generation = JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
        if (aspectRatio != null) generation.put("imageConfig", JSONObject().put("aspectRatio", aspectRatio))
        val body = JSONObject()
            .put("contents", geminiContents(turns))
            .put("generationConfig", generation)
        val json = JSONObject(postJson("${geminiBase()}/v1beta/models/${config.model.trim()}:generateContent", body, geminiHeaders()))

        val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
        val parts = candidate?.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
        val text = StringBuilder()
        val images = ArrayList<String>()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            if (part.optBoolean("thought")) continue
            val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
            if (inline != null && inline.optString("data").isNotBlank()) images += inline.getString("data")
            else part.optString("text").takeIf { it.isNotBlank() }?.let { text.append(it) }
        }
        if (images.isEmpty()) {
            val reason = json.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotBlank() }
                ?: candidate?.optString("finishReason")?.takeIf { it.isNotBlank() && it != "STOP" }
            throw IOException(
                buildString {
                    append("No image was created")
                    if (reason != null) append(" ($reason)")
                    append('.')
                    if (text.isNotBlank()) append("\n\n").append(text.trim())
                    else append(" Try describing it differently.")
                }
            )
        }
        return ImageResult(text.toString().trim(), images)
    }

    private fun openAiImage(prompt: String, inputs: List<Blob>, aspectRatio: String?): ImageResult {
        val size = when (aspectRatio) {
            "16:9", "3:2", "4:3", "21:9" -> "1536x1024"
            "9:16", "2:3", "3:4" -> "1024x1536"
            else -> "1024x1024"
        }
        val response = if (inputs.isEmpty()) {
            val body = JSONObject().put("model", config.model.trim()).put("prompt", prompt).put("n", 1).put("size", size)
            postJson(openAiBase() + "/images/generations", body, bearer())
        } else {
            multipartImageEdit(prompt, inputs, size)
        }
        val data = JSONObject(response).optJSONArray("data") ?: JSONArray()
        val images = ArrayList<String>()
        for (i in 0 until data.length()) {
            val item = data.getJSONObject(i)
            val b64 = item.optString("b64_json")
            if (b64.isNotBlank()) images += b64
            else item.optString("url").takeIf { it.startsWith("http") }?.let { images += download(it) }
        }
        if (images.isEmpty()) throw IOException("No image was created. Try describing it differently.")
        val revised = data.optJSONObject(0)?.optString("revised_prompt").orEmpty()
        return ImageResult(if (revised.isNotBlank() && revised != "null") "_${revised.trim()}_" else "", images)
    }

    private fun multipartImageEdit(prompt: String, inputs: List<Blob>, size: String): String {
        val boundary = "----jarvis" + UUID.randomUUID().toString().replace("-", "")
        val out = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("model", config.model.trim())
        field("prompt", prompt)
        field("size", size)
        inputs.forEachIndexed { index, blob ->
            val ext = if (blob.mime == "image/png") "png" else if (blob.mime == "image/webp") "webp" else "jpg"
            out.write(
                ("--$boundary\r\nContent-Disposition: form-data; name=\"image[]\"; filename=\"image$index.$ext\"\r\n" +
                    "Content-Type: ${blob.mime}\r\n\r\n").toByteArray()
            )
            out.write(Base64.decode(blob.base64, Base64.NO_WRAP))
            out.write("\r\n".toByteArray())
        }
        out.write("--$boundary--\r\n".toByteArray())
        val connection = open(openAiBase() + "/images/edits", bearer(), json = false)
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        return try {
            send(connection, out.toByteArray())
            readResponse(connection)
        } finally {
            active = null
            connection.disconnect()
        }
    }

    private fun download(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 120_000
        return try {
            Base64.encodeToString(connection.inputStream.use { it.readBytes() }, Base64.NO_WRAP)
        } finally {
            connection.disconnect()
        }
    }

    // ------------------------------------------------------------------ HTTP helpers

    private fun geminiBase() = config.baseUrl.trim().trimEnd('/').ifBlank { Provider.Gemini.defaultBaseUrl }
    private fun geminiHeaders() = mapOf("x-goog-api-key" to config.apiKey.trim())
    private fun openAiBase(): String {
        val base = config.baseUrl.trim().trimEnd('/')
        return if (config.provider == Provider.OpenAI) base.ifBlank { Provider.OpenAI.defaultBaseUrl } else base
    }
    private fun bearer() = if (config.apiKey.isNotBlank()) mapOf("Authorization" to "Bearer ${config.apiKey.trim()}") else emptyMap()

    private fun open(url: String, headers: Map<String, String>, json: Boolean = true, method: String = "POST"): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 20_000
        connection.readTimeout = 300_000
        if (method == "POST") connection.doOutput = true
        if (json) connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        active = connection
        return connection
    }

    private fun send(connection: HttpURLConnection, bytes: ByteArray) {
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
    }

    private fun readResponse(connection: HttpURLConnection): String {
        val status = connection.responseCode
        if (status !in 200..299) {
            throw IOException(describeError(status, connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()))
        }
        return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun postJson(url: String, body: JSONObject, headers: Map<String, String>): String {
        val connection = open(url, headers)
        return try {
            send(connection, body.toString().toByteArray(Charsets.UTF_8))
            readResponse(connection)
        } finally {
            active = null
            connection.disconnect()
        }
    }

    private fun describeError(status: Int, body: String): String {
        val message = runCatching {
            val json = JSONObject(body)
            json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("error").takeIf { it.isNotBlank() }
        }.getOrNull()
        return when (status) {
            401, 403 -> "The API key was rejected (HTTP $status). Check it in Settings." + (message?.let { "\n$it" } ?: "")
            404 -> "Model or address not found (HTTP 404). Check the model name and server address in Settings." +
                (message?.let { "\n$it" } ?: "")
            413 -> "The attachments are too large for this provider in one message (HTTP 413). Try Gemini, or send fewer files at once."
            429 -> "Rate limit or quota reached (HTTP 429). Try again shortly." + (message?.let { "\n$it" } ?: "")
            else -> "HTTP $status" + (message?.let { ": $it" } ?: "")
        }
    }

    private companion object {
        val DONE = String(charArrayOf('\u0000'))
        /** Keep inline request bodies comfortably under Gemini's request size limit. */
        const val GEMINI_INLINE_LIMIT = 14L * 1024 * 1024
        const val GEMINI_SINGLE_INLINE_LIMIT = 8L * 1024 * 1024
        /** Attachment id -> (Gemini file URI, upload time). Gemini keeps uploads for 48 hours. */
        val uploadedFiles = ConcurrentHashMap<String, Pair<String, Long>>()
    }
}
