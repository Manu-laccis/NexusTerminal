package com.nexus.terminal

import org.json.JSONArray
import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Dove gira l'assistente: sul telefono o sui server di Groq / Anthropic. */
enum class Provider(val label: String, val title: String) {
    LOCAL("LOCALE", "Locale"),
    GROQ("GROQ", "Groq"),
    CLAUDE("CLAUDE", "Claude")
}

data class ChatMsg(
    val fromUser: Boolean,
    val text: String,
    val context: String? = null,
    val isError: Boolean = false
)

data class WireMsg(val role: String, val content: String)

sealed interface SseEvent {
    data class Text(val text: String) : SseEvent
    data object Done : SseEvent
    data class Error(val message: String) : SseEvent
    data object Ignore : SseEvent
}

class CloudException(message: String, val code: Int = 0) : Exception(message)

/**
 * Logica senza dipendenze da Android, così si può provare con test automatici:
 * pulizia della chiave, messaggi, formato delle richieste, lettura delle risposte in streaming.
 */
object Chat {

    const val SYSTEM =
        "Sei Nexus, un assistente di programmazione. " +
            "Rispondi in italiano, in modo breve e preciso, con frasi normali. " +
            "Se la domanda non chiede codice (saluti, spiegazioni, domande generali), " +
            "rispondi solo con testo e non scrivere codice. " +
            "Quando serve del codice, spiega in una frase e poi scrivilo " +
            "dentro un blocco ``` con il nome del linguaggio."

    /**
     * Ripulisce una chiave incollata: spazi, a capo, virgolette, prefisso "Bearer"
     * e caratteri invisibili. Un a capo dentro l'intestazione HTTP fa andare in errore
     * la connessione, quindi va sempre tolto prima dell'invio.
     */
    fun sanitizeKey(raw: String): String {
        var k = raw.trim().trim('"', '\'', '`')
        k = k.replace(Regex("(?i)^\\s*bearer\\s+"), "")
        k = k.filter { it.code in 33..126 }
        return k.trim('"', '\'', '`')
    }

    fun keyProblem(key: String): String? = when {
        key.isEmpty() -> "Incolla prima la chiave."
        key.length < 20 -> "La chiave sembra troppo corta. Copiala per intero."
        else -> null
    }

    private fun prefixHint(p: Provider, key: String): String = when {
        p == Provider.GROQ && key.isNotEmpty() && !key.startsWith("gsk_") ->
            " Le chiavi Groq di solito iniziano con gsk_."

        p == Provider.CLAUDE && key.isNotEmpty() && !key.startsWith("sk-ant-") ->
            " Le chiavi Claude di solito iniziano con sk-ant-."

        else -> ""
    }

    /**
     * Trasforma la cronologia in messaggi per l'API: niente errori, ruoli alternati, inizia da utente.
     * Con [attachContext] falso il codice non viene aggiunto all'ultima domanda: serve all'assistente
     * locale, che lo mette in testa al prompt.
     */
    fun toWire(history: List<ChatMsg>, attachContext: Boolean = true): List<WireMsg> {
        val out = mutableListOf<WireMsg>()
        // Se l'ultima domanda è senza codice (CODICE: NO), i turni precedenti legati al codice
        // non vanno ripresi: il modello li ripeterebbe (es. rimettendo il vecchio esempio).
        val dropCodeTurns = history.lastOrNull()?.let { it.fromUser && it.context == null } == true
        var skipReply = false
        history.forEachIndexed { i, m ->
            if (m.isError) return@forEachIndexed
            if (dropCodeTurns && i != history.lastIndex) {
                if (m.fromUser) {
                    skipReply = m.context != null
                    if (skipReply) return@forEachIndexed
                } else if (skipReply) {
                    return@forEachIndexed
                }
            }
            val role = if (m.fromUser) "user" else "assistant"
            var body = m.text
            if (attachContext && i == history.lastIndex && m.fromUser && m.context != null) {
                body += "\n\n" + m.context
            }
            if (body.isBlank()) return@forEachIndexed
            val last = out.lastOrNull()
            if (last != null && last.role == role) {
                out[out.lastIndex] = WireMsg(role, last.content + "\n\n" + body)
            } else {
                out.add(WireMsg(role, body))
            }
        }
        while (out.isNotEmpty() && out.first().role != "user") out.removeAt(0)
        return out
    }

