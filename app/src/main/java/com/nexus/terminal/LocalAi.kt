package com.nexus.terminal

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.nehuatl.llamacpp.LlamaAndroid
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLongArray
import java.net.HttpURLConnection
import java.net.URL

/** Modello usato dall'assistente locale: il più leggero con una qualità decente sul codice. */
object ModelSpec {
    const val NAME = "Qwen2.5-Coder 0.5B"
    const val FILE = "qwen2.5-coder-0.5b-instruct-q4_k_m.gguf"
    const val URL =
        "https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/resolve/main/$FILE"
    const val SIZE_LABEL = "circa 490 MB"
    const val SIZE_BYTES = 491_000_000L

    /** Connessioni in parallelo per il download: un solo flusso spesso non riempie la banda. */
    const val DOWNLOAD_PARTS = 4

    /** Sotto questa soglia il file è sicuramente incompleto. */
    const val MIN_VALID_BYTES = 400_000_000L

    // Impostazioni scelte per la velocità su telefoni vecchi.
    const val CONTEXT = 2048
    const val MAX_NEW_TOKENS = 400
    const val CODE_CHARS = 1500
    const val HISTORY_CHARS = 1200
}

sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val done: Long, val total: Long) : ModelState
    data object Ready : ModelState
    data object Loading : ModelState
    data object Loaded : ModelState
    data class Failed(val message: String) : ModelState
}

sealed interface CloudState {
    data object Disconnected : CloudState
    data object Connecting : CloudState
    data class Connected(val models: List<String>, val model: String) : CloudState
    data class Failed(val message: String) : CloudState
}

class AiViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Context = app.applicationContext
    private val settings = app.getSharedPreferences("nexus_settings", Context.MODE_PRIVATE)

    private val modelDir = File(app.filesDir, "models").apply { mkdirs() }
    private val modelFile = File(modelDir, ModelSpec.FILE)
    private val partFile = File(modelDir, ModelSpec.FILE + ".part")
    private val progressFile = File(modelDir, ModelSpec.FILE + ".progress")

    private val _provider = MutableStateFlow(Provider.LOCAL)
    val provider: StateFlow<Provider> = _provider.asStateFlow()

    private val _modelState = MutableStateFlow<ModelState>(
        if (isModelValid()) ModelState.Ready else ModelState.Missing
    )
    val modelState: StateFlow<ModelState> = _modelState.asStateFlow()

    private val _cloud = MutableStateFlow<Map<Provider, CloudState>>(
        mapOf(
            Provider.GROQ to CloudState.Disconnected,
            Provider.CLAUDE to CloudState.Disconnected
        )
    )
    val cloud: StateFlow<Map<Provider, CloudState>> = _cloud.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMsg>>(emptyList())
    val messages: StateFlow<List<ChatMsg>> = _messages.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Vero quando il provider scelto è pronto a rispondere. */
    val connected: StateFlow<Boolean> =
        combine(_provider, _modelState, _cloud) { p, local, cloud ->
            when (p) {
                Provider.LOCAL -> local == ModelState.Loaded
                else -> cloud[p] is CloudState.Connected
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var llama: LlamaAndroid? = null
    private var llamaId: Int? = null

    private var downloadJob: Job? = null
    private var genJob: Job? = null
    private var cloudCall: CloudCall? = null

    // I pezzi di testo si accumulano e si mostrano ogni 60 ms: aggiornare lo schermo
    // a ogni singolo token rallenta molto i telefoni vecchi.
    private val bufLock = Any()
    private val pending = StringBuilder()
    private var lastFlush = 0L

    init {
        for (p in listOf(Provider.GROQ, Provider.CLAUDE)) {
            val model = settings.getString("model_${p.name}", null)
            if (model != null && SecureKeys.load(ctx, p) != null) {
                setCloud(p, CloudState.Connected(emptyList(), model))
            }
        }
        val saved = settings.getString("provider", null)
        val restored = Provider.entries.firstOrNull { it.name == saved } ?: Provider.LOCAL
        _provider.value =
            if (restored == Provider.LOCAL || _cloud.value[restored] is CloudState.Connected) {
                restored
            } else {
                Provider.LOCAL
            }
    }

    private fun setCloud(p: Provider, s: CloudState) {
        _cloud.update { it + (p to s) }
    }

    private fun isModelValid(): Boolean =
        modelFile.exists() && modelFile.length() >= ModelSpec.MIN_VALID_BYTES

    fun hasModelFile(): Boolean = isModelValid()

    fun setProvider(p: Provider) {
        if (p == _provider.value) return
        stop()
        _provider.value = p
        settings.edit().putString("provider", p.name).apply()
    }

    // ------------------------------------------------------------ download modello locale

    fun download() {
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val missing = ModelSpec.SIZE_BYTES - bytesAlreadyDownloaded()
                if (modelDir.usableSpace < missing + 50_000_000L) {
                    throw IllegalStateException(
                        "spazio insufficiente: servono circa ${missing / 1_000_000 + 50} MB liberi"
                    )
                }
                // Prima su più connessioni; se il server non lo permette, come prima su una sola.
                if (!downloadParallel()) downloadBlocking { isActive }
                _modelState.value = ModelState.Ready
                NoticeCenter.post("Modello scaricato", "${ModelSpec.NAME} è pronto all'uso.")
                loadModel()
            } catch (e: Exception) {
                if (isActive) {
                    _modelState.value = ModelState.Failed(
                        "Download interrotto: ${friendly(e)} Riprova, riparte da dove si era fermato."
                    )
                } else {
                    _modelState.value = ModelState.Missing
                }
            }
        }
    }

    private fun friendly(e: Exception): String =
        if (e is IllegalStateException) (e.message ?: "errore") + "." else Chat.friendlyNetworkError(e)

    fun cancelDownload() {
        downloadJob?.cancel()
        _modelState.value = ModelState.Missing
    }

    /** Byte già scaricati: dall'avanzamento salvato, oppure dal file parziale della vecchia versione. */
    private fun bytesAlreadyDownloaded(): Long {
        if (progressFile.exists()) {
            val saved = progressFile.readText().split(",").sumOf { it.trim().toLongOrNull() ?: 0L }
            if (saved > 0) return saved
        }
        return if (partFile.exists()) minOf(partFile.length(), ModelSpec.SIZE_BYTES) else 0L
    }

    private fun openDownload(rangeFrom: Long, rangeTo: Long?): HttpURLConnection =
        (URL(ModelSpec.URL).openConnection() as HttpURLConnection).apply {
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
    private suspend fun downloadParallel(): Boolean {
        val total: Long
        val probe = openDownload(0, 0)
        try {
            if (probe.responseCode != 206) return false
            total = DownloadPlan.parseTotal(probe.getHeaderField("Content-Range")) ?: return false
        } finally {
            probe.disconnect()
        }
        if (total < ModelSpec.MIN_VALID_BYTES) return false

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
        if (modelDir.usableSpace < remaining + 50_000_000L) {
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
        _modelState.value = ModelState.Downloading(sum(), total)

        coroutineScope {
            val workers = segments.map { seg ->
                async(Dispatchers.IO) { downloadSegment(seg, done, connections) }
            }
            try {
                var lastSave = 0L
                while (workers.any { it.isActive }) {
                    delay(250)
                    _modelState.value = ModelState.Downloading(sum(), total)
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
        _modelState.value = ModelState.Downloading(total, total)
        modelFile.delete()
        if (!partFile.renameTo(modelFile)) {
            throw IllegalStateException("impossibile salvare il modello")
        }
        progressFile.delete()
        return true
    }

    private suspend fun downloadSegment(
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
                val conn = openDownload(seg.start + before, seg.end)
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

    private fun downloadBlocking(active: () -> Boolean) {
        var existing = if (partFile.exists()) partFile.length() else 0L

        val conn = (URL(ModelSpec.URL).openConnection() as HttpURLConnection).apply {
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

            _modelState.value = ModelState.Downloading(existing, total)

            var done = existing
            var lastUpdate = 0L
            conn.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (!active()) throw InterruptedException("annullato")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate > 250) {
                            lastUpdate = now
                            _modelState.value = ModelState.Downloading(done, total)
                        }
                    }
                }
            }

            if (total > 0 && partFile.length() != total) {
                throw IllegalStateException("file incompleto")
            }
            if (partFile.length() < ModelSpec.MIN_VALID_BYTES) {
                partFile.delete()
                throw IllegalStateException("file scaricato non valido")
            }
            modelFile.delete()
            if (!partFile.renameTo(modelFile)) {
                throw IllegalStateException("impossibile salvare il modello")
            }
        } finally {
            conn.disconnect()
        }
    }

    fun deleteModel() {
        stop()
        val engine = llama
        val id = llamaId
        if (engine != null && id != null) {
            try {
                engine.releaseContext(id)
            } catch (_: Throwable) {
            }
        }
        llamaId = null
        modelFile.delete()
        partFile.delete()
        progressFile.delete()
        _modelState.value = ModelState.Missing
    }

    // ------------------------------------------------------------ caricamento modello locale

    /** Si può chiamare più volte di seguito: parte una sola volta. */
    fun loadModel() {
        while (true) {
            val cur = _modelState.value
            if (cur != ModelState.Ready && cur !is ModelState.Failed) return
            if (!isModelValid()) {
                _modelState.value = ModelState.Missing
                return
            }
            if (_modelState.compareAndSet(cur, ModelState.Loading)) break
        }
        ioScope.launch {
            try {
                val engine = llama ?: LlamaAndroid(ctx.contentResolver).also { llama = it }
                llamaId?.let {
                    try {
                        engine.releaseContext(it)
                    } catch (_: Throwable) {
                    }
                    llamaId = null
                }
                val uri = Uri.fromFile(modelFile)
                // Prima con mmap (caricamento rapido e meno RAM), poi senza se non va.
                val id = startEngine(engine, uri, mmap = true) ?: startEngine(engine, uri, mmap = false)
                if (id == null) {
                    _modelState.value = ModelState.Failed(
                        "Impossibile caricare il modello. Il telefono potrebbe avere poca memoria libera."
                    )
                } else {
                    llamaId = id
                    warmUp(engine, id)
                    _modelState.value = ModelState.Loaded
                }
            } catch (e: Throwable) {
                _modelState.value = ModelState.Failed("Errore di caricamento: ${e.message}")
            }
        }
    }

    @Volatile
    private var warming = false

    /**
     * Prima prova a vuoto: porta in memoria i pesi del modello (con mmap altrimenti si leggono dalla
     * memoria solo alla prima risposta) e prepara la parte fissa del prompt. Il primo messaggio
     * dell'utente parte così più in fretta.
     */
    private suspend fun warmUp(engine: LlamaAndroid, id: Int) {
        warming = true
        try {
            engine.launchCompletion(
                id,
                mapOf<String, Any>(
                    "prompt" to "<|im_start|>system\n${Chat.SYSTEM}<|im_end|>\n",
                    "emit_partial_completion" to false,
                    "n_predict" to 1,
                    "temperature" to 0.0
                )
            )
        } catch (_: Throwable) {
            // Il riscaldamento serve solo a velocizzare: se fallisce, il modello funziona lo stesso.
        } finally {
            warming = false
        }
    }

    private fun startEngine(engine: LlamaAndroid, uri: Uri, mmap: Boolean): Int? {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return null
        val fd = pfd.detachFd()
        val cores = Runtime.getRuntime().availableProcessors()
        val config = mapOf<String, Any>(
            "model" to uri.toString(),
            "model_fd" to fd,
            "use_mmap" to mmap,
            "use_mlock" to false,
            "n_ctx" to ModelSpec.CONTEXT,
            "embedding" to false,
            "n_batch" to 512,
            // La libreria di base usa solo 2 thread sui telefoni a 4 core: qui si usano tutti, fino a 4.
            "n_threads" to cores.coerceIn(2, 4),
            "n_gpu_layers" to 0,
            "vocab_only" to false,
            "lora" to "",
            "lora_scaled" to 1.0,
            "rope_freq_base" to 0.0,
            "rope_freq_scale" to 0.0
        )
        val res = engine.startEngine(config) { token -> onToken(token) }
        return (res?.get("contextId") as? Number)?.toInt()
    }

    // ------------------------------------------------------------ chat

    fun send(text: String, fileName: String, code: String?) {
        if (_busy.value || !connected.value) return
        val clean = text.trim()
        if (clean.isEmpty()) return
        val p = _provider.value

        val limit = if (p == Provider.LOCAL) ModelSpec.CODE_CHARS else CLOUD_CODE_CHARS
        val context = if (!code.isNullOrBlank()) Chat.codeBlock(fileName, code, limit) else null

        val history = _messages.value + ChatMsg(true, clean, context)
        _messages.value = history + ChatMsg(false, "")
        _busy.value = true
        synchronized(bufLock) { pending.setLength(0) }

        if (p == Provider.LOCAL) generateLocal(history) else generateCloud(p, history)
    }

    private fun generateLocal(history: List<ChatMsg>) {
        genJob = ioScope.launch {
            try {
                val engine = llama
                val id = llamaId
                if (engine == null || id == null) throw IllegalStateException("modello non caricato")
                // Il codice sta in testa al prompt, prima della conversazione: finché il file non cambia,
                // la libreria riusa quello che ha già elaborato e calcola solo la nuova domanda.
                val code = history.lastOrNull { it.fromUser }?.context
                val system = if (code != null) {
                    Chat.SYSTEM + "\n\nL'utente sta lavorando su questo file, usalo come riferimento:\n" + code
                } else {
                    Chat.SYSTEM
                }
                val prompt = Chat.chatMl(system, Chat.toWire(history, attachContext = false), ModelSpec.HISTORY_CHARS)
                val params = mapOf<String, Any>(
                    "prompt" to prompt,
                    "emit_partial_completion" to true,
                    // Risposte brevi e prevedibili: meno token da generare, quindi più veloce.
                    "n_predict" to ModelSpec.MAX_NEW_TOKENS,
                    "temperature" to 0.2,
                    "top_k" to 20,
                    "top_p" to 0.9,
                    "penalty_repeat" to 1.1,
                    "stop" to listOf("<|im_end|>", "<|im_start|>")
                )
                val result = engine.launchCompletion(id, params)
                flush()
                if (result == null && lastAssistantText().isBlank()) {
                    failAssistant("L'assistente locale non è riuscito a rispondere. Riprova.")
                }
            } catch (e: Throwable) {
                flush()
                failAssistant("Errore dell'assistente locale: ${e.message}")
            } finally {
                _busy.value = false
            }
        }
    }

    private fun generateCloud(p: Provider, history: List<ChatMsg>) {
        val key = SecureKeys.load(ctx, p)
        val state = _cloud.value[p]
        if (key == null || state !is CloudState.Connected) {
            _busy.value = false
            failAssistant("${p.title} non è collegato. Inserisci di nuovo la chiave.")
            setCloud(p, CloudState.Disconnected)
            return
        }
        val call = CloudCall()
        cloudCall = call
        genJob = ioScope.launch {
            try {
                Cloud.stream(p, key, state.model, Chat.toWire(history), call) { onToken(it) }
                flush()
                if (!call.cancelled && lastAssistantText().isBlank()) {
                    failAssistant("Il servizio non ha restituito nessuna risposta.")
                }
            } catch (e: CloudException) {
                flush()
                if (!call.cancelled) {
                    failAssistant(e.message ?: "Errore del servizio")
                    if (e.code == 401) {
                        SecureKeys.clear(ctx, p)
                        setCloud(p, CloudState.Failed(e.message ?: "Chiave non valida"))
                        if (_provider.value == p) _provider.value = Provider.LOCAL
                    }
                }
            } catch (e: Exception) {
                flush()
                if (!call.cancelled) failAssistant(Chat.friendlyNetworkError(e))
            } finally {
                _busy.value = false
            }
        }
    }

    fun stop() {
        cloudCall?.cancel()
        if (_busy.value) {
            val engine = llama
            val id = llamaId
            if (_provider.value == Provider.LOCAL && engine != null && id != null) {
                ioScope.launch {
                    try {
                        engine.stopCompletion(id)
                    } catch (_: Throwable) {
                    }
                }
            }
            _busy.value = false
        }
    }

    fun clearChat() {
        stop()
        _messages.value = emptyList()
    }

    // ------------------------------------------------------------ Groq e Claude

    fun connectCloud(p: Provider, rawKey: String) {
        if (p == Provider.LOCAL) return
        val key = Chat.sanitizeKey(rawKey)
        Chat.keyProblem(key)?.let {
            setCloud(p, CloudState.Failed(it))
            return
        }
        setCloud(p, CloudState.Connecting)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val models = Cloud.listModels(p, key)
                if (models.isEmpty()) {
                    throw CloudException("Nessun modello disponibile con questa chiave.")
                }
                val saved = settings.getString("model_${p.name}", null)
                val model = saved?.takeIf { it in models } ?: Chat.defaultModel(p, models)
                if (!SecureKeys.save(ctx, p, key)) {
                    throw CloudException("Impossibile salvare la chiave in modo sicuro su questo telefono.")
                }
                settings.edit().putString("model_${p.name}", model).apply()
                setCloud(p, CloudState.Connected(models, model))
                setProvider(p)
                NoticeCenter.post("${p.title} collegato", "Modello in uso: $model.")
            } catch (e: CloudException) {
                setCloud(p, CloudState.Failed(e.message ?: "Errore del servizio"))
            } catch (e: Exception) {
                setCloud(p, CloudState.Failed(Chat.friendlyNetworkError(e)))
            }
        }
    }

    fun refreshModels(p: Provider) {
        val state = _cloud.value[p] as? CloudState.Connected ?: return
        val key = SecureKeys.load(ctx, p) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val models = Cloud.listModels(p, key)
                if (models.isNotEmpty()) {
                    val current = _cloud.value[p] as? CloudState.Connected ?: state
                    setCloud(p, current.copy(models = models))
                }
            } catch (_: Exception) {
                // Se l'elenco non arriva, resta il modello già scelto.
            }
        }
    }

    fun selectModel(p: Provider, model: String) {
        val state = _cloud.value[p] as? CloudState.Connected ?: return
        settings.edit().putString("model_${p.name}", model).apply()
        setCloud(p, state.copy(model = model))
    }

    fun disconnectCloud(p: Provider) {
        if (_provider.value == p) setProvider(Provider.LOCAL)
        SecureKeys.clear(ctx, p)
        setCloud(p, CloudState.Disconnected)
    }

    // ------------------------------------------------------------ testo in arrivo

    private fun onToken(piece: String) {
        if (warming) return
        synchronized(bufLock) {
            pending.append(piece)
            if (SystemClock.uptimeMillis() - lastFlush >= 60) flushLocked()
        }
    }

    private fun flush() {
        synchronized(bufLock) { flushLocked() }
    }

    private fun flushLocked() {
        if (pending.isEmpty()) return
        val piece = pending.toString()
        pending.setLength(0)
        lastFlush = SystemClock.uptimeMillis()
        _messages.update { list ->
            val last = list.lastOrNull()
            if (last == null || last.fromUser) {
                list
            } else {
                list.dropLast(1) + last.copy(text = clean(last.text + piece))
            }
        }
    }

    private fun clean(s: String) = s.replace("<|im_end|>", "").replace("<|endoftext|>", "")

    private fun lastAssistantText(): String {
        val last = _messages.value.lastOrNull()
        return if (last != null && !last.fromUser) last.text else ""
    }

    private fun failAssistant(message: String) {
        _messages.update { list ->
            val last = list.lastOrNull()
            val err = ChatMsg(false, message, isError = true)
            if (last != null && !last.fromUser && last.text.isBlank()) {
                list.dropLast(1) + err
            } else {
                list + err
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        downloadJob?.cancel()
        cloudCall?.cancel()
        val engine = llama
        val id = llamaId
        if (engine != null && id != null) {
            try {
                engine.releaseContext(id)
            } catch (_: Throwable) {
            }
        }
        ioScope.cancel()
    }

    private companion object {
        const val CLOUD_CODE_CHARS = 12_000
    }
}

/** File di codice salvati nella memoria privata dell'app. */
object CodeStore {
    private const val SAMPLE = "print(\"Ciao da Nexus Terminal\")\n"

    private fun dir(context: Context): File =
        File(context.filesDir, "code").apply { mkdirs() }

    fun list(context: Context): List<String> {
        val d = dir(context)
        if (d.listFiles().isNullOrEmpty()) {
            File(d, "hello.py").writeText(SAMPLE)
        }
        return d.listFiles().orEmpty().map { it.name }.sorted()
    }

    fun read(context: Context, name: String): String {
        val f = File(dir(context), name)
        return if (f.exists()) f.readText() else ""
    }

    fun write(context: Context, name: String, text: String) {
        File(dir(context), name).writeText(text)
    }

    fun delete(context: Context, name: String) {
        File(dir(context), name).delete()
    }

    /** Accetta solo nomi semplici, senza percorsi. */
    fun safeName(raw: String): String? {
        val n = raw.trim()
        return if (n.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,39}"))) n else null
    }
}
