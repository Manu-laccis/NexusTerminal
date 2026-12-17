package com.nexus.terminal

import android.content.Context
import android.os.Build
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import java.util.concurrent.atomic.AtomicInteger

// ------------------------------------------------------------------ comandi

/** Un comando scritto nel terminale: alcuni li gestisce l'app, gli altri vanno alla shell di Android. */
sealed interface TermCommand {
    data object Clear : TermCommand
    data object Help : TermCommand
    data class Python(val file: String) : TermCommand
    data class Node(val file: String) : TermCommand
    data class Edit(val file: String) : TermCommand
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
            else -> TermCommand.Shell(line)
        }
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
        val lt = rest.lastIndexOf('<')
        if (lt >= 0) {
            val tail = rest.substring(lt)
            val maybeMarker = "<<NX:".startsWith(tail) || tail.startsWith("<<NX:")
            if (tail.length <= 300 && !tail.contains(">>") && maybeMarker) {
                carry = tail
                rest = rest.substring(0, lt)
            }
        }
        sb.append(rest)
        return Out(sb.toString(), events)
    }
}

// ------------------------------------------------------------------ sessione

private const val MAX_CHARS = 40_000

private const val HELP_TEXT =
    "Nexus Terminal: shell di Android (sh) con gli strumenti dell'app.\n" +
        "  ls, cd, cat, cp, mv, rm, mkdir, grep, ...   comandi di sistema\n" +
        "  python file.py    esegue un file Python\n" +
        "  node file.js      esegue un file JavaScript (senza rete)\n" +
        "  edit file         apre il file nell'editor\n" +
        "  sh script.sh      esegue uno script (./script non funziona su Android)\n" +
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
            is TermCommand.Shell -> runShell(cmd.line)
        }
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

    /** CTRL+C: ferma il comando in corso. La shell riparte da sola al prossimo comando, nella stessa cartella. */
    fun interrupt() {
        synchronized(lock) {
            val p = process ?: return
            process = null
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    p.toHandle().descendants().forEach { it.destroyForcibly() }
                }
            } catch (_: Throwable) {
            }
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

    // Quando arriva altro testo si scende in fondo.
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }

    fun send() {
        val line = input
        input = ""
        histPos = -1
        session.submit(line, context, onEdit)
    }

    fun historyStep(delta: Int) {
        val h = session.history
        if (h.isEmpty()) return
        histPos = (histPos + delta).coerceIn(-1, h.size - 1)
        input = if (histPos < 0) "" else h[h.size - 1 - histPos]
    }

    Column(modifier = Modifier.fillMaxSize().background(EditorBg)) {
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
