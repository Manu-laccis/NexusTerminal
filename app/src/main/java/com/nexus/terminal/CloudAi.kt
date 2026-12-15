package com.nexus.terminal

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** Impostazioni del servizio online: indirizzo, chiave e modello. */
data class CloudConfig(val baseUrl: String, val apiKey: String, val model: String) {
    fun isComplete(): Boolean =
        baseUrl.startsWith("https://") && apiKey.isNotBlank() && model.isNotBlank()
}

class CloudException(message: String) : Exception(message)

/**
 * Client per i servizi con API compatibile OpenAI (`/chat/completions` e `/models`).
 * La risposta arriva a pezzi, così compare mentre viene scritta.
 */
object CloudAi {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 60_000

    private fun endpoint(baseUrl: String, path: String): URL =
        URL(baseUrl.trim().trimEnd('/') + path)

    private fun open(url: URL, key: String, post: Boolean): HttpURLConnection {
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("Authorization", "Bearer $key")
        conn.setRequestProperty("User-Agent", "NexusTerminal/1.2")
        if (post) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
        }
        return conn
    }

    private fun failure(conn: HttpURLConnection, code: Int): CloudException {
        val body = try {
            conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } catch (_: Exception) {
            ""
        }
        val parsed: String = try {
            when (val error = JSONObject(body).opt("error")) {
                is JSONObject -> error.optString("message")
                is String -> error
                else -> ""
            }
        } catch (_: Exception) {
            ""
        }
        val detail = parsed.ifBlank { body.take(160) }

        val reason = when (code) {
            401, 403 -> "chiave non valida o senza permessi"
            404 -> "indirizzo o modello non trovato"
            429 -> "limite di richieste raggiunto, riprova tra poco"
            in 500..599 -> "il servizio ha un problema, riprova"
            else -> "errore $code"
        }
        return CloudException(if (detail.isBlank()) reason else "$reason ($detail)")
    }

    /**
     * Invia la conversazione e chiama [onToken] a ogni pezzo di risposta.
     * Si ferma quando [active] diventa falso. Va chiamata fuori dal thread principale.
     */
    fun stream(
        config: CloudConfig,
        messages: List<Pair<String, String>>,
        active: () -> Boolean,
        onToken: (String) -> Unit
    ) {
        val payload = JSONObject().apply {
            put("model", config.model)
            put("stream", true)
            put(
                "messages",
                JSONArray().apply {
                    messages.forEach { (role, content) ->
                        put(JSONObject().put("role", role).put("content", content))
                    }
                }
            )
        }

        val conn = open(endpoint(config.baseUrl, "/chat/completions"), config.apiKey, true)
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code != 200) throw failure(conn, code)

            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (active()) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    if (data.isEmpty()) continue

                    val piece = try {
                        JSONObject(data)
                            .optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("delta")
                            ?.optString("content", "")
                            .orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    if (piece.isNotEmpty()) onToken(piece)
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Elenca i modelli del servizio. Serve anche a controllare che la chiave funzioni. */
    fun listModels(baseUrl: String, key: String): List<String> {
        val conn = open(endpoint(baseUrl, "/models"), key, false)
        try {
            val code = conn.responseCode
            if (code != 200) throw failure(conn, code)
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
            val ids = ArrayList<String>()
            for (i in 0 until data.length()) {
                val id = data.optJSONObject(i)?.optString("id").orEmpty()
                if (id.isNotBlank()) ids.add(id.removePrefix("models/"))
            }
            return ids.sorted()
        } finally {
            conn.disconnect()
        }
    }
}
