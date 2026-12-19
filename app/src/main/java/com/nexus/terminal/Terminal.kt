package com.nexus.terminal

import android.Manifest
import android.view.KeyEvent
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.view.TerminalView

/**
 * Il terminale vero: una shell su uno pseudoterminale (come Termux), con colori, CTRL, frecce e
 * programmi interattivi. Da qui si arriva anche a Python, JavaScript, editor e assistente.
 */
@Composable
internal fun TerminalTab(vm: AiViewModel, onEdit: (String) -> Unit) {
    val context = LocalContext.current
    val currentOnEdit by rememberUpdatedState(onEdit)
    var startError by remember { mutableStateOf<String?>(null) }

    // OVERDRIVE: accesso ai file del telefono, da concedere come un permesso.
    var granted by remember { mutableStateOf(FileAccess.isGranted(context)) }
    var askDialog by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }

    fun recheckFiles() {
        val now = FileAccess.isGranted(context)
        // Una shell già avviata potrebbe non vedere i file: se ne apre una nuova, le altre restano.
        if (now && !granted) TerminalHub.onFilesUnlocked()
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
                    hint = "Impossibile aprire le impostazioni: cerca 'Accesso a tutti i file' tra quelle dell'app."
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

    SideEffect { TerminalHub.ai = vm }
    DisposableEffect(Unit) {
        val handler: (String) -> Unit = { name -> currentOnEdit(name) }
        TerminalHub.editHandler = handler
        onDispose {
            if (TerminalHub.editHandler === handler) TerminalHub.editHandler = null
        }
    }
    LaunchedEffect(Unit) {
        try {
            TerminalHub.ensure(context)
        } catch (t: Throwable) {
            startError = t.message ?: t.javaClass.simpleName
        }
    }
    DisposableEffect(Unit) {
        onDispose { TerminalHub.view?.let { TerminalHub.detach(it) } }
    }

    val tabs by TerminalHub.tabs.collectAsState()
    val activeId by TerminalHub.activeId.collectAsState()
    val revision by TerminalHub.revision.collectAsState()
    val ctrl by TerminalHub.ctrl.collectAsState()
    val alt by TerminalHub.alt.collectAsState()
    val active = tabs.firstOrNull { it.id == activeId } ?: tabs.firstOrNull()

    // Se tutte le finestre sono state chiuse (tasto CHIUDI della notifica), ne riparte una.
    LaunchedEffect(tabs.isEmpty()) {
        if (tabs.isEmpty()) {
            try {
                TerminalHub.ensure(context)
            } catch (_: Throwable) {
            }
        }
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
        // Stato dello sblocco dei file del telefono.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                hint ?: (if (granted) "● OVERDRIVE attivo · file del telefono sbloccati"
                else "○ OVERDRIVE bloccato · file del telefono non accessibili"),
                color = if (granted) Green else Grey,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f)
            )
            if (!granted) {
                Text(
                    "SBLOCCA",
                    color = Red,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clickable { askDialog = true }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }

        // Le finestre del terminale.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEachIndexed { i, t ->
                KeyButton(if (t.linux) "L${i + 1}" else "${i + 1}", highlight = t.id == active?.id) { TerminalHub.select(t.id) }
            }
            KeyButton("+") { TerminalHub.newTab() }
            KeyButton("LINUX") { TerminalHub.newLinuxTab() }
            KeyButton("CHIUDI") { active?.let { TerminalHub.close(it.id) } }
            KeyButton("A-") { TerminalHub.zoom(-1) }
            KeyButton("A+") { TerminalHub.zoom(1) }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (active != null) {
                val session = active.session
                AndroidView(
                    factory = { ctx ->
                        TerminalView(ctx, null).apply {
                            isFocusable = true
                            isFocusableInTouchMode = true
                            setTerminalViewClient(TerminalHub.viewClient)
                            TerminalHub.attach(this)
                        }
                    },
                    update = { v ->
                        if (v.attachSession(session)) v.requestFocus()
                        v.onScreenUpdated()
                    },
                    modifier = Modifier.fillMaxSize()
                )
                if (revision >= 0 && !session.isRunning) {
                    Text(
                        "Shell chiusa (codice ${session.exitStatus}). Tocca + per aprirne una nuova.",
                        color = Grey,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                    )
                }
            } else {
                Text(
                    startError?.let { "Il terminale non parte: $it" } ?: "Avvio del terminale...",
                    color = Grey,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // La barra dei tasti che sulla tastiera del telefono non ci sono.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KeyButton("TASTIERA") { TerminalHub.showKeyboard() }
            KeyButton("ESC") { TerminalHub.sendRaw("\u001b") }
            KeyButton("TAB") { TerminalHub.sendRaw("\t") }
            KeyButton("CTRL", highlight = ctrl) { TerminalHub.ctrl.value = !TerminalHub.ctrl.value }
            KeyButton("ALT", highlight = alt) { TerminalHub.alt.value = !TerminalHub.alt.value }
            KeyButton("^C") { TerminalHub.sendRaw("\u0003") }
            KeyButton("^D") { TerminalHub.sendRaw("\u0004") }
            KeyButton("←") { TerminalHub.sendKey(KeyEvent.KEYCODE_DPAD_LEFT) }
            KeyButton("↓") { TerminalHub.sendKey(KeyEvent.KEYCODE_DPAD_DOWN) }
            KeyButton("↑") { TerminalHub.sendKey(KeyEvent.KEYCODE_DPAD_UP) }
            KeyButton("→") { TerminalHub.sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
            KeyButton("HOME") { TerminalHub.sendKey(KeyEvent.KEYCODE_MOVE_HOME) }
            KeyButton("END") { TerminalHub.sendKey(KeyEvent.KEYCODE_MOVE_END) }
            KeyButton("PGSU") { TerminalHub.sendKey(KeyEvent.KEYCODE_PAGE_UP) }
            KeyButton("PGGIU") { TerminalHub.sendKey(KeyEvent.KEYCODE_PAGE_DOWN) }
            KeyButton("INCOLLA") { TerminalHub.paste() }
            for (sym in listOf("/", "~", "-", ".", "|", ">", "<", "$", "*", "\"", "'", "&", "_", "=", ":", ";")) {
                KeyButton(sym) { TerminalHub.sendChars(sym) }
            }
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
