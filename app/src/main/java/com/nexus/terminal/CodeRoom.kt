package com.nexus.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

private sealed interface RunUi {
    data object Running : RunUi
    data class Done(val ok: Boolean, val text: String, val ms: Long) : RunUi
    data class Preview(
        val html: String,
        val blockNet: Boolean,
        val showConsole: Boolean
    ) : RunUi
}

private val EditorBg = Color(0xFF0D0D0D)
private val UserBubble = Color(0xFF2A1212)
private val Green = Color(0xFF55DD88)

private const val MAX_CODE_CHARS = 2500
private const val ONLINE_CODE_CHARS = 12000

@Composable
fun CodeRoomPage(
    vm: AiViewModel,
    openRequest: String? = null,
    onOpenHandled: () -> Unit = {}
) {
    val context = LocalContext.current

    var files by remember { mutableStateOf(CodeStore.list(context)) }
    var current by remember { mutableStateOf(files.first()) }
    var field by remember { mutableStateOf(TextFieldValue(CodeStore.read(context, current))) }
    var dirty by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var showNew by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var runUi by remember { mutableStateOf<RunUi?>(null) }
    var runHint by remember { mutableStateOf<String?>(null) }
    val previewLog = remember { mutableStateListOf<String>() }

    val aiState by vm.modelState.collectAsState()
    val aiMode by vm.mode.collectAsState()
    val cloudReady by vm.cloudReady.collectAsState()
    val aiBusy by vm.busy.collectAsState()
    val aiUsable = if (aiMode == AiMode.ONLINE) cloudReady else aiState == ModelState.Loaded

    fun save() {
        if (dirty) {
            CodeStore.write(context, current, field.text)
            dirty = false
        }
    }

    fun openFile(name: String) {
        save()
        current = name
        field = TextFieldValue(CodeStore.read(context, name))
        dirty = false
        runUi = null
    }

    fun runCode() {
        save()
        val ext = current.substringAfterLast('.', "").lowercase()
        val fileName = current
        val code = field.text
        previewLog.clear()
        runHint = null

        fun finished(r: RunResult) {
            runUi = RunUi.Done(r.ok, r.output, r.ms)
            if (!r.ok) {
                NoticeCenter.post(
                    "Errore in $fileName",
                    r.output.lineSequence().firstOrNull { it.isNotBlank() } ?: "Esecuzione non riuscita"
                )
            }
        }

        when (ext) {
            "js", "mjs" -> {
                runUi = RunUi.Running
                JsRun(context, code) { r -> finished(r) }.start()
            }

            "py" -> {
                runUi = RunUi.Running
                runHint = "Python gira in locale con Pyodide. Al primo avvio scarica circa 10 MB: serve internet."
                PyRun(context, code) { r -> finished(r) }.start()
            }

            "html", "htm" -> runUi = RunUi.Preview(
                code,
                Prefs.blockNet(context),
                Prefs.showConsole(context)
            )

            "md", "markdown" -> runUi = RunUi.Preview(
                Markdown.toHtml(code),
                Prefs.blockNet(context),
                false
            )

            "json" -> finished(JsonTools.format(code))

            else -> runUi = RunUi.Done(
                false,
                "I file .$ext non si possono ancora eseguire.\nSupportati: .js, .py, .html, .md, .json",
                0
            )
        }
    }

    /** Inserisce testo nel punto del cursore; [back] sposta il cursore indietro di quei caratteri. */
    fun insertText(piece: String, back: Int = 0) {
        val start = minOf(field.selection.start, field.selection.end)
        val end = maxOf(field.selection.start, field.selection.end)
        val updated = field.text.replaceRange(start, end, piece)
        field = TextFieldValue(updated, TextRange(start + piece.length - back))
        dirty = true
    }

    fun askAiToFix(error: String) {
        val limit = if (aiMode == AiMode.ONLINE) ONLINE_CODE_CHARS else MAX_CODE_CHARS
        val ctx = "File: $current\n```\n${field.text.take(limit)}\n```"
        vm.send(
            "Questo codice dà un errore. Spiegalo e scrivi la versione corretta.\n\nErrore:\n" +
                error.take(500),
            ctx
        )
        tab = 1
    }

    DisposableEffect(Unit) {
        onDispose { save() }
    }

    // Salvataggio automatico: parte 0,7 secondi dopo l'ultima modifica.
    LaunchedEffect(field.text, current) {
        if (dirty) {
            delay(700)
            save()
        }
    }

    LaunchedEffect(openRequest) {
        if (openRequest != null) {
            val all = CodeStore.list(context)
            if (openRequest in all) {
                files = all
                openFile(openRequest)
                tab = 0
            }
            onOpenHandled()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
        ) {
            TabButton("EDITOR", tab == 0, Modifier.weight(1f)) {
                tab = 0
            }
            TabButton("ASSISTENTE", tab == 1, Modifier.weight(1f)) {
                save()
                tab = 1
            }
        }

        if (tab == 0) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    files.forEach { name ->
                        Text(
                            name,
                            color = if (name == current) Red else White,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .background(
                                    if (name == current) UserBubble else Panel,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { openFile(name) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                    Text(
                        "+ NUOVO",
                        color = Green,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable { showNew = true }
                            .padding(horizontal = 8.dp, vertical = 8.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (dirty) "salvataggio..." else "salvato",
                        color = if (dirty) Grey else Green,
                        fontSize = 11.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { runCode() },
                            enabled = runUi != RunUi.Running
                        ) {
                            Text(
                                "▶ ESEGUI",
                                color = if (runUi != RunUi.Running) Green else Grey,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        TextButton(
                            onClick = { showDelete = true },
                            enabled = files.size > 1
                        ) {
                            Text(
                                "ELIMINA",
                                color = if (files.size > 1) Red else Grey,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .background(EditorBg, RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    BasicTextField(
                        value = field,
                        onValueChange = { v ->
                            if (v.text != field.text) dirty = true
                            field = v
                        },
                        textStyle = TextStyle(
                            color = White,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        ),
                        cursorBrush = SolidColor(Red),
                        visualTransformation = remember(current) {
                            CodeHighlighter(current.substringAfterLast('.', "").lowercase())
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 300.dp)
                    )
                }

                SymbolBar(onInsert = { piece, back -> insertText(piece, back) })

                runUi?.let { ui ->
                    RunPanel(
                        ui = ui,
                        hint = runHint,
                        previewLog = previewLog,
                        canAskAi = aiUsable && !aiBusy,
                        onAskAi = { error -> askAiToFix(error) },
                        onClose = { runUi = null }
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
        } else {
            AssistantTab(
                vm = vm,
                fileName = current,
                code = field.text,
                onUseCode = { newCode ->
                    field = TextFieldValue(newCode)
                    dirty = true
                    tab = 0
                }
            )
        }
    }

    if (showNew) {
        NameDialog(
            onDismiss = { showNew = false },
            onCreate = { raw ->
                val name = CodeStore.safeName(raw)
                if (name != null && name !in files) {
                    save()
                    CodeStore.write(context, name, "")
                    files = CodeStore.list(context)
                    current = name
                    field = TextFieldValue("")
                    dirty = false
                    runUi = null
                    showNew = false
                }
            }
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            containerColor = Panel,
            title = { Text("Eliminare $current?", color = White) },
            text = { Text("Il file verrà cancellato dal telefono.", color = Grey) },
            confirmButton = {
                TextButton(onClick = {
                    CodeStore.delete(context, current)
                    files = CodeStore.list(context)
                    current = files.first()
                    field = TextFieldValue(CodeStore.read(context, current))
                    dirty = false
                    runUi = null
                    showDelete = false
                }) { Text("ELIMINA", color = Red) }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) {
                    Text("ANNULLA", color = White)
                }
            }
        )
    }
}

/** Simboli difficili da scrivere sulla tastiera del telefono: un tocco li inserisce nel codice. */
@Composable
private fun SymbolBar(onInsert: (String, Int) -> Unit) {
    // Il secondo valore sposta il cursore indietro, così le coppie lo lasciano al centro.
    val keys = listOf(
        "TAB" to Pair("  ", 0),
        "{}" to Pair("{}", 1),
        "()" to Pair("()", 1),
        "[]" to Pair("[]", 1),
        "\"\"" to Pair("\"\"", 1),
        "''" to Pair("''", 1),
        ";" to Pair(";", 0),
        ":" to Pair(":", 0),
        "=" to Pair("=", 0),
        "<" to Pair("<", 0),
        ">" to Pair(">", 0),
        "/" to Pair("/", 0),
        "#" to Pair("#", 0),
        "_" to Pair("_", 0),
        "+" to Pair("+", 0),
        "-" to Pair("-", 0),
        "*" to Pair("*", 0),
        "&" to Pair("&", 0),
        "|" to Pair("|", 0)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        keys.forEach { (label, value) ->
            Text(
                label,
                color = White,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                modifier = Modifier
                    .background(Panel, RoundedCornerShape(6.dp))
                    .clickable { onInsert(value.first, value.second) }
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            )
        }
    }
}

/** Pannello sotto l'editor: mostra il risultato dell'esecuzione o l'anteprima HTML. */
@Composable
private fun RunPanel(
    ui: RunUi,
    hint: String?,
    previewLog: SnapshotStateList<String>,
    canAskAi: Boolean,
    onAskAi: (String) -> Unit,
    onClose: () -> Unit
) {
    var full by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .background(Panel, RoundedCornerShape(10.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val title = when (ui) {
                RunUi.Running -> "IN ESECUZIONE..."
                is RunUi.Done ->
                    if (ui.ok) "✓ RISULTATO · ${ui.ms} ms" else "✖ ERRORE · ${ui.ms} ms"
                is RunUi.Preview -> "ANTEPRIMA"
            }
            val titleColor = when (ui) {
                is RunUi.Done -> if (ui.ok) Green else Red
                else -> Grey
            }
            Text(title, color = titleColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ui is RunUi.Preview) {
                    Text(
                        "SCHERMO INTERO",
                        color = White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable { full = true }
                            .padding(4.dp)
                    )
                }
                Text(
                    "CHIUDI",
                    color = Grey,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { onClose() }
                        .padding(4.dp)
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        when (ui) {
            RunUi.Running -> {
                CircularProgressIndicator(
                    color = Red,
                    strokeWidth = 2.dp,
                    modifier = Modifier.width(20.dp).height(20.dp)
                )
                if (hint != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(hint, color = Grey, fontSize = 11.sp)
                }
            }

            is RunUi.Done -> {
                Text(
                    ui.text.ifBlank { "(nessun output)" },
                    color = if (ui.ok) White else Color(0xFFFF8A8A),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                )
                if (!ui.ok && canAskAi) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "CHIEDI ALL'AI DI CORREGGERE",
                        color = Red,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable { onAskAi(ui.text) }
                            .padding(vertical = 4.dp)
                    )
                }
            }

            is RunUi.Preview -> {
                if (full) {
                    Text(
                        "Anteprima aperta a schermo intero.",
                        color = Grey,
                        fontSize = 12.sp
                    )
                } else {
                    PreviewView(
                        html = ui.html,
                        blockNet = ui.blockNet,
                        lines = previewLog,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                    )
                }

                if (ui.blockNet) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Rete bloccata nell'anteprima (si cambia da Settings).",
                        color = Grey,
                        fontSize = 10.sp
                    )
                }

                if (ui.showConsole && previewLog.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    ConsoleView(previewLog)
                }

                if (full) {
                    Dialog(
                        onDismissRequest = { full = false },
                        properties = DialogProperties(usePlatformDefaultWidth = false)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Background)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Panel)
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "ANTEPRIMA",
                                    color = Grey,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "CHIUDI",
                                    color = Red,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clickable { full = false }
                                        .padding(4.dp)
                                )
                            }
                            PreviewView(
                                html = ui.html,
                                blockNet = ui.blockNet,
                                lines = previewLog,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                            if (ui.showConsole && previewLog.isNotEmpty()) {
                                Box(modifier = Modifier.padding(12.dp)) {
                                    ConsoleView(previewLog)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Console dell'anteprima HTML: console.log, avvisi ed errori della pagina. */
@Composable
private fun ConsoleView(lines: List<String>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EditorBg, RoundedCornerShape(8.dp))
            .padding(10.dp)
    ) {
        Text("CONSOLE", color = Grey, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 110.dp)
                .verticalScroll(rememberScrollState())
        ) {
            lines.forEach { line ->
                Text(
                    line,
                    color = when {
                        line.startsWith("✖") -> Color(0xFFFF8A8A)
                        line.startsWith("⚠") -> Color(0xFFFFB86B)
                        else -> White
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun TabButton(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clickable { onClick() }
            .padding(top = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            label,
            color = if (selected) Red else Grey,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(if (selected) Red else Color.Transparent)
        )
    }
}

@Composable
private fun NameDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text("Nuovo file", color = White) },
        text = {
            Column {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = White,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 15.sp
                    ),
                    cursorBrush = SolidColor(Red),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(EditorBg, RoundedCornerShape(8.dp))
                        .padding(14.dp),
                    decorationBox = { inner ->
                        Box {
                            if (name.isEmpty()) {
                                Text("esempio.py", color = Grey)
                            }
                            inner()
                        }
                    }
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Lettere, numeri, punto, trattino. Massimo 40 caratteri.",
                    color = Grey,
                    fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name) }) {
                Text("CREA", color = Red)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("ANNULLA", color = White)
            }
        }
    )
}

// ------------------------------------------------------------------ assistente

@Composable
private fun AssistantTab(
    vm: AiViewModel,
    fileName: String,
    code: String,
    onUseCode: (String) -> Unit
) {
    val state by vm.modelState.collectAsState()
    val mode by vm.mode.collectAsState()
    val cloudReady by vm.cloudReady.collectAsState()
    val messages by vm.messages.collectAsState()
    val busy by vm.busy.collectAsState()

    var input by remember { mutableStateOf("") }
    var withCode by remember { mutableStateOf(true) }
    var showConfig by remember { mutableStateOf(false) }

    // Il modello locale si carica in memoria solo in modalità locale.
    LaunchedEffect(state, mode) {
        if (mode == AiMode.LOCAL && state == ModelState.Ready) vm.loadModel()
    }

    val usable = if (mode == AiMode.ONLINE) cloudReady else state == ModelState.Loaded

    fun codeContext(): String? =
        if (withCode && code.isNotBlank()) {
            val limit = if (mode == AiMode.ONLINE) ONLINE_CODE_CHARS else MAX_CODE_CHARS
            "File: $fileName\n```\n${code.take(limit)}\n```"
        } else {
            null
        }

    fun ask(question: String) {
        vm.send(question, codeContext())
    }

    val ready = usable && !busy

    Column(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            AiModeChips(mode) { vm.setMode(it) }
        }

        if (mode == AiMode.ONLINE) {
            OnlineCard(cloudReady) { showConfig = true }
        } else {
            ModelCard(vm, state)
        }

        val listState = rememberLazyListState()
        val lastLength = messages.lastOrNull()?.text?.length ?: 0
        LaunchedEffect(messages.size, lastLength) {
            if (messages.isNotEmpty()) listState.scrollToItem(messages.lastIndex)
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Text(
                        "Scrivi una domanda o usa uno dei pulsanti qui sotto. " +
                            "L'assistente legge il file aperto nell'editor. " +
                            "Online risponde più in fretta e non pesa sul telefono, in locale funziona anche senza internet.",
                        color = Grey,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }
            itemsIndexed(messages) { _, msg ->
                MessageBubble(msg, onUseCode)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QuickAction("Spiega", ready) { ask("Spiega cosa fa questo codice.") }
            QuickAction("Correggi", ready) {
                ask("Trova gli errori in questo codice e scrivi la versione corretta.")
            }
            QuickAction("Commenta", ready) {
                ask("Aggiungi commenti brevi a questo codice e riscrivilo.")
            }
            QuickAction("Ottimizza", ready) {
                ask("Rendi questo codice più semplice ed efficiente.")
            }
            QuickAction("Test", ready) { ask("Scrivi dei test per questo codice.") }
            Text(
                if (withCode) "CODICE: SÌ" else "CODICE: NO",
                color = if (withCode) Green else Grey,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { withCode = !withCode }
                    .padding(8.dp)
            )
            Text(
                "PULISCI",
                color = Grey,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { vm.clearChat() }
                    .padding(8.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                maxLines = 4,
                enabled = usable,
                textStyle = TextStyle(color = White, fontSize = 15.sp),
                cursorBrush = SolidColor(Red),
                modifier = Modifier
                    .weight(1f)
                    .background(Panel, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                decorationBox = { inner ->
                    Box {
                        if (input.isEmpty()) {
                            Text(
                                if (usable) "Chiedi qualcosa..." else "Assistente non attivo",
                                color = Grey
                            )
                        }
                        inner()
                    }
                }
            )
            Spacer(Modifier.width(6.dp))
            if (busy) {
                IconButton(onClick = { vm.stop() }) {
                    Icon(Icons.Default.Close, contentDescription = "Ferma", tint = Red)
                }
            } else {
                IconButton(
                    onClick = {
                        val q = input.trim()
                        if (q.isNotEmpty()) {
                            ask(q)
                            input = ""
                        }
                    },
                    enabled = ready
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Invia",
                        tint = if (ready) Red else Grey
                    )
                }
            }
        }
    }

    if (showConfig) {
        AiConfigDialog(
            onDismiss = { showConfig = false },
            onSaved = {
                vm.refreshCloud()
                vm.setMode(AiMode.ONLINE)
                showConfig = false
            }
        )
    }
}

@Composable
private fun QuickAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (enabled) White else Grey,
        fontSize = 12.sp,
        modifier = Modifier
            .background(Panel, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

@Composable
private fun OnlineCard(ready: Boolean, onConfigure: () -> Unit) {
    if (ready) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("● Online · veloce, nessun carico sul telefono", color = Green, fontSize = 11.sp)
            Text(
                "IMPOSTAZIONI",
                color = Grey,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { onConfigure() }
            )
        }
    } else {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .background(Panel, RoundedCornerShape(12.dp))
                .padding(14.dp)
        ) {
            Text("ASSISTENTE AI ONLINE", color = Red, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "Collega un servizio AI con la tua chiave API: le risposte sono più veloci " +
                    "e il telefono non deve eseguire il modello.",
                color = White,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "CONFIGURA",
                color = Red,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { onConfigure() }
                    .padding(vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun ModelCard(vm: AiViewModel, state: ModelState) {
    val cardModifier = Modifier
        .fillMaxWidth()
        .padding(12.dp)
        .background(Panel, RoundedCornerShape(12.dp))
        .padding(14.dp)

    when (state) {
        ModelState.Loaded -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "● ${ModelSpec.NAME} attivo · offline",
                    color = Green,
                    fontSize = 11.sp
                )
            }
        }

        ModelState.Missing -> Column(cardModifier) {
            Text("ASSISTENTE AI LOCALE", color = Red, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "Serve scaricare il modello ${ModelSpec.NAME} (${ModelSpec.SIZE_LABEL}). " +
                    "Si fa una volta sola, meglio con il Wi-Fi. Dopo funziona senza internet.",
                color = White,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "SCARICA MODELLO",
                color = Red,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { vm.download() }
                    .padding(vertical = 6.dp)
            )
        }

        is ModelState.Downloading -> Column(cardModifier) {
            val fraction = if (state.total > 0) {
                (state.done.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            Text("DOWNLOAD IN CORSO", color = Red, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { fraction },
                color = Red,
                trackColor = Background,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "${state.done / 1_000_000} / ${state.total / 1_000_000} MB",
                color = Grey,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "ANNULLA",
                color = White,
                fontSize = 12.sp,
                modifier = Modifier
                    .clickable { vm.cancelDownload() }
                    .padding(vertical = 6.dp)
            )
        }

        ModelState.Ready, ModelState.Loading -> Row(
            modifier = cardModifier,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                color = Red,
                strokeWidth = 2.dp,
                modifier = Modifier.width(22.dp).height(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Text("Caricamento del modello...", color = White, fontSize = 13.sp)
        }

        is ModelState.Failed -> Column(cardModifier) {
            Text("PROBLEMA", color = Red, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(state.message, color = White, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(
                    "RIPROVA",
                    color = Red,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable {
                            if (vm.hasModelFile()) vm.loadModel() else vm.download()
                        }
                        .padding(vertical = 6.dp)
                )
                Text(
                    "ELIMINA MODELLO",
                    color = Grey,
                    modifier = Modifier
                        .clickable { vm.deleteModel() }
                        .padding(vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun MessageBubble(msg: ChatMsg, onUseCode: (String) -> Unit) {
    val clipboard = LocalClipboardManager.current

    if (msg.fromUser) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text(
                msg.text,
                color = White,
                fontSize = 14.sp,
                modifier = Modifier
                    .background(UserBubble, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Panel, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (msg.text.isBlank()) {
            Text("...", color = Grey)
        }
        splitBlocks(msg.text).forEach { (isCode, content) ->
            if (!isCode) {
                Text(content, color = White, fontSize = 14.sp)
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(EditorBg, RoundedCornerShape(8.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        content,
                        color = White,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Text(
                            "COPIA",
                            color = Grey,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable {
                                clipboard.setText(AnnotatedString(content))
                            }
                        )
                        Text(
                            "USA NELL'EDITOR",
                            color = Red,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { onUseCode(content) }
                        )
                    }
                }
            }
        }
    }
}

/** Divide il testo in pezzi di prosa (false) e blocchi di codice (true). */
private fun splitBlocks(text: String): List<Pair<Boolean, String>> {
    val result = mutableListOf<Pair<Boolean, String>>()
    text.split("```").forEachIndexed { index, part ->
        if (index % 2 == 1) {
            val code = part.substringAfter('\n', "").trimEnd()
            if (code.isNotEmpty()) result.add(true to code)
        } else {
            val prose = part.trim()
            if (prose.isNotEmpty()) result.add(false to prose)
        }
    }
    return result
}
