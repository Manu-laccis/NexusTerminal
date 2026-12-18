package com.nexus.terminal

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Una richiesta che la shell manda all'app (python, node, edit, ai...).
 * Sulla riga i campi sono separati dal carattere 0x1F: verbo, numero della finestra,
 * cartella corrente, file con il testo arrivato da una pipe (vuoto se non c'è), argomenti.
 */
data class BridgeRequest(
    val verb: String,
    val sid: Int,
    val cwd: String,
    val stdin: String,
    val args: List<String>
) {
    companion object {
        const val US = '\u001f'

        fun parse(line: String): BridgeRequest? {
            val f = line.trimEnd('\r', '\n').split(US)
            if (f.size < 4 || f[0].isEmpty()) return null
            val sid = f[1].toIntOrNull() ?: return null
            return BridgeRequest(f[0], sid, f[2], f[3], f.drop(4))
        }
    }
}

/** curl/wget semplificati: un indirizzo e, se serve, -o/-O con il nome del file. Le altre opzioni si ignorano. */
data class FetchPlan(val tool: String, val url: String, val saveAs: String?) {
    companion object {
        /** Null se manca l'indirizzo. */
        fun parse(tool: String, args: List<String>): FetchPlan? {
            var url: String? = null
            var out: String? = null
            var i = 0
            while (i < args.size) {
                val a = args[i]
                val next = args.getOrNull(i + 1)
                if ((a == "-o" || a == "-O") && next != null && !next.startsWith("-") && !next.startsWith("http")) {
                    out = next
                    i++
                } else if (!a.startsWith("-") && url == null) {
                    url = a
                }
                i++
            }
            var address = url ?: return null
            if (!address.startsWith("http://") && !address.startsWith("https://")) address = "https://$address"
            // wget salva sempre: se non c'è il nome, si usa l'ultima parte dell'indirizzo.
            if (tool == "wget" && out == null) {
                val path = address.substringBefore('?').substringAfter("://").substringAfter('/', "")
                val name = if (path.isEmpty() || path.endsWith("/")) "" else path.substringAfterLast('/')
                out = name.ifBlank { "index.html" }
            }
            return FetchPlan(tool, address, out)
        }
    }
}

/**
 * L'uscita di un comando verso la shell: un canale (FIFO) che la shell legge con cat.
 * Le scritture non lanciano mai errori: se la shell smette di leggere (CTRL+C) il canale si
 * segna come "rotto" e parte la funzione registrata con [onBroken], che ferma il programma.
 */
class FifoSink(private val path: String) {
    private val lock = Any()
    private var fd: FileDescriptor? = null
    private val buf = ByteArrayOutputStream()
    private val hooks = CopyOnWriteArrayList<() -> Unit>()
    private val fired = AtomicBoolean(false)

    @Volatile
    var broken = false
        private set

    @Volatile
    private var closed = false

    /** Aspetta che la shell apra il canale in lettura. Falso se non si presenta in tempo. */
    fun open(timeoutMs: Long = 3_000): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            try {
                val f = Os.open(path, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK, 0)
                val flags = Os.fcntlInt(f, OsConstants.F_GETFL, 0)
                // Da qui in poi le scritture aspettano se il canale è pieno: così la shell non viene sommersa.
                Os.fcntlInt(f, OsConstants.F_SETFL, flags and OsConstants.O_NONBLOCK.inv())
                fd = f
                startWatchdog(f)
                return true
            } catch (e: ErrnoException) {
                // ENXIO = nessuno sta ancora leggendo: si riprova.
                if (e.errno != OsConstants.ENXIO && e.errno != OsConstants.EINTR) return false
            } catch (e: Exception) {
                return false
            }
            if (System.nanoTime() > end) return false
            try {
                Thread.sleep(8)
            } catch (e: InterruptedException) {
                return false
            }
        }
    }

    /** Registra cosa fare se la shell smette di leggere (CTRL+C). */
    fun onBroken(hook: () -> Unit) {
        hooks.add(hook)
        if (broken) fire()
    }

    fun write(text: String) {
        if (text.isEmpty() || broken) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            if (closed) return
            buf.write(bytes, 0, bytes.size)
            if (buf.size() >= FLUSH_BYTES) flushLocked()
        }
    }

    fun flush() {
        synchronized(lock) { flushLocked() }
    }

    private fun flushLocked() {
        if (closed || buf.size() == 0) return
        val data = buf.toByteArray()
        buf.reset()
        val f = fd ?: return
        if (broken) return
        var off = 0
        while (off < data.size) {
            try {
                off += Os.write(f, data, off, data.size - off)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR) continue
                if (e.errno == OsConstants.EAGAIN) {
                    try {
                        Thread.sleep(5)
                    } catch (_: InterruptedException) {
                        markBroken()
                        return
                    }
                    continue
                }
                markBroken()
                return
            } catch (e: Exception) {
                markBroken()
                return
            }
        }
    }

    /** Scrive il codice di uscita, poi chiude il canale: la shell legge il codice dopo la fine dell'uscita. */
    fun finish(statusFile: File, code: Int) {
        synchronized(lock) {
            flushLocked()
            closed = true
            try {
                statusFile.writeText("$code\n")
            } catch (_: Exception) {
            }
            fd?.let {
                try {
                    Os.close(it)
                } catch (_: Exception) {
                }
            }
            fd = null
        }
    }

    private fun markBroken() {
        broken = true
        fire()
    }

    private fun fire() {
        if (!fired.compareAndSet(false, true)) return
        // Su un altro thread: chi scrive potrebbe essere proprio il programma che va fermato.
        Thread { hooks.forEach { runCatching(it) } }.apply { isDaemon = true }.start()
    }

    /**
     * Controlla ogni 50 ms se la shell ha smesso di leggere (poll segnala l'errore sul canale)
     * e manda fuori il testo rimasto in attesa.
     */
    private fun startWatchdog(f: FileDescriptor) {
        Thread {
            val p = StructPollfd()
            p.fd = f
            p.events = 0
            val arr = arrayOf(p)
            while (!closed) {
                try {
                    Os.poll(arr, 50)
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EINTR) break
                } catch (e: Exception) {
                    break
                }
                if (closed) break
                val bad = OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL
                if ((arr[0].revents.toInt() and bad) != 0) {
                    markBroken()
                    break
                }
                flush()
            }
        }.apply {
            isDaemon = true
            name = "nexus-sink"
        }.start()
    }

    private companion object {
        const val FLUSH_BYTES = 4096
    }
}

