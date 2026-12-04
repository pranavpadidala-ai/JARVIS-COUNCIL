package ai.pranavpadidala.jarvisphone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A request as reported by the laptop's phone inbox. */
data class RemoteCommand(
    val id: String,
    val requestId: String,
    val text: String,
    val status: String,
    val result: String?
)

/**
 * Talks to the laptop's queue-only phone bridge over Tailscale.
 * The bridge never executes anything by itself: each request waits for the
 * laptop user to approve it in JARVIS.
 */
class BridgeClient(private val config: BridgeConfigStore.Config) {

    suspend fun health() {
        request("GET", "/api/health")
    }

    suspend fun enqueue(requestId: String, text: String): RemoteCommand {
        val body = JSONObject().put("requestId", requestId).put("text", text)
        return parse(JSONObject(request("POST", "/api/commands", body)))
    }

    suspend fun list(): List<RemoteCommand> {
        val array = JSONArray(request("GET", "/api/commands"))
        return (0 until array.length()).map { parse(array.getJSONObject(it)) }
    }

    suspend fun cancel(commandId: String) {
        request("POST", "/api/commands/$commandId/cancel", JSONObject())
    }

    private fun parse(json: JSONObject) = RemoteCommand(
        id = json.optString("id"),
        requestId = json.optString("requestId"),
        text = json.optString("text"),
        status = json.optString("status", "Unknown"),
        result = json.optString("result").takeIf { it.isNotBlank() && it != "null" }
    )

    private suspend fun request(method: String, path: String, body: JSONObject? = null): String =
        withContext(Dispatchers.IO) {
            val connection = URL("http://${config.host}:${config.port}$path").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 7000
                connection.readTimeout = 10000
                connection.setRequestProperty("Authorization", "Bearer ${config.token}")
                connection.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    val message = try {
                        JSONObject(response).optString("error", "HTTP $status")
                    } catch (_: Exception) {
                        "HTTP $status"
                    }
                    throw IOException(if (status == 401) "The bridge token was rejected. Pair again." else message)
                }
                response
            } finally {
                connection.disconnect()
            }
        }

    companion object {
        /** Tailscale CGNAT range 100.64.0.0/10. */
        fun isTailscaleIpv4(value: String): Boolean {
            val parts = value.split(".")
            if (parts.size != 4) return false
            val numbers = parts.map { it.toIntOrNull() ?: return false }
            if (numbers.any { it !in 0..255 }) return false
            return numbers[0] == 100 && numbers[1] in 64..127
        }
    }
}
