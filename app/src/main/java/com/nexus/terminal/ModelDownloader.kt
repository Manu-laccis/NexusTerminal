package com.nexus.terminal

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLongArray

sealed interface DownloadStatus {
    data object Idle : DownloadStatus
    data class Running(val done: Long, val total: Long) : DownloadStatus
    data object Done : DownloadStatus
    data class Failed(val message: String) : DownloadStatus
    data object Cancelled : DownloadStatus
}

/**
 * Scarica il modello locale. Vive per tutto il processo (non è legato alla schermata), così il
 * download continua con l'app in background; il servizio in primo piano lo tiene vivo e mostra
 * l'avanzamento nella notifica.
 */
object ModelDownloader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var job: Job? = null

    private val _status = MutableStateFlow<DownloadStatus>(DownloadStatus.Idle)
    val status: StateFlow<DownloadStatus> = _status.asStateFlow()

    fun isRunning(): Boolean = job?.isActive == true

    fun dir(ctx: Context): File = File(ctx.filesDir, "models").apply { mkdirs() }

    /** Il modello in scarico in questo momento (o l'ultimo scaricato). */
    @Volatile
    var active: LocalModel? = null
        private set

    private fun target(ctx: Context, m: LocalModel) = File(dir(ctx), m.file)
    private fun part(ctx: Context, m: LocalModel) = File(dir(ctx), m.file + ".part")
    private fun progress(ctx: Context, m: LocalModel) = File(dir(ctx), m.file + ".progress")

    /** Il file del modello da usare: il nuovo, oppure quello di una versione precedente se c'è già. */
    fun usableFile(ctx: Context, m: LocalModel): File? =
        (listOf(m.file) + m.legacyFiles).map { File(dir(ctx), it) }.firstOrNull {
            it.exists() && it.length() >= m.minValidBytes
        }

    /** Tutti i file di un modello (anche parziali), per cancellarli. */
    fun allFiles(ctx: Context, m: LocalModel): List<File> =
        (listOf(m.file) + m.legacyFiles + listOf(m.file + ".part", m.file + ".progress"))
            .map { File(dir(ctx), it) }

    @Synchronized
    fun start(ctx: Context, model: LocalModel): Boolean {
        if (isRunning()) return false
        val app = ctx.applicationContext
        active = model
        _status.value = DownloadStatus.Running(bytesAlready(app, model), model.sizeBytes)
        job = scope.launch { execute(app, model) }
        return true
    }

    fun cancel() {
        job?.cancel()
        _status.value = DownloadStatus.Cancelled
    }

    private suspend fun execute(ctx: Context, model: LocalModel) {
        try {
            val missing = model.sizeBytes - bytesAlready(ctx, model)
            if (dir(ctx).usableSpace < missing + 50_000_000L) {
                throw IllegalStateException(
                    "spazio insufficiente: servono circa ${missing / 1_000_000 + 50} MB liberi"
                )
            }
            // Prima su più connessioni; se il server non lo permette, come prima su una sola.
            if (!downloadParallel(ctx, model)) downloadBlocking(ctx, model)
            // Il file di una versione precedente non serve più: libera lo spazio.
            model.legacyFiles.forEach { File(dir(ctx), it).delete() }
            NoticeCenter.post("Modello scaricato", "${model.name} è pronto all'uso.")
            _status.value = DownloadStatus.Done
        } catch (e: CancellationException) {
            _status.value = DownloadStatus.Cancelled
            throw e
        } catch (e: Exception) {
            _status.value = DownloadStatus.Failed(
                "Download interrotto: ${friendly(e)} Riprova, riparte da dove si era fermato."
            )
        }
    }

    private fun friendly(e: Exception): String =
        if (e is IllegalStateException) (e.message ?: "errore") + "." else Chat.friendlyNetworkError(e)

    /** Byte già scaricati: dall'avanzamento salvato, oppure dal file parziale della vecchia versione. */
    private fun bytesAlready(ctx: Context, model: LocalModel): Long {
        val progressFile = progress(ctx, model)
        val partFile = part(ctx, model)
        if (progressFile.exists()) {
            val saved = progressFile.readText().split(",").sumOf { it.trim().toLongOrNull() ?: 0L }
            if (saved > 0) return saved
        }
        return if (partFile.exists()) minOf(partFile.length(), model.sizeBytes) else 0L
    }

    private fun openDownload(model: LocalModel, rangeFrom: Long, rangeTo: Long?): HttpURLConnection =
        (URL(model.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "NexusTerminal/1.3 (Android)")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Range", "bytes=$rangeFrom-" + (rangeTo?.toString() ?: ""))
        }

    /**
     * Scarica il modello su più connessioni, ognuna su una fetta del file. Riprende da dove si
     * era fermato. Restituisce false se il server non supporta i download a fette.
     */
    private suspend fun downloadParallel(ctx: Context, model: LocalModel): Boolean {
        val partFile = part(ctx, model)
        val progressFile = progress(ctx, model)

        val total: Long
        val probe = openDownload(model, 0, 0)
        try {
            if (probe.responseCode != 206) return false
            total = DownloadPlan.parseTotal(probe.getHeaderField("Content-Range")) ?: return false
        } finally {
            probe.disconnect()
        }
        if (total < model.minValidBytes) return false

        val segments = DownloadPlan.split(total, ModelSpec.DOWNLOAD_PARTS)
        val saved = if (partFile.exists() && partFile.length() == total && progressFile.exists()) {
            try {
                DownloadPlan.decode(progressFile.readText(), segments)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val start = saved ?: DownloadPlan.seedFromPrefix(
            segments,
            if (partFile.exists() && !progressFile.exists()) partFile.length() else 0L
        )

        val remaining = total - start.sum()
        if (dir(ctx).usableSpace < remaining + 50_000_000L) {
            throw IllegalStateException(
                "spazio insufficiente: servono circa ${remaining / 1_000_000 + 50} MB liberi"
            )
        }
        RandomAccessFile(partFile, "rw").use { it.setLength(total) }

        val done = AtomicLongArray(start)
        fun sum(): Long = (0 until done.length()).sumOf { done.get(it) }
        fun persist() {
            try {
                progressFile.writeText(
                    DownloadPlan.encode(LongArray(done.length()) { done.get(it) })
                )
            } catch (_: Exception) {
            }
        }

        val connections = CopyOnWriteArrayList<HttpURLConnection>()
        _status.value = DownloadStatus.Running(sum(), total)

        coroutineScope {
            val workers = segments.map { seg ->
                async(Dispatchers.IO) { downloadSegment(model, partFile, seg, done, connections) }
            }
            try {
                var lastSave = 0L
                while (workers.any { it.isActive }) {
                    delay(250)
                    _status.value = DownloadStatus.Running(sum(), total)
                    val now = SystemClock.uptimeMillis()
                    if (now - lastSave > 1000) {
                        lastSave = now
                        persist()
                    }
                }
                workers.awaitAll()
            } finally {
                // Chiude le connessioni: così anche i flussi bloccati in lettura si fermano subito.
                connections.forEach {
                    try {
                        it.disconnect()
                    } catch (_: Exception) {
                    }
                }
                persist()
            }
        }

        if (sum() != total || partFile.length() != total) {
            throw IllegalStateException("file incompleto")
        }
        _status.value = DownloadStatus.Running(total, total)
        val modelFile = target(ctx, model)
        modelFile.delete()
        if (!partFile.renameTo(modelFile)) {
            throw IllegalStateException("impossibile salvare il modello")
        }
        progressFile.delete()
        return true
    }

    private suspend fun downloadSegment(
        model: LocalModel,
        partFile: File,
        seg: Segment,
        done: AtomicLongArray,
        connections: MutableList<HttpURLConnection>
    ) {
        var failures = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val before = done.get(seg.index)
            if (before >= seg.length) return
            try {
                val conn = openDownload(model, seg.start + before, seg.end)
                connections.add(conn)
                try {
                    if (conn.responseCode != 206) {
                        throw IllegalStateException("risposta del server ${conn.responseCode}")
                    }
                    RandomAccessFile(partFile, "rw").use { file ->
                        file.seek(seg.start + before)
                        conn.inputStream.use { input ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                val take = minOf(read.toLong(), seg.length - done.get(seg.index)).toInt()
                                if (take <= 0) break
                                file.write(buffer, 0, take)
                                done.addAndGet(seg.index, take.toLong())
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                    connections.remove(conn)
                }
                if (done.get(seg.index) >= seg.length) return
                throw IOException("connessione chiusa prima della fine")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) throw CancellationException("annullato")
                // Se nel frattempo ha scaricato qualcosa, il tentativo conta come riuscito.
                failures = if (done.get(seg.index) > before) 1 else failures + 1
                if (failures > 4) throw e
                delay(1000L * failures)
            }
        }
    }

    /** Download su una sola connessione, se il server non permette le fette. */
    private suspend fun downloadBlocking(ctx: Context, model: LocalModel) {
        val partFile = part(ctx, model)
        var existing = if (partFile.exists()) partFile.length() else 0L

        val conn = (URL(model.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "NexusTerminal/1.3 (Android)")
            setRequestProperty("Accept-Encoding", "identity")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }

        try {
            val code = conn.responseCode
            if (code == 416) {
                partFile.delete()
                throw IllegalStateException("il file parziale non era valido, è stato cancellato")
            }
            if (code != 200 && code != 206) {
                throw IllegalStateException("risposta del server $code")
            }
            val append = code == 206
            if (!append) existing = 0L
            val total = existing + conn.contentLengthLong.coerceAtLeast(0L)

            _status.value = DownloadStatus.Running(existing, total)

            var done = existing
            var lastUpdate = 0L
            conn.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate > 250) {
                            lastUpdate = now
                            _status.value = DownloadStatus.Running(done, total)
                        }
                    }
                }
            }

            if (total > 0 && partFile.length() != total) {
                throw IllegalStateException("file incompleto")
            }
            if (partFile.length() < model.minValidBytes) {
                partFile.delete()
                throw IllegalStateException("file scaricato non valido")
            }
            val modelFile = target(ctx, model)
            modelFile.delete()
            if (!partFile.renameTo(modelFile)) {
                throw IllegalStateException("impossibile salvare il modello")
            }
        } finally {
            conn.disconnect()
        }
    }
}