/** Il motore Python (Chaquopy) visto dal terminale. */
internal object PyBridge {
    private fun module(context: Context): PyObject {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
        if (!libReady) {
            // I pacchetti installati con pkg stanno in questa cartella: da qui in poi Python li trova.
            val lib = File(context.filesDir, "pylib").apply { mkdirs() }
            Python.getInstance().getModule("pkgmgr").callAttr("setup", lib.path)
            libReady = true
        }
        return Python.getInstance().getModule("runner")
    }

    @Volatile
    private var libReady = false

    fun pkg(context: Context, args: List<String>, sink: FifoSink): Int {
        module(context)
        val lib = File(context.filesDir, "pylib").path
        return Python.getInstance().getModule("pkgmgr")
            .callAttr("run", args.joinToString(BridgeRequest.US.toString()), lib, sink).toInt()
    }

    /** Avvia Python in anticipo, così il primo comando non aspetta. */
    fun warmUp(context: Context) {
        Thread {
            try {
                module(context)
            } catch (_: Throwable) {
            }
        }.apply { isDaemon = true }.start()
    }

    fun version(context: Context): String = module(context).callAttr("version").toString()

    fun runScript(
        context: Context, source: String, path: String, argv: List<String>,
        cwd: String, sink: FifoSink, stdin: String
    ): Int = module(context).callAttr(
        "run_script", source, path, argv.joinToString(BridgeRequest.US.toString()), cwd, sink, 120, stdin
    ).toInt()

