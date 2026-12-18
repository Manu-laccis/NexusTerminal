package com.nexus.terminal

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.io.Writer
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

// ------------------------------------------------------------------ comandi

/** Un comando scritto nel terminale: alcuni li gestisce l'app, gli altri vanno alla shell di Android. */
sealed interface TermCommand {
    data object Clear : TermCommand
    data object Help : TermCommand
    data class Python(val file: String) : TermCommand
    data class Node(val file: String) : TermCommand
    data class Edit(val file: String) : TermCommand
    /** curl (stampa la risposta) e wget (salva su file): solo http e https. */
    data class Fetch(val tool: String, val url: String, val saveAs: String?) : TermCommand
    /** storage / overdrive: stato dell'accesso ai file del telefono. */
    data object Storage : TermCommand
    data class Usage(val message: String) : TermCommand
    data class Shell(val line: String) : TermCommand
}

object TermParser {
    fun parse(raw: String): TermCommand {
        val line = raw.trim()
        val parts = line.split(Regex("\\s+"))
        val cmd = parts[0]
        val arg = parts.getOrNull(1)
        return when (cmd) {
            "clear", "cls" -> if (parts.size == 1) TermCommand.Clear else TermCommand.Shell(line)
            "help" -> TermCommand.Help
            "storage", "overdrive" -> if (parts.size == 1) TermCommand.Storage else TermCommand.Shell(line)
            "python", "python3", "py" ->
                if (arg == null || arg.startsWith("-")) {
                    TermCommand.Usage("uso: python file.py")
                } else {
                    TermCommand.Python(arg)
                }
            "node", "js" ->
                if (arg == null || arg.startsWith("-")) {
                    TermCommand.Usage("uso: node file.js")
                } else {
                    TermCommand.Node(arg)
                }
            "edit", "nano", "vi", "vim" ->
                if (arg == null || arg.startsWith("-")) {
                    TermCommand.Usage("uso: edit file")
                } else {
                    TermCommand.Edit(arg)
                }
            "curl", "wget" -> parseFetch(cmd, parts.drop(1))
            else -> TermCommand.Shell(line)
        }
    }

    /** curl/wget semplificati: un indirizzo e, se serve, -o/-O con il nome del file. Le altre opzioni si ignorano. */
    private fun parseFetch(tool: String, args: List<String>): TermCommand {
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
        if (url == null) return TermCommand.Usage("uso: $tool indirizzo" + if (tool == "curl") " [-o file]" else " [-O file]")
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        // wget salva sempre: se non c'è il nome, si usa l'ultima parte dell'indirizzo.
        if (tool == "wget" && out == null) {
            out = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
                .takeIf { it.isNotBlank() && !it.contains(':') } ?: "index.html"
        }
        return TermCommand.Fetch(tool, url, out)
    }
}

// ------------------------------------------------------------------ uscita della shell

/**
 * Dopo ogni comando l'app fa scrivere alla shell una riga speciale con il codice di uscita e la cartella
 * corrente. Questo filtro la toglie dal testo da mostrare e la restituisce come evento. Funziona anche
 * se la riga arriva spezzata in più pezzi.
 */
class OutputFilter {
    data class Event(val exit: Int, val cwd: String)
    data class Out(val text: String, val events: List<Event>)

    private var carry = ""
    private val marker = Regex("<<NX:(-?\\d+):([^\\n]*?)>>\\r?\\n?")

    fun feed(chunk: String): Out {
        val s = carry + chunk
        carry = ""
        val events = mutableListOf<Event>()
        val sb = StringBuilder()
        var pos = 0
        while (true) {
            val m = marker.find(s, pos) ?: break
            sb.append(s, pos, m.range.first)
            events.add(Event(m.groupValues[1].toIntOrNull() ?: 0, m.groupValues[2]))
            pos = m.range.last + 1
        }
        var rest = s.substring(pos)
        // Se in fondo c'è l'inizio di una riga speciale ancora incompleta, la si tiene da parte.
        var i = rest.indexOf('<', maxOf(0, rest.length - 300))
        while (i >= 0) {
            val tail = rest.substring(i)
            val maybeMarker = "<<NX:".startsWith(tail) || tail.startsWith("<<NX:")
            if (maybeMarker && !tail.contains(">>")) {
                carry = tail
                rest = rest.substring(0, i)
                break
            }
            i = rest.indexOf('<', i + 1)
        }
        sb.append(rest)
        return Out(sb.toString(), events)
    }
}

// ------------------------------------------------------------------ sessione

private const val MAX_CHARS = 40_000
private const val MAX_FETCH_BYTES = 20L * 1024 * 1024
private const val MAX_PRINT_CHARS = 20_000

