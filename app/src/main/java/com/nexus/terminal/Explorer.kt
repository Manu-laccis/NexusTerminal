package com.nexus.terminal

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Ask { NEW_FOLDER, NEW_FILE, RENAME }

/** Esplora file: cartelle e file dell'app e del telefono, con copia, sposta, rinomina ed elimina. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ExplorerTab(onEdit: (String) -> Unit) {
    val context = LocalContext.current
    val codeDir = remember { CodeStore.codeDir(context) }
    val homeDir = remember { TerminalEnv.home(context) }
    val phoneDir = remember { File("/storage/emulated/0") }
    val roots = remember {
        listOf(
            codeDir to "C:\\Nexus\\Code",
            homeDir to "C:\\Users\\Nexus",
            phoneDir to "D:\\"
        )
    }

    var dir by remember { mutableStateOf(codeDir) }
    var refresh by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf("") }
    var clip by remember { mutableStateOf<Pair<File, Boolean>?>(null) } // file, true = sposta
    var menuFor by remember { mutableStateOf<File?>(null) }
    var deleteFor by remember { mutableStateOf<File?>(null) }
    var copyToCodeFor by remember { mutableStateOf<File?>(null) }
    var ask by remember { mutableStateOf<Pair<Ask, File?>?>(null) }

    val entries = remember(dir, refresh) { FileOps.list(dir) }
    val readable = remember(dir, refresh) { dir.listFiles() != null }
    val fmt = remember { SimpleDateFormat("dd/MM/yy HH:mm", Locale.ITALY) }

    fun go(target: File) {
        if (target.isDirectory) {
            dir = target
            note = ""
        } else {
            note = "Cartella non disponibile"
        }
    }

    fun goPhone() {
        if (!FileAccess.isGranted(context)) {
            note = "Per vedere i file del telefono sblocca OVERDRIVE nella scheda TERMINALE"
        } else {
            go(phoneDir)
        }
    }

    fun run(action: () -> Unit) {
        try {
            action()
            note = ""
        } catch (e: Exception) {
            note = e.message ?: "Operazione non riuscita"
        }
        refresh++
    }

    fun openFile(f: File) {
        if (f.parentFile?.canonicalPath == codeDir.canonicalPath && CodeStore.safeName(f.name) != null) {
            onEdit(f.name)
        } else if (FileOps.looksLikeText(f)) {
            copyToCodeFor = f
        } else {
            note = "Questo tipo di file non si apre qui"
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(EditorBg)) {
        // Unità
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Chip("C: Codici") { go(codeDir) }
            Chip("C: Home") { go(homeDir) }
            Chip("D: Telefono") { goPhone() }
        }

        // Percorso
        Text(
            FileOps.winPath(dir, roots),
            color = Green,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
        )

        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val parent = dir.parentFile
            if (parent != null && parent.canRead()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { go(parent) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text("↰  ..", color = White, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                    }
                }
            }
            if (!readable) {
                item {
                    Text(
                        "Cartella non leggibile",
                        color = Grey,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else if (entries.isEmpty()) {
                item { Text("Cartella vuota", color = Grey, modifier = Modifier.padding(12.dp)) }
            }
            items(entries, key = { it.file.path }) { e ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { if (e.isDir) go(e.file) else openFile(e.file) },
                            onLongClick = { menuFor = e.file }
                        )
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (e.isDir) "📁" else "📄", fontSize = 18.sp)
                    Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(
                            e.name,
                            color = if (e.isDir) White else TermTextColor,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            (if (e.isDir) "cartella" else FileOps.sizeLabel(e.size)) + " · " +
                                fmt.format(Date(e.modified)),
                            color = Grey,
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        "⋮",
                        color = Grey,
                        fontSize = 20.sp,
                        modifier = Modifier.clickable { menuFor = e.file }.padding(horizontal = 10.dp)
                    )
                }
            }
        }

        if (note.isNotEmpty()) {
            Text(
                note,
                color = Red,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().background(Panel).padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        // Barra azioni
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Chip("+ CARTELLA") { ask = Ask.NEW_FOLDER to null }
            Chip("+ FILE") { ask = Ask.NEW_FILE to null }
            clip?.let { (f, cut) ->
                Chip("INCOLLA ${f.name.take(14)}", highlight = true) {
                    run { if (cut) FileOps.move(f, dir) else FileOps.copy(f, dir) }
                    if (cut) clip = null
                }
            }
            Chip("AGGIORNA") { refresh++ }
        }
    }

    // Menu di un elemento
    menuFor?.let { f ->
        AlertDialog(
            onDismissRequest = { menuFor = null },
            containerColor = Panel,
            title = { Text(f.name, color = White, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    if (f.isFile) MenuItem("Apri / modifica") { menuFor = null; openFile(f) }
                    MenuItem("Copia") { clip = f to false; note = ""; menuFor = null }
                    MenuItem("Sposta") { clip = f to true; note = ""; menuFor = null }
                    MenuItem("Rinomina") { ask = Ask.RENAME to f; menuFor = null }
                    MenuItem("Elimina", danger = true) { deleteFor = f; menuFor = null }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { menuFor = null }) { Text("CHIUDI", color = White) } }
        )
    }

    deleteFor?.let { f ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            containerColor = Panel,
            title = { Text("Eliminare ${f.name}?", color = White) },
            text = {
                Text(
                    if (f.isDirectory) "La cartella e tutto il suo contenuto verranno eliminati. Non si può annullare."
                    else "Il file verrà eliminato. Non si può annullare.",
                    color = Grey
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteFor = null
                    run { if (!FileOps.delete(f)) throw java.io.IOException("Impossibile eliminare ${f.name}") }
                    if (clip?.first == f) clip = null
                }) { Text("ELIMINA", color = Red) }
            },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text("ANNULLA", color = White) } }
        )
    }

    copyToCodeFor?.let { f ->
        AlertDialog(
            onDismissRequest = { copyToCodeFor = null },
            containerColor = Panel,
            title = { Text("Aprire ${f.name}?", color = White) },
            text = {
                Text(
                    "L'editor modifica solo i file della cartella dei codici. Ne faccio una copia lì e la apro: l'originale non cambia.",
                    color = Grey
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    copyToCodeFor = null
                    try {
                        val name = FileOps.uniqueTarget(codeDir, FileOps.codeName(f.name)).name
                        f.copyTo(File(codeDir, name))
                        refresh++
                        onEdit(name)
                    } catch (e: Exception) {
                        note = e.message ?: "Copia non riuscita"
                    }
                }) { Text("COPIA E APRI", color = Red) }
            },
            dismissButton = { TextButton(onClick = { copyToCodeFor = null }) { Text("ANNULLA", color = White) } }
        )
    }

    ask?.let { (kind, target) ->
        var text by remember(kind, target) { mutableStateOf(if (kind == Ask.RENAME) target?.name.orEmpty() else "") }
        AlertDialog(
            onDismissRequest = { ask = null },
            containerColor = Panel,
            title = {
                Text(
                    when (kind) {
                        Ask.NEW_FOLDER -> "Nuova cartella"
                        Ask.NEW_FILE -> "Nuovo file"
                        Ask.RENAME -> "Rinomina"
                    },
                    color = White
                )
            },
            text = {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = TextStyle(color = White, fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                    cursorBrush = SolidColor(Red),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(EditorBg, RoundedCornerShape(6.dp))
                        .padding(10.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val raw = text
                    ask = null
                    run {
                        when (kind) {
                            Ask.NEW_FOLDER -> FileOps.newFolder(dir, raw)
                            Ask.NEW_FILE -> FileOps.newFile(dir, raw)
                            Ask.RENAME -> target?.let { FileOps.rename(it, raw) }
                        }
                    }
                }) { Text("OK", color = Red) }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("ANNULLA", color = White) } }
        )
    }
}

private val TermTextColor = androidx.compose.ui.graphics.Color(0xFFD8D8D8)

@Composable
private fun Chip(label: String, highlight: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = if (highlight) Red else White,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        modifier = Modifier
            .background(EditorBg, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp)
    )
}

@Composable
private fun MenuItem(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = if (danger) Red else White,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 11.dp)
    )
}