    fun runInline(
        context: Context, source: String, argv: List<String>,
        cwd: String, sink: FifoSink, stdin: String
    ): Int = module(context).callAttr(
        "run_inline", source, argv.joinToString(BridgeRequest.US.toString()), cwd, sink, 60, stdin
    ).toInt()

    fun replLine(context: Context, line: String, cwd: String, sink: FifoSink): Int =
        module(context).callAttr("repl_line", line, cwd, sink).toInt()

    fun replReset(context: Context) {
        module(context).callAttr("repl_reset")
    }

    fun interrupt(context: Context) {
        try {
            module(context).callAttr("interrupt")
        } catch (_: Throwable) {
        }
    }
}

/** Il "server" dell'app: riceve le richieste della shell e le esegue. */
class TerminalBridge(private val context: Context) {
    private val ipc: File = TerminalEnv.ipcDir(context)
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "nexus-bridge").apply { isDaemon = true }
    }
    private val locks = java.util.concurrent.ConcurrentHashMap<Int, Any>()

    @Volatile
    private var running = false

    @Synchronized
    fun start() {
        if (running) return
        // Via i file di scambio rimasti da un avvio precedente (i canali delle finestre vengono ricreati).
        ipc.listFiles()
            ?.filter { it.name == "req" || it.name.startsWith("in.") || it.name.startsWith("c.") }
            ?.forEach { it.delete() }
        val req = File(ipc, "req")
        Os.mkfifo(req.path, 384) // 0600
        // Aperto in lettura e scrittura: così non arriva mai "fine del file" quando le shell chiudono.
        val fd = Os.open(req.path, OsConstants.O_RDWR, 0)
        running = true
        Thread({ readLoop(fd, req) }, "nexus-bridge-req").apply { isDaemon = true }.start()
    }

    /** Crea i canali di una nuova finestra del terminale. */
    fun prepareSession(sid: Int) {
        val rsp = TerminalEnv.rspFile(ipc, sid)
        rsp.delete()
        Os.mkfifo(rsp.path, 384)
        TerminalEnv.stFile(ipc, sid).delete()
    }

    fun releaseSession(sid: Int) {
        TerminalEnv.rspFile(ipc, sid).delete()
        TerminalEnv.stFile(ipc, sid).delete()
        File(ipc, "in.$sid").delete()
        File(ipc, "c.$sid").delete()
        locks.remove(sid)
    }

    private fun readLoop(fd: FileDescriptor, req: File) {
        val chunk = ByteArray(8192)
        var pending = ByteArray(0)
        try {
            while (true) {
                val n = try {
                    Os.read(fd, chunk, 0, chunk.size)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR) continue
                    break
                }
                if (n <= 0) {
                    Thread.sleep(50)
                    continue
                }
                pending += chunk.copyOf(n)
                var start = 0
                for (i in pending.indices) {
                    if (pending[i] == '\n'.code.toByte()) {
                        val line = String(pending, start, i - start, Charsets.UTF_8)
                        start = i + 1
                        dispatch(line)
                    }
                }
                pending = pending.copyOfRange(start, pending.size)
                if (pending.size > 64 * 1024) pending = ByteArray(0)
            }
        } catch (_: Exception) {
        } finally {
            // Senza il server le shell non devono restare bloccate: il file sparisce e loro lo notano.
            running = false
            req.delete()
        }
    }

    private fun dispatch(line: String) {
        val request = BridgeRequest.parse(line) ?: return
        pool.execute {
            // Una finestra alla volta: i comandi della stessa finestra vanno in fila.
            val lock = locks.getOrPut(request.sid) { Any() }
            synchronized(lock) { serve(request) }
        }
    }

    private fun serve(req: BridgeRequest) {
        val sink = FifoSink(TerminalEnv.rspFile(ipc, req.sid).path)
        val status = TerminalEnv.stFile(ipc, req.sid)
        status.delete()
        // Se la shell non apre il canale (CTRL+C prima del tempo) il comando non parte.
        if (!sink.open()) return
        var code = 1
        try {
            code = BridgeCommands(context, main).run(req, sink)
        } catch (t: Throwable) {
            sink.write("nexus: errore: ${t.message ?: t.javaClass.simpleName}\n")
        } finally {
            sink.finish(status, code)
        }
    }
}

