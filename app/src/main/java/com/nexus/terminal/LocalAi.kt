package com.nexus.terminal

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.nehuatl.llamacpp.LlamaHelper
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Modello usato dall'assistente: il più leggero con una qualità decente sul codice. */
object ModelSpec {
    const val NAME = "Qwen2.5-Coder 0.5B"
    const val FILE = "qwen2.5-coder-0.5b-instruct-q4_k_m.gguf"
    const val URL =
        "https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/resolve/main/$FILE"
    const val SIZE_LABEL = "circa 490 MB"

    /** Sotto questa soglia il file è sicuramente incompleto. */
    const val MIN_VALID_BYTES = 400_000_000L
    const val CONTEXT = 3072
}

sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val done: Long, val total: Long) : ModelState
    data object Ready : ModelState
    data object Loading : ModelState
    data object Loaded : ModelState
    data class Failed(val message: String) : ModelState
}

data class ChatMsg(
    val fromUser: Boolean,
    val text: String,
    val context: String? = null
)

class AiViewModel(app: Application) : AndroidViewModel(app) {

    private val modelDir = File(app.filesDir, "models").apply { mkdirs() }
    private val modelFile = File(modelDir, ModelSpec.FILE)
    private val partFile = File(modelDir, ModelSpec.FILE + ".part")

    private val _modelState = MutableStateFlow<ModelState>(
        if (isModelValid()) ModelState.Ready else ModelState.Missing
    )
    val modelState: StateFlow<ModelState> = _modelState.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMsg>>(emptyList())
    val messages: StateFlow<List<ChatMsg>> = _messages.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val events = MutableSharedFlow<LlamaHelper.LLMEvent>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val helperScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Il motore locale si crea solo quando serve davvero: in modalità online resta spento.
    private val helperLazy = lazy {
        LlamaHelper(
            contentResolver = app.contentResolver,
            scope = helperScope,
            sharedFlow = events
        )
    }
    private val helper: LlamaHelper get() = helperLazy.value

    private val appContext = app.applicationContext

    private val _mode = MutableStateFlow(Prefs.aiMode(app.applicationContext))
    val mode: StateFlow<AiMode> = _mode.asStateFlow()

    private val _cloudReady = MutableStateFlow(Prefs.cloudConfig(app.applicationContext) != null)
    val cloudReady: StateFlow<Boolean> = _cloudReady.asStateFlow()

    private var downloadJob: Job? = null
    private var cloudJob: Job? = null