private const val HELP_TEXT =
    "Nexus Terminal: shell di Android (sh) con gli strumenti dell'app.\n" +
        "  ls, cd, cat, cp, mv, rm, mkdir, grep, ...   comandi di sistema\n" +
        "  python file.py    esegue un file Python\n" +
        "  node file.js      esegue un file JavaScript (senza rete)\n" +
        "  edit file         apre il file nell'editor\n" +
        "  storage           stato dell'accesso ai file del telefono (OVERDRIVE)\n" +
        "  cd /sdcard        i file del telefono: Download, DCIM, Documents (dopo lo sblocco)\n" +
        "  sh script.sh      esegue uno script (./script non funziona su Android)\n" +
        "  curl URL [-o f]   scarica e mostra una pagina (o la salva con -o)\n" +
        "  wget URL [-O f]   scarica un file nella cartella corrente\n" +
        "  clear             pulisce lo schermo\n" +
        "  CTRL+C            interrompe e riavvia la shell\n" +
        "I file sono nella cartella dei tuoi codici. Non ci sono pacchetti come in Termux.\n"

/** Un terminale per tutta la vita dell'app: cambiando scheda il testo e la cartella restano. */
class TerminalSession(private val app: Context) {
    private val _text = MutableStateFlow("Nexus Terminal. Scrivi help per l'elenco dei comandi.\n")
    val text: StateFlow<String> = _text.asStateFlow()

    private val _cwd = MutableStateFlow(CodeStore.codeDir(app).absolutePath)
    val cwd: StateFlow<String> = _cwd.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    val history = mutableListOf<String>()

    private val lock = Any()
    private var process: Process? = null
    private var writer: Writer? = null
    private var filter = OutputFilter()
    private val waiting = AtomicInteger(0)

    fun promptLabel(): String {
        val name = File(_cwd.value).name.ifBlank { "/" }
        return "$name $"
    }

    private fun append(s: String) {
        _text.update { old ->
            val n = old + s
            if (n.length > MAX_CHARS) {
                val cut = n.length - MAX_CHARS
                val nl = n.indexOf('\n', cut)
                n.substring(if (nl >= 0) nl + 1 else cut)
            } else {
                n
            }
        }
    }

    private fun onChunk(chunk: String) {
        val out = filter.feed(chunk)
        if (out.text.isNotEmpty()) append(out.text)
        if (out.events.isNotEmpty()) {
            for (e in out.events) {
                if (waiting.get() > 0) waiting.decrementAndGet()
                _cwd.value = e.cwd
            }
            if (!_text.value.endsWith("\n")) append("\n")
            _busy.value = waiting.get() > 0
        }
    }