/** I comandi che la shell può chiedere all'app. Restituiscono il codice di uscita. */
internal class BridgeCommands(private val context: Context, private val main: Handler) {

    fun run(req: BridgeRequest, sink: FifoSink): Int = when (req.verb) {
        "pyver" -> {
            sink.write(PyBridge.version(context))
            0
        }
        "pyreset" -> {
            PyBridge.replReset(context)
            0
        }
        "pyline" -> {
            sink.onBroken { PyBridge.interrupt(context) }
            PyBridge.replLine(context, req.args.firstOrNull().orEmpty(), req.cwd, sink)
        }
        "pyrun" -> pyRun(req, sink)
        "pyc" -> pyInline(req, sink)
        "node" -> nodeRun(req, sink)
        "nodec" -> nodeInline(req, sink)
        "edit" -> edit(req, sink)
        "ai" -> ai(req, sink)
        "curl", "wget" -> fetch(req, sink)
        "storage" -> storage(sink)
        "pkg" -> PyBridge.pkg(context, req.args, sink)
        else -> {
            sink.write("nexus: comando sconosciuto: ${req.verb}\n")
            127
        }
    }

    // ------------------------------------------------------------ Python

    private fun pyRun(req: BridgeRequest, sink: FifoSink): Int {
        val target = req.args.firstOrNull().orEmpty()
        val argv = req.args.drop(1)
        val source: String
        val path: String
        val stdin: String
        if (target == "-") {
            // python con il programma in arrivo da una pipe: il programma è il testo della pipe.
            source = readInput(req)
            path = "<stdin>"
            stdin = ""
        } else {
            val file = resolve(req.cwd, target)
            val problem = readProblem(file)
            if (problem != null) {
                sink.write("python: $problem: $target\n")
                return 2
            }
            source = file.readText()
            path = file.path
            stdin = readInput(req)
        }
        sink.onBroken { PyBridge.interrupt(context) }
        return PyBridge.runScript(context, source, path, argv, req.cwd, sink, stdin)
    }

    private fun pyInline(req: BridgeRequest, sink: FifoSink): Int {
        val codeFile = File(req.args.firstOrNull().orEmpty())
        val source = try {
            codeFile.readText()
        } finally {
            codeFile.delete()
        }
        sink.onBroken { PyBridge.interrupt(context) }
        return PyBridge.runInline(context, source, req.args.drop(1), req.cwd, sink, readInput(req))
    }

    // ------------------------------------------------------------ JavaScript

    private fun nodeRun(req: BridgeRequest, sink: FifoSink): Int {
        val target = req.args.firstOrNull().orEmpty()
        val file = resolve(req.cwd, target)
        val problem = readProblem(file)
        if (problem != null) {
            sink.write("node: $problem: $target\n")
            return 2
        }
        return runJs(file.readText(), sink)
    }

    private fun nodeInline(req: BridgeRequest, sink: FifoSink): Int {
        val codeFile = File(req.args.firstOrNull().orEmpty())
        val source = try {
            codeFile.readText()
        } finally {
            codeFile.delete()
        }
        return runJs(source, sink)
    }