    fun codeBlock(fileName: String, code: String, limit: Int): String {
        val cut = code.length > limit
        return "File aperto nell'editor (usalo solo se la domanda lo riguarda): $fileName\n```\n${code.take(limit)}\n```" +
            if (cut) "\n(file troncato: mostrati i primi $limit caratteri)" else ""
    }

    /** Formato ChatML (Qwen). Si tiene la cronologia recente entro un budget di caratteri. */
    fun chatMl(system: String, msgs: List<WireMsg>, budgetChars: Int): String {
        val picked = ArrayDeque<String>()
        var left = budgetChars
        for (i in msgs.indices.reversed()) {
            val m = msgs[i]
            val isLast = i == msgs.lastIndex
            if (!isLast) {
                if (left - m.content.length < 0) break
                left -= m.content.length
            }
            picked.addFirst("<|im_start|>${m.role}\n${m.content}<|im_end|>\n")
        }
        return "<|im_start|>system\n$system<|im_end|>\n" +
            picked.joinToString("") +
            "<|im_start|>assistant\n"
    }

    fun groqBody(model: String, msgs: List<WireMsg>): String {
        val all = JSONArray()
        all.put(JSONObject().put("role", "system").put("content", SYSTEM))
        msgs.forEach { all.put(JSONObject().put("role", it.role).put("content", it.content)) }
        return JSONObject()
            .put("model", model)
            .put("messages", all)
            .put("stream", true)
            .put("temperature", 0.3)
            .put("max_tokens", 2048)
            .toString()
    }

    fun claudeBody(model: String, msgs: List<WireMsg>): String {
        val arr = JSONArray()
        msgs.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        return JSONObject()
            .put("model", model)
            .put("max_tokens", 4096)
            .put("stream", true)
            .put("system", SYSTEM)
            .put("messages", arr)
            .toString()
    }

    /** Legge una riga "data:" di una risposta in streaming (SSE). */
    fun parseSse(p: Provider, data: String): SseEvent {
        if (data == "[DONE]") return SseEvent.Done
        val j = try {
            JSONObject(data)
        } catch (_: Exception) {
            return SseEvent.Ignore
        }
        j.optJSONObject("error")?.let {
            return SseEvent.Error(it.optString("message", "Errore del servizio"))
        }
        if (p == Provider.CLAUDE) {
            return when (j.optString("type")) {
                "content_block_delta" -> {
                    val d = j.optJSONObject("delta")
                    if (d != null && d.optString("type") == "text_delta" && !d.isNull("text")) {
                        SseEvent.Text(d.getString("text"))
                    } else {
                        SseEvent.Ignore
                    }
                }

                "message_stop" -> SseEvent.Done
                else -> SseEvent.Ignore
            }
        }
        val delta = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
        if (delta != null && !delta.isNull("content")) {
            val t = delta.getString("content")
            if (t.isNotEmpty()) return SseEvent.Text(t)
        }
        return SseEvent.Ignore
    }

    private val NOT_CHAT = listOf("whisper", "guard", "tts", "playai", "orpheus", "embed")

    fun parseModels(p: Provider, body: String): List<String> {
        val arr = try {
            JSONObject(body).optJSONArray("data")
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val ids = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }
        }
        return if (p == Provider.GROQ) {
            ids.filter { id -> NOT_CHAT.none { id.contains(it, ignoreCase = true) } }.sorted()
        } else {
            ids
        }
    }

    fun defaultModel(p: Provider, models: List<String>): String = when (p) {
        Provider.GROQ -> models.firstOrNull { it == "llama-3.3-70b-versatile" }
            ?: models.firstOrNull { it.contains("llama", ignoreCase = true) }
            ?: models.first()

        Provider.CLAUDE -> models.firstOrNull { it.contains("sonnet", ignoreCase = true) }
            ?: models.first()

        Provider.LOCAL -> models.first()
    }

    /** Messaggio chiaro in italiano per una risposta di errore del server. */
    fun httpError(p: Provider, code: Int, body: String, key: String = ""): String {
        val detail = try {
            when (val e = JSONObject(body).opt("error")) {
                is JSONObject -> e.optString("message")
                is String -> e
                else -> ""
            }
        } catch (_: Exception) {
            ""
        }
        val extra = if (detail.isNotBlank()) " ($detail)" else ""
        return when (code) {
            401 -> "Chiave non valida o scaduta. Controlla di averla copiata per intero." +
                prefixHint(p, key)

            403 -> "Accesso negato (403). La chiave non ha i permessi, oppure il servizio " +
                "blocca questa rete o la VPN.$extra"

            404 -> "Modello non trovato. Scegline un altro dall'elenco.$extra"
            408 -> "Il server ha impiegato troppo tempo. Riprova."
            413 -> "Richiesta troppo lunga. Prova con un file più corto.$extra"
            429 -> "Troppe richieste o limite raggiunto. Aspetta un minuto e riprova.$extra"
            400 -> "Richiesta rifiutata dal servizio.$extra"
            in 500..599 -> "Il servizio è sovraccarico o non disponibile ($code). Riprova tra poco."
            else -> "Errore $code.$extra"
        }
    }

    fun friendlyNetworkError(e: Throwable): String = when (e) {
        is UnknownHostException -> "Nessuna connessione a internet (server non raggiungibile)."
        is SocketTimeoutException -> "Il server non risponde (tempo scaduto). Riprova."
        is SSLException -> "Errore di connessione sicura. Controlla data e ora del telefono, " +
            "oppure prova a disattivare la VPN."

        is ConnectException -> "Impossibile collegarsi al server. Controlla la rete."
        else -> "Errore di rete: ${e.message ?: e.javaClass.simpleName}"
    }
}


