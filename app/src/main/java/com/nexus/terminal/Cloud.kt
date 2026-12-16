package com.nexus.terminal

import java.net.HttpURLConnection
import java.net.URL

/** Permette di annullare una richiesta in corso, anche mentre è bloccata in lettura. */
class CloudCall {
    @Volatile
    var conn: HttpURLConnection? = null

    @Volatile
    var cancelled = false

    fun cancel() {
        cancelled = true
        try {
            conn?.disconnect()
        } catch (_: Exception) {
        }
    }
}

/** Client HTTP per Groq e Claude. La chiave è quella dell'utente e non lascia mai il telefono, tranne verso il servizio scelto. */
object Cloud {
    @Volatile
    var groqBase = "https://api.groq.com/openai/v1"

    @Volatile
    var claudeBase = "https://api.anthropic.com/v1"

    private const val UA = "NexusTerminal/1.3 (Android)"

    private fun base(p: Provider) = if (p == Provider.GROQ) groqBase else claudeBase

    private fun open(p: Provider, path: String, key: String, post: Boolean): HttpURLConnection {
        val c = URL(base(p) + path).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        // Senza User-Agent proprio, alcuni servizi dietro Cloudflare rispondono 403.
        c.setRequestProperty("User-Agent", UA)
        // Niente compressione: altrimenti lo streaming arriva a blocchi e non parola per parola.
        c.setRequestProperty("Accept-Encoding", "identity")
        when (p) {
            Provider.GROQ -> c.setRequestProperty("Authorization", "Bearer $key")
            Provider.CLAUDE -> {
                c.setRequestProperty("x-api-key", key)
                c.setRequestProperty("anthropic-version", "2023-06-01")
            }

            Provider.LOCAL -> Unit
        }
        if (post) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "text/event-stream")
        }
        return c
    }

    private fun readBody(c: HttpURLConnection, code: Int): String {
        val s = if (code in 200..299) c.inputStream else c.errorStream
        return s?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(200_000) } ?: ""
    }

    /** Elenco dei modelli: serve anche a verificare che la chiave funzioni. */
    fun listModels(p: Provider, key: String): List<String> {
        val path = if (p == Provider.CLAUDE) "/models?limit=100" else "/models"
        val c = open(p, path, key, post = false)
        try {
            val code = c.responseCode
            val text = readBody(c, code)
            if (code !in 200..299) throw CloudException(Chat.httpError(p, code, text, key), code)
            return Chat.parseModels(p, text)
        } finally {
            c.disconnect()
        }
    }

    /** Risposta in streaming: chiama [onText] a ogni pezzo di testo ricevuto. */
    fun stream(
        p: Provider,
        key: String,
        model: String,
        msgs: List<WireMsg>,
        call: CloudCall,
        onText: (String) -> Unit
    ) {
        val body = if (p == Provider.CLAUDE) Chat.claudeBody(model, msgs) else Chat.groqBody(model, msgs)
        val path = if (p == Provider.CLAUDE) "/messages" else "/chat/completions"
        val c = open(p, path, key, post = true)
        call.conn = c
        try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code !in 200..299) {
                throw CloudException(Chat.httpError(p, code, readBody(c, code), key), code)
            }
            c.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                loop@ while (!call.cancelled) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    when (val ev = Chat.parseSse(p, line.removePrefix("data:").trim())) {
                        is SseEvent.Text -> onText(ev.text)
                        SseEvent.Done -> break@loop
                        is SseEvent.Error -> throw CloudException(ev.message)
                        SseEvent.Ignore -> Unit
                    }
                }
            }
        } finally {
            c.disconnect()
        }
    }
}