    /** JavaScript gira in una pagina nascosta, che va avviata dal thread principale. */
    private fun runJs(source: String, sink: FifoSink): Int {
        val latch = CountDownLatch(1)
        var result: RunResult? = null
        main.post {
            try {
                JsRun(context, source) {
                    result = it
                    latch.countDown()
                }.start()
            } catch (t: Throwable) {
                result = RunResult(false, "Errore: ${t.message}", 0)
                latch.countDown()
            }
        }
        if (!latch.await(20, TimeUnit.SECONDS)) {
            sink.write("node: tempo scaduto\n")
            return 124
        }
        val r = result ?: return 1
        if (r.output.isNotEmpty()) sink.write(r.output.trimEnd() + "\n")
        return if (r.ok) 0 else 1
    }

    // ------------------------------------------------------------ editor

    private fun edit(req: BridgeRequest, sink: FifoSink): Int {
        val raw = req.args.firstOrNull().orEmpty()
        val file = resolve(req.cwd, raw)
        val codeDir = CodeStore.codeDir(context).canonicalFile
        val name = file.name
        if (file.parentFile?.canonicalFile != codeDir || CodeStore.safeName(name) == null) {
            sink.write("edit: apre solo i file della cartella del codice (cd \"\$NEXUS_CODE\"), con nomi semplici\n")
            return 1
        }
        val open = TerminalHub.editHandler
        if (open == null) {
            sink.write("edit: l'editor non è disponibile, riapri la Code Room\n")
            return 1
        }
        if (!file.exists()) CodeStore.write(context, name, "")
        main.post { open(name) }
        sink.write("Apro $name nell'editor...\n")
        return 0
    }

    // ------------------------------------------------------------ assistente

    private fun ai(req: BridgeRequest, sink: FifoSink): Int {
        val vm = TerminalHub.ai
        if (vm == null) {
            sink.write("ai: l'assistente non è disponibile, riapri la Code Room\n")
            return 1
        }
        val piped = readInput(req).take(AI_INPUT_MAX)
        var question = req.args.firstOrNull().orEmpty().trim()
        if (question.isEmpty() && piped.isBlank()) {
            sink.write("uso: ai domanda   (anche: cat file.py | ai cosa fa?)\n")
            return 2
        }
        if (question.isEmpty()) question = "Spiega questo codice."

        // 0 = partito, 1 = non pronto, 2 = occupato
        val started = onMain {
            when {
                !vm.connected.value -> 1
                vm.busy.value -> 2
                else -> {
                    vm.send(question, "stdin", piped.ifBlank { null })
                    0
                }
            }
        }
        when (started) {
            1 -> {
                sink.write("ai: l'assistente non è pronto. Nella scheda ASSISTENTE carica il modello o collega Groq/Claude.\n")
                return 1
            }
            2 -> {
                sink.write("ai: l'assistente sta ancora rispondendo, riprova tra poco\n")
                return 1
            }
        }

        sink.onBroken { main.post { vm.stop() } }
        var printed = 0
        var lastText = ""
        while (true) {
            val last = vm.messages.value.lastOrNull()
            lastText = if (last != null && !last.fromUser) last.text else ""
            if (lastText.length > printed) {
                sink.write(lastText.substring(printed))
                printed = lastText.length
            }
            if (!vm.busy.value || sink.broken) break
            Thread.sleep(80)
        }
        // Ultima lettura: il testo finale può essere arrivato un attimo dopo.
        val fin = vm.messages.value.lastOrNull()
        if (fin != null && !fin.fromUser && fin.text.length > printed) {
            sink.write(fin.text.substring(printed))
            lastText = fin.text
        }
        if (lastText.isNotEmpty() && !lastText.endsWith("\n")) sink.write("\n")
        return if (fin != null && fin.isError) 1 else 0
    }

    // ------------------------------------------------------------ rete e file del telefono

