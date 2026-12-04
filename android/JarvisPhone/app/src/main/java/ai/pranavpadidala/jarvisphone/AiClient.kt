package ai.pranavpadidala.jarvisphone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** One message sent to the model. [images] are base64 JPEGs. */
data class Turn(val role: Role, val text: String, val images: List<String> = emptyList())

/**
 * Streams a reply straight from the configured AI provider. The phone talks to
 * the provider directly; it never contacts the laptop.
 */
class AiClient(private val config: AiConfig) {
    @Volatile
    private var active: HttpURLConnection? = null

    /** Stops an in-flight request immediately (safe to call from any thread). */
    fun abort() {
        active?.disconnect()
    }

    /** Streams the reply, calling [onDelta] with each new piece of text. Returns the full reply. */
    suspend fun stream(system: String, turns: List<Turn>, webSearch: Boolean = false, onDelta: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            sources.clear()
            val (url, body, headers) = buildRequest(system, turns, webSearch)
            val connection = URL(url).openConnection() as HttpURLConnection
            active = connection
            val reply = StringBuilder()
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 15_000
                connection.readTimeout = 180_000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }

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
        val bearer = if (config.apiKey.isNotBlank()) mapOf("Authorization" to "Bearer ${config.apiKey.trim()}") else emptyMap()
        return when (config.provider) {
            Provider.Gemini -> {
                val contents = JSONArray()
                turns.forEach { turn ->
                    val parts = JSONArray().put(JSONObject().put("text", turn.text))
                    turn.images.forEach { image ->
                        parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", image)))
                    }
                    contents.put(
                        JSONObject()
                            .put("role", if (turn.role == Role.User) "user" else "model")
                            .put("parts", parts)
                    )
                }
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    .put("contents", contents)
                if (webSearch) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                Triple(
                    "${base.ifBlank { Provider.Gemini.defaultBaseUrl }}/v1beta/models/${config.model.trim()}:streamGenerateContent?alt=sse",
                    body,
                    mapOf("x-goog-api-key" to config.apiKey.trim())
                )
            }
            Provider.OpenAI, Provider.Compatible -> {
                val url = (if (config.provider == Provider.OpenAI) base.ifBlank { Provider.OpenAI.defaultBaseUrl } else base) + "/chat/completions"
                val body = JSONObject()
                    .put("model", config.model.trim())
                    .put("stream", true)
                    .put("messages", openAiMessages(system, turns))
                Triple(url, body, bearer)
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
                            if (turn.images.isNotEmpty()) message.put("images", JSONArray(turn.images))
                            put(message)
                        }
                    })
                Triple("$base/api/chat", body, bearer)
            }
        }
    }

    private fun openAiMessages(system: String, turns: List<Turn>) = JSONArray().apply {
        put(JSONObject().put("role", "system").put("content", system))
        turns.forEach { turn ->
            val role = if (turn.role == Role.User) "user" else "assistant"
            if (turn.images.isEmpty()) {
                put(JSONObject().put("role", role).put("content", turn.text))
            } else {
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", turn.text))
                turn.images.forEach { image ->
                    content.put(
                        JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image"))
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

    private fun describeError(status: Int, body: String): String {
        val message = runCatching {
            val json = JSONObject(body)
            json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("error").takeIf { it.isNotBlank() }
        }.getOrNull()
        return when (status) {
            401, 403 -> "The API key was rejected (HTTP $status). Check it in Settings."
            404 -> "Model or address not found (HTTP 404). Check the model name and server address in Settings." +
                (message?.let { "\n$it" } ?: "")
            429 -> "Rate limit or quota reached (HTTP 429). Try again shortly." + (message?.let { "\n$it" } ?: "")
            else -> "HTTP $status" + (message?.let { ": $it" } ?: "")
        }
    }

    private companion object {
        val DONE = String(charArrayOf('\u0000'))
    }
}
