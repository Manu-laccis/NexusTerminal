package com.nexus.terminal

/** Una fetta del file da scaricare: gli estremi sono inclusi, come negli header HTTP Range. */
data class Segment(val index: Int, val start: Long, val end: Long) {
    val length: Long get() = end - start + 1
}

/**
 * Logica del download su più connessioni, senza dipendenze da Android
 * così si può provare con test automatici.
 */
object DownloadPlan {

    /** Divide [total] byte in al massimo [parts] fette consecutive, quasi uguali. */
    fun split(total: Long, parts: Int): List<Segment> {
        require(total > 0 && parts > 0)
        val n = minOf(parts.toLong(), total).toInt()
        val base = total / n
        val extra = total % n
        var start = 0L
        return (0 until n).map { i ->
            val length = base + if (i < extra) 1 else 0
            val segment = Segment(i, start, start + length - 1)
            start += length
            segment
        }
    }

    /**
     * Un file scaricato in sequenza (la vecchia versione dell'app) arriva fino a [prefix] byte:
     * per ogni fetta, quella parte è già pronta.
     */
    fun seedFromPrefix(segments: List<Segment>, prefix: Long): LongArray =
        LongArray(segments.size) { i ->
            (prefix - segments[i].start).coerceIn(0L, segments[i].length)
        }

    fun encode(done: LongArray): String = done.joinToString(",")

    /** Legge l'avanzamento salvato; null se è rovinato o non corrisponde alle fette. */
    fun decode(text: String, segments: List<Segment>): LongArray? {
        val parts = text.trim().split(",")
        if (parts.size != segments.size) return null
        val values = LongArray(parts.size)
        for (i in parts.indices) {
            val v = parts[i].trim().toLongOrNull() ?: return null
            if (v < 0 || v > segments[i].length) return null
            values[i] = v
        }
        return values
    }

    /** Dimensione totale da un header "Content-Range: bytes 0-0/491000000". */
    fun parseTotal(contentRange: String?): Long? {
        val tail = contentRange?.substringAfterLast('/', "") ?: return null
        return tail.trim().toLongOrNull()?.takeIf { it > 0 }
    }
}