    /** curl (mostra la risposta) e wget (salva su file): solo http e https, con limiti di tempo e di dimensione. */
    private fun fetch(req: BridgeRequest, sink: FifoSink): Int {
        val plan = FetchPlan.parse(req.verb, req.args)
        if (plan == null) {
            val opt = if (req.verb == "curl") " [-o file]" else " [-O file]"
            sink.write("uso: ${req.verb} indirizzo$opt\n")
            return 2
        }
        var conn: HttpURLConnection? = null
        sink.onBroken { conn?.disconnect() }
        var target: File? = null
        try {
            val c = (URL(plan.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "NexusTerminal/1.3 (Android)")
            }
            conn = c
            val code = c.responseCode
            if (code !in 200..299) {
                sink.write("${plan.tool}: errore HTTP $code\n")
                return 1
            }
            val saveAs = plan.saveAs
            if (saveAs != null) {
                val f = resolve(req.cwd, saveAs)
                target = f
                var total = 0L
                c.inputStream.use { input ->
                    f.outputStream().use { output ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_FETCH_BYTES) throw IOException("file troppo grande (oltre 20 MB)")
                            if (sink.broken) throw IOException("interrotto")
                            output.write(buf, 0, n)
                        }
                    }
                }
                sink.write("salvato: ${f.name} ($total byte)\n")
            } else {
                val text = c.inputStream.reader().use { r ->
                    val buf = CharArray(MAX_PRINT_CHARS)
                    var n = 0
                    while (n < MAX_PRINT_CHARS) {
                        val k = r.read(buf, n, MAX_PRINT_CHARS - n)
                        if (k < 0) break
                        n += k
                    }
                    String(buf, 0, n)
                }
                sink.write(text)
                if (text.length >= MAX_PRINT_CHARS) sink.write("\n[risposta tagliata: usa -o file per salvarla intera]")
                sink.write("\n")
            }
            return 0
        } catch (e: Exception) {
            // Un file salvato a metà non serve a nessuno.
            if (plan.saveAs != null) target?.delete()
            val why = e.message ?: e.javaClass.simpleName
            val text = if (why.contains("Cleartext", true)) "http non permesso, usa https" else why
            sink.write("${plan.tool}: $text\n")
            return 1
        } finally {
            conn?.disconnect()
        }
    }

    /** Stato dell'accesso ai file del telefono (l'"OVERDRIVE" della barra in alto). */
    private fun storage(sink: FifoSink): Int {
        return if (FileAccess.isGranted(context)) {
            sink.write(
                "OVERDRIVE attivo: la shell può leggere e scrivere nei file del telefono.\n" +
                    "Prova: cd ${FileAccess.ROOT} && ls   (se vedi un errore, apri una nuova finestra con +)\n"
            )
            0
        } else {
            sink.write(
                "OVERDRIVE bloccato: i file del telefono non sono accessibili.\n" +
                    "Tocca SBLOCCA nella barra in alto per consentire l'accesso.\n"
            )
            1
        }
    }

    // ------------------------------------------------------------ utilità

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        var value: Any? = null
        var failure: Throwable? = null
        main.post {
            try {
                value = block()
            } catch (t: Throwable) {
                failure = t
            }
            latch.countDown()
        }
        latch.await()
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        val result = value as T
        return result
    }

    /** Il testo arrivato da una pipe, se c'era (il file viene cancellato dopo la lettura). */
    private fun readInput(req: BridgeRequest): String {
        if (req.stdin.isEmpty()) return ""
        val f = File(req.stdin)
        return try {
            if (f.isFile && f.length() <= MAX_FILE) f.readText() else ""
        } catch (_: Exception) {
            ""
        } finally {
            f.delete()
        }
    }

    private fun resolve(cwd: String, name: String): File {
        val f = File(name)
        return if (f.isAbsolute) f else File(cwd, name)
    }

    private fun readProblem(f: File): String? = when {
        !f.exists() -> "file non trovato"
        !f.isFile -> "non è un file"
        !f.canRead() -> "file non leggibile"
        f.length() > MAX_FILE -> "file troppo grande"
        else -> null
    }

    private companion object {
        const val MAX_FILE = 2L * 1024 * 1024
        const val MAX_FETCH_BYTES = 20L * 1024 * 1024
        const val MAX_PRINT_CHARS = 100_000
        const val AI_INPUT_MAX = 12_000
    }
}