    private fun startShell(): Boolean {
        return try {
            val dir = File(_cwd.value).takeIf { it.isDirectory } ?: CodeStore.codeDir(app)
            val pb = ProcessBuilder("/system/bin/sh")
            pb.directory(dir)
            pb.redirectErrorStream(true)
            val env = pb.environment()
            env["HOME"] = app.filesDir.absolutePath
            env["TMPDIR"] = app.cacheDir.absolutePath
            env["PATH"] = "/system/bin:/system/xbin"
            env["TERM"] = "dumb"
            val p = pb.start()
            process = p
            writer = p.outputStream.bufferedWriter()
            filter = OutputFilter()
            waiting.set(0)
            Thread {
                val buf = CharArray(2048)
                try {
                    val r = p.inputStream.reader()
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        onChunk(String(buf, 0, n))
                    }
                } catch (_: IOException) {
                }
                if (process === p) {
                    process = null
                    waiting.set(0)
                    _busy.value = false
                    if (!_text.value.endsWith("\n")) append("\n")
                    append("[shell terminata: scrivi un comando per riavviarla]\n")
                }
            }.start()
            true
        } catch (e: Exception) {
            append("Impossibile avviare la shell: ${e.message}\n")
            false
        }
    }

    private fun resolve(name: String): File =
        if (name.startsWith("/")) File(name) else File(_cwd.value, name)

    /** Esegue una riga scritta dall'utente. Va chiamato dal thread principale. */
    fun submit(raw: String, uiContext: Context, onEdit: (String) -> Unit) {
        val line = raw.trim()
        append(promptLabel() + " " + raw + "\n")
        if (line.isEmpty()) return
        if (history.lastOrNull() != line) history.add(line)

        when (val cmd = TermParser.parse(line)) {
            TermCommand.Clear -> _text.value = ""
            TermCommand.Help -> append(HELP_TEXT)
            TermCommand.Storage -> append(storageStatus())
            is TermCommand.Usage -> append(cmd.message + "\n")
            is TermCommand.Python -> runFile(cmd.file) { code ->
                runPython(app, code) { res -> showResult(res) }
            }
            is TermCommand.Node -> runFile(cmd.file) { code ->
                JsRun(uiContext, code) { res -> showResult(res) }.start()
            }
            is TermCommand.Edit -> {
                val name = CodeStore.safeName(cmd.file)
                if (name == null) {
                    append("edit: usa un nome semplice (lettere, numeri, . _ -)\n")
                } else {
                    if (!File(CodeStore.codeDir(app), name).exists()) CodeStore.write(app, name, "")
                    onEdit(name)
                }
            }
            is TermCommand.Fetch -> fetch(cmd)
            is TermCommand.Shell -> runShell(cmd.line)
        }
    }

    private val fetching = AtomicInteger(0)

    /** curl/wget: scarica da internet su un thread a parte, con limiti di tempo e di dimensione. */
    private fun fetch(cmd: TermCommand.Fetch) {
        fetching.incrementAndGet()
        _busy.value = true
        Thread {
            try {
                val conn = (URL(cmd.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "NexusTerminal/1.3 (Android)")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    append("${cmd.tool}: errore HTTP $code\n")
                    return@Thread
                }
                val target = cmd.saveAs
                if (target != null) {
                    val f = resolve(target)
                    var total = 0L
                    conn.inputStream.use { input ->
                        f.outputStream().use { output ->
                            val buf = ByteArray(8192)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > MAX_FETCH_BYTES) throw IOException("file troppo grande (oltre 20 MB)")
                                output.write(buf, 0, n)
                            }
                        }
                    }
                    append("salvato: ${f.name} ($total byte)\n")
                } else {
                    val text = conn.inputStream.reader().use { r ->
                        val buf = CharArray(MAX_PRINT_CHARS)
                        var n = 0
                        while (n < MAX_PRINT_CHARS) {
                            val k = r.read(buf, n, MAX_PRINT_CHARS - n)
                            if (k < 0) break
                            n += k
                        }
                        String(buf, 0, n)
                    }
                    append(text)
                    if (text.length >= MAX_PRINT_CHARS) append("\n[risposta tagliata: usa -o file per salvarla intera]")
                    append("\n")
                }
            } catch (e: Exception) {
                val why = e.message ?: e.javaClass.simpleName
                append("${cmd.tool}: ${if (why.contains("Cleartext", true)) "http non permesso, usa https" else why}\n")
            } finally {
                fetching.decrementAndGet()
                _busy.value = waiting.get() > 0 || fetching.get() > 0
            }
        }.start()
    }

    private fun runFile(name: String, run: (String) -> Unit) {
        val f = resolve(name)
        if (!f.isFile) {
            append("${name}: file non trovato\n")
            return
        }
        val code = try {
            f.readText()
        } catch (e: Exception) {
            append("${name}: impossibile leggerlo (${e.message})\n")
            return
        }
        run(code)
    }

    private fun showResult(res: RunResult) {
        append(if (res.output.isBlank()) "(nessun output)\n" else res.output + "\n")
    }

    private fun runShell(line: String) {
        synchronized(lock) {
            if (process?.isAlive != true && !startShell()) return
            waiting.incrementAndGet()
            _busy.value = true
            try {
                val w = writer ?: return
                w.write(line)
                w.write("\n")
                w.write("__nx=\$?; echo \"<<NX:\${__nx}:\$(pwd)>>\"\n")
                w.flush()
            } catch (e: IOException) {
                append("Errore di scrittura nella shell: ${e.message}\n")
                process = null
                waiting.set(0)
                _busy.value = false
            }
        }
    }

    private fun storageStatus(): String =
        if (FileAccess.isGranted(app)) {
            "OVERDRIVE attivo: la shell può leggere e scrivere nei file del telefono.\n" +
                "Prova: cd ${FileAccess.ROOT} && ls\n"
        } else {
            "OVERDRIVE bloccato: i file del telefono non sono accessibili.\n" +
                "Tocca SBLOCCA nella barra in alto per consentire l'accesso.\n"
        }

    /** Scrive una riga di avviso nel terminale. */
    fun notice(message: String) {
        if (!_text.value.endsWith("\n") && _text.value.isNotEmpty()) append("\n")
        append(message + "\n")
    }

    /**
     * Accesso ai file appena concesso: la shell già avviata va riavviata in silenzio, così al
     * prossimo comando parte una nuova shell che vede anche /sdcard (resta nella stessa cartella).
     */
    fun onFilesUnlocked() {
        synchronized(lock) {
            process?.let {
                process = null
                it.destroyForcibly()
            }
            waiting.set(0)
            _busy.value = fetching.get() > 0
        }
        notice("OVERDRIVE attivo: ora la shell vede i file del telefono. Prova: cd ${FileAccess.ROOT} && ls")
    }

    /** CTRL+C: ferma il comando in corso. La shell riparte da sola al prossimo comando, nella stessa cartella. */
    fun interrupt() {
        synchronized(lock) {
            val p = process ?: return
            process = null
            p.destroyForcibly()
            waiting.set(0)
            _busy.value = false
            append("^C\n")
        }
    }
}

