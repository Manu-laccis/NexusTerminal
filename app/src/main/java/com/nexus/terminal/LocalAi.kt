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

/** Impostazioni comuni a tutti i modelli locali (i modelli veri sono in ModelCatalog). */
object ModelSpec {
    // Impostazioni scelte per la velocità su telefoni vecchi.
    const val CONTEXT = 2048
    const val MAX_NEW_TOKENS = 400

    /** Domande senza codice (saluti, spiegazioni): le risposte sono brevi, quindi si taglia prima. */
    const val TEXT_NEW_TOKENS = 220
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

    private val modelDir = ModelDownloader.dir(app)

    /** Il modello locale scelto (di base quello per il codice, come prima). */
    private val _model = MutableStateFlow(ModelCatalog.byId(settings.getString("local_model", null)))
    val model: StateFlow<LocalModel> = _model.asStateFlow()

    /** Il file del modello scelto: quello nuovo, oppure quello di una versione precedente se c'è già. */
    private val modelFile: File
        get() = ModelDownloader.usableFile(ctx, _model.value) ?: File(modelDir, _model.value.file)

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

    private var genJob: Job? = null
    private var cloudCall: CloudCall? = null

    // I pezzi di testo si accumulano e si mostrano ogni 60 ms: aggiornare lo schermo
    // a ogni singolo token rallenta molto i telefoni vecchi.
    private val bufLock = Any()
    private val pending = StringBuilder()
    private var lastFlush = 0L