    init {
        viewModelScope.launch {
            var previous: ModelState? = null
            _modelState.collect { state ->
                if (state == ModelState.Loaded && previous != ModelState.Loaded) {
                    NoticeCenter.post(
                        "Assistente AI attivo",
                        "${ModelSpec.NAME} è caricato e gira in locale."
                    )
                }
                if (state is ModelState.Failed) {
                    NoticeCenter.post("Errore assistente AI", state.message)
                }
                previous = state
            }
        }

        viewModelScope.launch {
            events.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Loaded -> {
                        _modelState.value = ModelState.Loaded
                        // Se nel frattempo si è passati online, il modello libera subito la memoria.
                        if (_mode.value == AiMode.ONLINE) unloadLocal()
                    }

                    is LlamaHelper.LLMEvent.Ongoing ->
                        appendToLast(event.word)

                    is LlamaHelper.LLMEvent.Done ->
                        _busy.value = false

                    is LlamaHelper.LLMEvent.Error -> {
                        _busy.value = false
                        if (_modelState.value == ModelState.Loading) {
                            _modelState.value = ModelState.Failed(
                                "Impossibile caricare il modello. Il telefono potrebbe avere poca memoria libera."
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun isModelValid(): Boolean =
        modelFile.exists() && modelFile.length() >= ModelSpec.MIN_VALID_BYTES

    fun hasModelFile(): Boolean = isModelValid()

    // ---------------------------------------------------------------- download

    fun download() {
        if (downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                downloadBlocking { isActive }
                _modelState.value = ModelState.Ready
                NoticeCenter.post("Modello scaricato", "${ModelSpec.NAME} è pronto all'uso.")
                loadModel()
            } catch (e: Exception) {
                if (isActive) {
                    _modelState.value = ModelState.Failed(
                        "Download interrotto: ${e.message ?: "errore di rete"}. Riprova, riparte da dove si era fermato."
                    )
                } else {
                    _modelState.value = ModelState.Missing
                }
            }
        }
    }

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
            setRequestProperty("User-Agent", "NexusTerminal/1.2")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }

        try {
            val code = conn.responseCode
            if (code == 416) {
                // File parziale non valido: si riparte da zero.
                partFile.delete()
                throw IllegalStateException("file parziale non valido, riprova")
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
        if (helperLazy.isInitialized()) helper.release()
        modelFile.delete()
        partFile.delete()
        _modelState.value = ModelState.Missing
    }

    // ---------------------------------------------------------------- load

    fun loadModel() {
        val state = _modelState.value
        if (state != ModelState.Ready && state !is ModelState.Failed) return
        if (!isModelValid()) {
            _modelState.value = ModelState.Missing
            return
        }
        _modelState.value = ModelState.Loading
        try {
            helper.load(
                path = Uri.fromFile(modelFile).toString(),
                contextLength = ModelSpec.CONTEXT
            ) { }
        } catch (e: Exception) {
            _modelState.value = ModelState.Failed("Errore di caricamento: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- chat

    fun send(text: String, codeContext: String?) {
        if (_busy.value) return
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (_mode.value == AiMode.ONLINE) {
            sendOnline(clean, codeContext)
            return
        }
        if (_modelState.value != ModelState.Loaded) return

        val history = _messages.value + ChatMsg(true, clean, codeContext)
        _messages.value = history + ChatMsg(false, "")
        _busy.value = true

        try {
            helper.predict(buildPrompt(history))
        } catch (e: Exception) {
            _busy.value = false
            replaceLast("Errore: ${e.message}")
        }
    }

    fun stop() {
        cloudJob?.cancel()
        cloudJob = null
        if (_busy.value) {
            if (_mode.value == AiMode.LOCAL && helperLazy.isInitialized()) {
                try {
                    helper.stopPrediction()
                } catch (_: Exception) {
                }
            }
            _busy.value = false
        }
    }

    // ---------------------------------------------------------------- modalità online

    /** Da chiamare dopo aver salvato le impostazioni del servizio online. */
    fun refreshCloud() {
        _cloudReady.value = Prefs.cloudConfig(appContext) != null
    }

    fun setMode(newMode: AiMode) {
        if (newMode == _mode.value) return
        stop()
        _mode.value = newMode
        Prefs.setAiMode(appContext, newMode)
        if (newMode == AiMode.ONLINE) unloadLocal()
    }

    /** Toglie il modello dalla memoria del telefono, senza cancellare il file. */
    private fun unloadLocal() {
        if (_modelState.value != ModelState.Loaded) return
        if (helperLazy.isInitialized()) {
            try {
                helper.release()
            } catch (_: Exception) {
            }
        }
        _modelState.value = if (isModelValid()) ModelState.Ready else ModelState.Missing
    }

    private fun sendOnline(clean: String, codeContext: String?) {
        val config = Prefs.cloudConfig(appContext)
        if (config == null) {
            NoticeCenter.post("Assistente AI", "Completa le impostazioni del servizio online.")
            return
        }

        val history = _messages.value + ChatMsg(true, clean, codeContext)
        _messages.value = history + ChatMsg(false, "")
        _busy.value = true

        cloudJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                CloudAi.stream(config, buildOnlineMessages(history), { isActive }) { piece ->
                    appendToLast(piece)
                }
            } catch (e: Exception) {
                if (isActive) {
                    val reason = when (e) {
                        is CloudException -> e.message ?: "errore del servizio"
                        is java.io.IOException ->
                            "connessione non riuscita, controlla internet (${e.message ?: "rete"})"
                        else -> e.message ?: "errore"
                    }
                    showCloudError(reason)
                }
            } finally {
                _busy.value = false
            }
        }
    }

    private fun showCloudError(reason: String) {
        val last = _messages.value.lastOrNull() ?: return
        if (last.fromUser) return
        replaceLast(
            if (last.text.isBlank()) "Errore: $reason" else last.text + "\n\n⚠ " + reason
        )
    }

    private fun buildOnlineMessages(history: List<ChatMsg>): List<Pair<String, String>> {
        val picked = ArrayDeque<Pair<String, String>>()
        var budget = ONLINE_HISTORY_CHARS

        for (index in history.indices.reversed()) {
            val msg = history[index]
            val isLast = index == history.lastIndex
            val body = if (isLast && msg.fromUser && msg.context != null) {
                msg.text + "\n\n" + msg.context
            } else {
                msg.text
            }
            if (!isLast) {
                if (body.isBlank()) continue
                if (budget - body.length < 0) break
                budget -= body.length
            }
            picked.addFirst((if (msg.fromUser) "user" else "assistant") to body)
        }

        return listOf("system" to ONLINE_PROMPT) + picked
    }

    fun clearChat() {
        stop()
        _messages.value = emptyList()
    }

    private fun appendToLast(piece: String) {
        val list = _messages.value
        val last = list.lastOrNull() ?: return
        if (last.fromUser) return
        replaceLast(sanitize(last.text + piece))
    }

    private fun replaceLast(text: String) {
        val list = _messages.value
        val last = list.lastOrNull() ?: return
        _messages.value = list.dropLast(1) + last.copy(text = text)
    }

    private fun sanitize(s: String): String =
        s.replace("<|im_end|>", "").replace("<|endoftext|>", "")

    /** Formato ChatML, quello usato da Qwen. Si tiene solo la cronologia recente. */
    private fun buildPrompt(history: List<ChatMsg>): String {
        val picked = ArrayDeque<String>()
        var budget = MAX_HISTORY_CHARS

        for (index in history.indices.reversed()) {
            val msg = history[index]
            val isLast = index == history.lastIndex
            val body = if (isLast && msg.fromUser && msg.context != null) {
                msg.text + "\n\n" + msg.context
            } else {
                msg.text
            }
            if (!isLast) {
                if (body.isBlank()) continue
                if (budget - body.length < 0) break
                budget -= body.length
            }
            val role = if (msg.fromUser) "user" else "assistant"
            picked.addFirst("<|im_start|>$role\n$body<|im_end|>\n")
        }

        return "<|im_start|>system\n$SYSTEM_PROMPT<|im_end|>\n" +
            picked.joinToString("") +
            "<|im_start|>assistant\n"
    }

    override fun onCleared() {
        super.onCleared()
        downloadJob?.cancel()
        if (helperLazy.isInitialized()) {
            try {
                helper.abort()
                helper.release()
            } catch (_: Exception) {
            }
        }
        helperScope.cancel()
    }

    private companion object {
        const val MAX_HISTORY_CHARS = 3000
        const val ONLINE_HISTORY_CHARS = 16000
        const val ONLINE_PROMPT =
            "Sei Nexus, un assistente di programmazione dentro un'app Android. " +
                "Rispondi in italiano, in modo breve e preciso. " +
                "Scrivi il codice dentro blocchi ``` con il nome del linguaggio."
        const val SYSTEM_PROMPT =
            "Sei Nexus, un assistente di programmazione che funziona offline sul telefono. " +
                "Rispondi in italiano, in modo breve e preciso. " +
                "Scrivi il codice dentro blocchi ``` con il nome del linguaggio."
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