/**
 * Controlli sul testo che arriva dai modelli locali piccoli: a volte passano al cinese o si
 * incantano ripetendo la stessa frase. Qui si riconosce e si taglia.
 */
object TextGuard {
    data class Result(val text: String, val stop: Boolean)

    private fun isCjk(c: Char): Boolean {
        val code = c.code
        return code in 0x3040..0x30FF || code in 0x3400..0x4DBF ||
            code in 0x4E00..0x9FFF || code in 0xAC00..0xD7AF
    }

    /**
     * Taglia al primo carattere cinese/giapponese/coreano e alla prima ripetizione evidente.
     * Dentro un blocco di codice (```) le ripetizioni sono normali (più </div>, più print):
     * lì si interviene solo se la stessa riga si ripete molte volte di seguito.
     */
    fun guard(text: String): Result {
        val cjk = text.indexOfFirst { isCjk(it) }
        if (cjk >= 0) return Result(text.substring(0, cjk).trimEnd(), true)

        val fences = Regex("```").findAll(text).count()
        if (fences > 0) {
            // Si controlla solo se la risposta finisce dentro un blocco di codice ancora aperto.
            if (fences % 2 == 1) {
                val cut = repeatedLinesCut(text)
                if (cut != null) return Result(cut, true)
            }
            return Result(text, false)
        }

        if (text.length >= 80) {
            val tail = text.takeLast(24)
            if (tail.trim().length >= 16) {
                val first = text.indexOf(tail)
                val second = if (first >= 0) text.indexOf(tail, first + 1) else -1
                val third = if (second >= 0) text.indexOf(tail, second + 1) else -1
                if (third >= 0) return Result(text.substring(0, second).trimEnd(), true)
            }
        }
        return Result(text, false)
    }

    /** Righe uguali di seguito a cui si considera "incantato" il modello dentro il codice. */
    private const val MAX_SAME_LINES = 8

    /** Se le ultime righe sono la stessa riga ripetuta [MAX_SAME_LINES] volte, restituisce il testo prima. */
    private fun repeatedLinesCut(text: String): String? {
        val lines = text.split('\n')
        if (lines.size < MAX_SAME_LINES + 1) return null
        // L'ultima riga può essere ancora a metà: si guardano quelle già complete.
        val done = lines.dropLast(1)
        val last = done.last().trim()
        if (last.length < 3) return null
        var run = 0
        for (i in done.indices.reversed()) {
            if (done[i].trim() == last) run++ else break
        }
        if (run < MAX_SAME_LINES) return null
        val keep = done.size - run + 1
        return done.take(keep).joinToString("\n").trimEnd()
    }

    /** Toglie i segni Markdown che nelle risposte a parole si vedrebbero come simboli (**, ###, `). */
    fun plainProse(text: String): String {
        var t = text
        t = t.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        t = t.replace(Regex("__(.+?)__"), "$1")
        t = t.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
        t = t.replace(Regex("(?m)^(\\s*)[*-]\\s+"), "$1• ")
        t = t.replace(Regex("`([^`\\n]+)`"), "$1")
        return t
    }
}
