package com.nexus.terminal

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
                val missing = ModelSpec.SIZE_BYTES - (if (partFile.exists()) partFile.length() else 0L)
                if (modelDir.usableSpace < missing + 50_000_000L) {
                    throw IllegalStateException(
                        "spazio insufficiente: servono circa ${missing / 1_000_000 + 50} MB liberi"
                    )
                }
                downloadBlocking { isActive }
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
                    _modelState.value = ModelState.Loaded
                }
            } catch (e: Throwable) {
                _modelState.value = ModelState.Failed("Errore di caricamento: ${e.message}")
            }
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
                val prompt = Chat.chatMl(Chat.SYSTEM, Chat.toWire(history), ModelSpec.HISTORY_CHARS)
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
