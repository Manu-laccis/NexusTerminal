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

internal val EditorBg = Color(0xFF0D0D0D)
internal val UserBubble = Color(0xFF2A1212)
internal val Green = Color(0xFF55DD88)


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
    val previewLog = remember { mutableStateListOf<String>() }

    val aiState by vm.modelState.collectAsState()
    val aiProvider by vm.provider.collectAsState()
    val aiConnected by vm.connected.collectAsState()
    val aiBusy by vm.busy.collectAsState()

    // Il modello locale si carica appena si apre la Code Room, così è pronto quando serve.
    LaunchedEffect(aiProvider, aiState) {
        if (aiProvider == Provider.LOCAL && aiState == ModelState.Ready) vm.loadModel()
    }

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

    /** Dopo il terminale: i file possono essere cambiati, creati o cancellati da lì. */
    fun refreshFromDisk() {
        val all = CodeStore.list(context)
        files = all
        if (current !in all) {
            dirty = false
            current = all.first()
            field = TextFieldValue(CodeStore.read(context, current))
            runUi = null
        } else if (!dirty) {
            field = TextFieldValue(CodeStore.read(context, current))
        }
    }

    fun runCode() {
        save()
        val ext = current.substringAfterLast('.', "").lowercase()
        val fileName = current
        val code = field.text
        previewLog.clear()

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
                runPython(context, code) { r -> finished(r) }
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
                "I file .$ext non si possono ancora eseguire.\nSupportati: .py, .js, .html, .md e .json",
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
        vm.send(
            "Questo codice dà un errore. Spiegalo e scrivi la versione corretta.\n\nErrore:\n" +
                error.take(500),
            current,
            field.text
        )
        tab = 2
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
                if (tab != 0) refreshFromDisk()
                tab = 0
            }
            TabButton("TERMINALE", tab == 1, Modifier.weight(1f)) {
                save()
                tab = 1
            }
            TabButton("FILE", tab == 3, Modifier.weight(1f)) {
                save()
                tab = 3
            }
            TabButton("ASSISTENTE", tab == 2, Modifier.weight(1f)) {
                save()
                tab = 2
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
                        previewLog = previewLog,
                        canAskAi = aiConnected && !aiBusy,
                        onAskAi = { error -> askAiToFix(error) },
                        onClose = { runUi = null }
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
        } else if (tab == 1) {
            TerminalTab(
                vm = vm,
                onEdit = { name ->
                    files = CodeStore.list(context)
                    openFile(name)
                    tab = 0
                }
            )
        } else if (tab == 3) {
            ExplorerTab(
                onEdit = { name ->
                    files = CodeStore.list(context)
                    openFile(name)
                    tab = 0
                }
            )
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
            RunUi.Running -> CircularProgressIndicator(
                color = Red,
                strokeWidth = 2.dp,
                modifier = Modifier.width(20.dp).height(20.dp)
            )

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
            fontSize = 12.sp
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