object TerminalHub {
    @Volatile
    private var session: TerminalSession? = null

    fun get(context: Context): TerminalSession =
        session ?: synchronized(this) {
            session ?: TerminalSession(context.applicationContext).also { session = it }
        }
}

// ------------------------------------------------------------------ schermata

private val TermText = Color(0xFFD8D8D8)

@Composable
internal fun TerminalTab(onEdit: (String) -> Unit) {
    val context = LocalContext.current
    val session = remember { TerminalHub.get(context) }
    val text by session.text.collectAsState()
    val cwd by session.cwd.collectAsState()
    val busy by session.busy.collectAsState()

    var input by remember { mutableStateOf("") }
    var histPos by remember { mutableIntStateOf(-1) }
    val scroll = rememberScrollState()

    // OVERDRIVE: accesso ai file del telefono, da concedere come un permesso.
    var granted by remember { mutableStateOf(FileAccess.isGranted(context)) }
    var askDialog by remember { mutableStateOf(false) }

    fun recheckFiles() {
        val now = FileAccess.isGranted(context)
        if (now && !granted) session.onFilesUnlocked()
        granted = now
    }

    val systemScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        recheckFiles()
    }
    val legacyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        recheckFiles()
    }

    fun unlockFiles() {
        if (FileAccess.isGranted(context)) {
            recheckFiles()
        } else if (FileAccess.needsSystemScreen) {
            try {
                systemScreen.launch(FileAccess.settingsIntent(context))
            } catch (_: Exception) {
                try {
                    systemScreen.launch(FileAccess.fallbackIntent())
                } catch (_: Exception) {
                    session.notice("Impossibile aprire le impostazioni: cerca 'Accesso a tutti i file' tra le impostazioni dell'app.")
                }
            }
        } else {
            legacyPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    // La prima volta che si apre il terminale si propone lo sblocco (una volta sola).
    LaunchedEffect(Unit) {
        if (!granted && !Prefs.filesAsked(context)) {
            Prefs.setFilesAsked(context, true)
            askDialog = true
        }
    }

    // Quando arriva altro testo si scende in fondo.
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }

    fun send() {
        val line = input
        input = ""
        histPos = -1
        recheckFiles()
        session.submit(line, context, onEdit)
    }

    fun historyStep(delta: Int) {
        val h = session.history
        if (h.isEmpty()) return
        histPos = (histPos + delta).coerceIn(-1, h.size - 1)
        input = if (histPos < 0) "" else h[h.size - 1 - histPos]
    }

    if (askDialog) {
        AlertDialog(
            onDismissRequest = { askDialog = false },
            containerColor = Panel,
            title = { Text("Sblocca OVERDRIVE", color = White) },
            text = {
                Text(
                    "Il terminale potrà leggere, creare, modificare ed eliminare i file del telefono " +
                        "(Download, Foto, Documenti...). " +
                        (if (FileAccess.needsSystemScreen) {
                            "Si aprirà la schermata di Android: attiva l'interruttore di Nexus Terminal e torna indietro. "
                        } else {
                            ""
                        }) +
                        "Puoi toglierlo quando vuoi dalle impostazioni di Android.",
                    color = Grey
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askDialog = false
                    unlockFiles()
                }) { Text("CONSENTI", color = Red) }
            },
            dismissButton = {
                TextButton(onClick = { askDialog = false }) { Text("ORA NO", color = White) }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().background(EditorBg)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                if (granted) "● OVERDRIVE attivo · file del telefono sbloccati"
                else "○ OVERDRIVE bloccato · file del telefono non accessibili",
                color = if (granted) Green else Grey,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f)
            )
            if (!granted) {
                Text(
                    "SBLOCCA",
                    color = Red,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clickable { askDialog = true }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            SelectionContainer {
                Text(
                    text,
                    color = TermText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            KeyButton("CTRL+C", highlight = busy) { session.interrupt() }
            KeyButton("↑") { historyStep(1) }
            KeyButton("↓") { historyStep(-1) }
            for (sym in listOf("/", "~", "-", ".", "|", ">", "$", "*", "\"", "&")) {
                KeyButton(sym) { input += sym }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                File(cwd).name.ifBlank { "/" } + " $",
                color = Green,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 2.dp)
            )
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                textStyle = TextStyle(
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp
                ),
                cursorBrush = SolidColor(Red),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Send
                ),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.weight(1f)
            )
            Text(
                "INVIA",
                color = Red,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                fontSize = 12.sp,
                modifier = Modifier
                    .clickable { send() }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun KeyButton(label: String, highlight: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = if (highlight) Red else White,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        modifier = Modifier
            .background(EditorBg, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}
