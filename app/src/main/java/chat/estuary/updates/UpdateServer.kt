package chat.estuary.updates

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Estuary's own server (see `server/` in the repository): update checks, and the anonymous usage
 * numbers of users who share them. Requests carry only what each function says: the user agent is
 * a plain "Estuary" (Android's default names the phone model and build).
 */
object UpdateServer {
    const val HOST = "estuary.devs.surf"
    private const val BASE_URL = "https://$HOST"
    private const val TIMEOUT_MS = 15_000

    /** Exactly what an install that shares usage numbers sends with its daily check. */
    data class Report(
        /** Random, made on the phone when the user chose to share. */
        val id: String,
        /** Android's version as people know it ("17"), and its API level. */
        val android: String,
        val sdk: Int,
        /** Estuary's version name and code. */
        val app: String,
        val code: Int,
        /** How many accounts of each network are signed in. */
        val matrix: Int,
        val whatsapp: Int,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("android", android)
            .put("sdk", sdk)
            .put("app", app)
            .put("code", code)
            .put("accounts", JSONObject().put("matrix", matrix).put("whatsapp", whatsapp))
    }

    /** Sends [report]; returns the releases newer than its version, newest first. */
    suspend fun check(report: Report): List<Release> {
        val body = request("POST", "/api/v1/check", report.toJson().toString())
        return Release.listFromJson(JSONObject(body).optJSONArray("releases"))
    }

    /** The newest releases, newest first, sending nothing about the install. */
    suspend fun latest(): List<Release> =
        Release.listFromJson(JSONObject(request("GET", "/api/v1/latest")).optJSONArray("releases"))

    /** Deletes the server's report for [id] (opting out). */
    suspend fun forget(id: String) {
        request("DELETE", "/api/v1/installs/$id")
    }

    private suspend fun request(method: String, path: String, json: String? = null): String = withContext(Dispatchers.IO) {
        val connection = URL(BASE_URL + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "Estuary")
            connection.setRequestProperty("Accept", "application/json")
            if (json != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(json.toByteArray()) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("$HOST answered $status")
            connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }
}