    init {
        // Toglie dal telefono i file dei modelli scartati (ad esempio SmolLM2).
        ioScope.launch {
            for (name in ModelCatalog.obsoleteFiles) {
                try {
                    File(modelDir, name).delete()
                } catch (_: Exception) {
                }
            }
        }
        viewModelScope.launch { ModelDownloader.status.collect { onDownloadStatus(it) } }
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

    private fun isModelValid(): Boolean = ModelDownloader.usableFile(ctx, _model.value) != null

    fun hasModelFile(): Boolean = isModelValid()

    /** Vero se il file di quel modello è già sul telefono. */
    fun isDownloaded(m: LocalModel): Boolean = ModelDownloader.usableFile(ctx, m) != null

    /**
     * Cambia il modello locale. Non si può mentre l'assistente risponde, si carica o si scarica:
     * se serve, si aspetta. Il modello precedente esce dalla memoria e quello nuovo si carica.
     */
    fun selectLocalModel(m: LocalModel) {
        if (m.id == _model.value.id) return
        if (ModelDownloader.isRunning() || _busy.value || _modelState.value == ModelState.Loading) return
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
        _model.value = m
        settings.edit().putString("local_model", m.id).apply()
        _modelState.value = if (isModelValid()) ModelState.Ready else ModelState.Missing
        if (_modelState.value == ModelState.Ready) loadModel()
    }

    fun setProvider(p: Provider) {
        if (p == _provider.value) return
        stop()
        _provider.value = p
        settings.edit().putString("provider", p.name).apply()
    }

    // ------------------------------------------------------------ download modello locale

    /**
     * Il download vive in ModelDownloader (per tutto il processo) e gira in un servizio in primo
     * piano con notifica: continua anche con l'app in background. Qui si segue solo lo stato.
     */
    fun download() {
        if (ModelDownloader.isRunning()) return
        NotificationAccess.ask()
        val m = _model.value
        _modelState.value = ModelState.Downloading(0, m.sizeBytes)
        try {
            DownloadService.start(ctx, m)
        } catch (_: Exception) {
            // Se il sistema non permette il servizio, si scarica comunque finché l'app è aperta.
            ModelDownloader.start(ctx, m)
        }
    }

    fun cancelDownload() {
        ModelDownloader.cancel()
        if (!isModelValid()) _modelState.value = ModelState.Missing
    }

    private fun onDownloadStatus(s: DownloadStatus) {
        // Lo stato del download riguarda il modello che si sta scaricando: se è un altro, si ignora.
        if (s != DownloadStatus.Idle && ModelDownloader.active?.id != _model.value.id) return
        when (s) {
            is DownloadStatus.Running -> _modelState.value = ModelState.Downloading(s.done, s.total)

            DownloadStatus.Done -> {
                val cur = _modelState.value
                val waiting = cur is ModelState.Downloading || cur == ModelState.Missing ||
                    cur is ModelState.Failed
                if (isModelValid() && waiting) {
                    _modelState.value = ModelState.Ready
                    loadModel()
                }
            }

            is DownloadStatus.Failed ->
                if (!isModelValid()) _modelState.value = ModelState.Failed(s.message)

            DownloadStatus.Cancelled ->
                if (!isModelValid()) _modelState.value = ModelState.Missing

            DownloadStatus.Idle -> Unit
        }
    }

    /** Elimina i file di un modello (di base quello scelto) e libera lo spazio. */
    fun deleteModel(m: LocalModel = _model.value) {
        val isCurrent = m.id == _model.value.id
        if (isCurrent) {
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
        }
        if (ModelDownloader.isRunning() && ModelDownloader.active?.id == m.id) ModelDownloader.cancel()
        ModelDownloader.allFiles(ctx, m).forEach { it.delete() }
        if (isCurrent) _modelState.value = ModelState.Missing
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
                    "prompt" to "<|im_start|>system\n${_model.value.system}<|im_end|>\n",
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

    /** Numero di core "veloci" (frequenza almeno al 70% del massimo), limitato tra 2 e 4. */
    private fun fastCores(): Int {
        val total = Runtime.getRuntime().availableProcessors()
        val freqs = (0 until total).mapNotNull { i ->
            try {
                java.io.File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                    .readText().trim().toLongOrNull()
            } catch (_: Throwable) {
                null
            }
        }
        val max = freqs.maxOrNull()
        val fast = if (max != null && freqs.size == total) freqs.count { it * 10 >= max * 7 } else total
        return fast.coerceIn(2, 4)
    }

    private fun startEngine(engine: LlamaAndroid, uri: Uri, mmap: Boolean): Int? {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return null
        val fd = pfd.detachFd()
        val config = mapOf<String, Any>(
            "model" to uri.toString(),
            "model_fd" to fd,
            "use_mmap" to mmap,
            "use_mlock" to false,
            "n_ctx" to ModelSpec.CONTEXT,
            "embedding" to false,
            "n_batch" to _model.value.batch,
            // Si usano i core veloci (2-4): sui telefoni con core lenti e veloci, mettere al lavoro
            // anche quelli lenti rallenta tutto, perché i thread aspettano il più lento.
            "n_threads" to fastCores(),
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
        val context = if (!code.isNullOrBlank() && !CodeStore.isSample(code)) Chat.codeBlock(fileName, code, limit) else null

        val history = _messages.value + ChatMsg(true, clean, context)
        _messages.value = history + ChatMsg(false, "")
        _busy.value = true
        synchronized(bufLock) { pending.setLength(0) }
        guardStopped = false

        if (p == Provider.LOCAL) generateLocal(history) else generateCloud(p, history)
    }

    private fun generateLocal(history: List<ChatMsg>) {
        genJob = ioScope.launch {
            try {
                val engine = llama
                val id = llamaId
                if (engine == null || id == null) throw IllegalStateException("modello non caricato")
                // Il codice resta insieme alla domanda: il modello piccolo risponde meglio così.
                val prompt = Chat.chatMl(_model.value.system, Chat.toWire(history), _model.value.historyChars)
                val withCode = history.lastOrNull()?.context != null
                val params = mapOf<String, Any>(
                    "prompt" to prompt,
                    "emit_partial_completion" to true,
                    // Risposte brevi e prevedibili: meno token da generare, quindi più veloce.
                    "n_predict" to (if (withCode) ModelSpec.MAX_NEW_TOKENS else _model.value.textTokens),
                    // Con il codice: risposte precise e poca ripetizione forzata (nel codice le ripetizioni
                    // sono normali). A parole: un po' più di varietà, secondo il modello.
                    "temperature" to (if (withCode) 0.2 else _model.value.textTemperature),
                    "top_k" to 20,
                    "top_p" to (if (withCode) 0.9 else _model.value.topP),
                    "penalty_repeat" to (if (withCode) 1.05 else _model.value.repeatPenalty),
                    "penalty_last_n" to 64,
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

    /** Vero dopo che il controllo del testo ha fermato la risposta (cinese o ripetizioni). */
    @Volatile
    private var guardStopped = false

    private fun onToken(piece: String) {
        if (warming || guardStopped) return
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
                val joined = clean(last.text + piece)
                if (_provider.value == Provider.LOCAL) {
                    val g = TextGuard.guard(joined)
                    if (g.stop) {
                        guardStopped = true
                        stopLocalGeneration()
                        list.dropLast(1) + last.copy(text = g.text)
                    } else {
                        list.dropLast(1) + last.copy(text = joined)
                    }
                } else {
                    list.dropLast(1) + last.copy(text = joined)
                }
            }
        }
    }

    private fun stopLocalGeneration() {
        val engine = llama
        val id = llamaId
        if (engine != null && id != null) {
            ioScope.launch {
                try {
                    engine.stopCompletion(id)
                } catch (_: Throwable) {
                }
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

    /** Il file di esempio creato dall'app: non è codice dell'utente, quindi non va dato all'AI. */
    fun isSample(code: String): Boolean = code.trim() == SAMPLE.trim()

    private fun dir(context: Context): File =
        File(context.filesDir, "code").apply { mkdirs() }

    /** La cartella dei codici: è anche la cartella di partenza del terminale. */
    fun codeDir(context: Context): File = dir(context)

    fun list(context: Context): List<String> {
        val d = dir(context)
        // Solo file: le cartelle (create dal terminale o dall'Esplora file) non sono file dell'editor.
        val files = d.listFiles().orEmpty().filter { it.isFile }
        if (files.isEmpty()) {
            File(d, "hello.py").writeText(SAMPLE)
            return listOf("hello.py")
        }
        return files.map { it.name }.sorted()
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
