package com.nexus.terminal

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ErrorText = Color(0xFFFF8A8A)

@Composable
internal fun AssistantTab(
    vm: AiViewModel,
    fileName: String,
    code: String,
    onUseCode: (String) -> Unit
) {
    val provider by vm.provider.collectAsState()
    val localState by vm.modelState.collectAsState()
    val cloud by vm.cloud.collectAsState()
    val messages by vm.messages.collectAsState()
    val busy by vm.busy.collectAsState()
    val connected by vm.connected.collectAsState()

    var input by remember { mutableStateOf("") }
    var withCode by remember { mutableStateOf(true) }

    fun ask(question: String) {
        vm.send(question, fileName, if (withCode) code else null)
    }

    val ready = connected && !busy

    Column(modifier = Modifier.fillMaxSize()) {
        ProviderBar(provider) { vm.setProvider(it) }

        if (provider == Provider.LOCAL) {
            // Senza il modello attivo la scheda può occupare lo spazio e scorrere: così il pulsante
            // di download non finisce nascosto sotto la barra, anche con descrizioni lunghe.
            LocalCard(
                vm,
                localState,
                if (localState == ModelState.Loaded) Modifier else Modifier.weight(1f, fill = false)
            )
        } else {
            CloudCard(vm, provider, cloud[provider] ?: CloudState.Disconnected)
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
                            "L'assistente legge il file aperto nell'editor.",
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
                enabled = connected,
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
                                if (connected) "Chiedi qualcosa..." else "Assistente non attivo",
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
}

@Composable
private fun ProviderBar(current: Provider, onSelect: (Provider) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Provider.entries.forEach { p ->
            val selected = p == current
            Text(
                p.label,
                color = if (selected) Red else Grey,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .background(if (selected) UserBubble else Panel, RoundedCornerShape(10.dp))
                    .clickable { onSelect(p) }
                    .padding(vertical = 10.dp)
            )
        }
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

// ------------------------------------------------------------------ Groq e Claude

@Composable
private fun CloudCard(vm: AiViewModel, p: Provider, state: CloudState) {
    var key by remember(p) { mutableStateOf("") }
    var showPicker by remember(p) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    val cardModifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 4.dp)
        .background(Panel, RoundedCornerShape(12.dp))
        .padding(14.dp)

    LaunchedEffect(state) {
        if (state is CloudState.Connected) key = ""
    }

    when (state) {
        is CloudState.Connected -> Column(cardModifier) {
            Text(
                "● ${p.title} collegato",
                color = Green,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Modello: ${state.model}",
                color = White,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Text(
                    "CAMBIA MODELLO",
                    color = Red,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable {
                            showPicker = true
                            vm.refreshModels(p)
                        }
                        .padding(vertical = 4.dp)
                )
                Text(
                    "SCOLLEGA",
                    color = Grey,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { vm.disconnectCloud(p) }
                        .padding(vertical = 4.dp)
                )
            }
        }

        CloudState.Connecting -> Row(
            modifier = cardModifier,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                color = Red,
                strokeWidth = 2.dp,
                modifier = Modifier.width(22.dp).height(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Text("Verifico la chiave...", color = White, fontSize = 13.sp)
        }

        else -> Column(cardModifier) {
            Text(
                "COLLEGA ${p.title.uppercase()}",
                color = Red,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (p == Provider.GROQ) {
                    "Crea una chiave su console.groq.com, sezione API Keys, e incollala qui."
                } else {
                    "Crea una chiave su console.anthropic.com, sezione API Keys, e incollala qui. " +
                        "Serve credito sull'account."
                },
                color = Grey,
                fontSize = 11.sp
            )
            Text(
                "La chiave resta cifrata sul telefono e viene inviata solo a ${p.title}.",
                color = Grey,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(10.dp))
            BasicTextField(
                value = key,
                onValueChange = { key = it },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false
                ),
                textStyle = TextStyle(
                    color = White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(Red),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(EditorBg, RoundedCornerShape(8.dp))
                    .padding(14.dp),
                decorationBox = { inner ->
                    Box {
                        if (key.isEmpty()) Text("Incolla qui la chiave", color = Grey)
                        inner()
                    }
                }
            )
            if (state is CloudState.Failed) {
                Spacer(Modifier.height(8.dp))
                Text(state.message, color = ErrorText, fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Text(
                    "INCOLLA",
                    color = White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { clipboard.getText()?.text?.let { key = it } }
                        .padding(vertical = 4.dp)
                )
                Text(
                    "COLLEGA",
                    color = Red,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { vm.connectCloud(p, key) }
                        .padding(vertical = 4.dp)
                )
            }
        }
    }

    if (showPicker && state is CloudState.Connected) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            containerColor = Panel,
            title = { Text("Scegli il modello", color = White) },
            text = {
                if (state.models.isEmpty()) {
                    Text("Caricamento...", color = Grey)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(state.models) { id ->
                            Text(
                                id,
                                color = if (id == state.model) Red else White,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        vm.selectModel(p, id)
                                        showPicker = false
                                    }
                                    .padding(vertical = 10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPicker = false }) {
                    Text("CHIUDI", color = White)
                }
            }
        )
    }
}

// ------------------------------------------------------------------ modello locale

@Composable
private fun LocalCard(vm: AiViewModel, state: ModelState, modifier: Modifier = Modifier) {
    val model by vm.model.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val loaded = state == ModelState.Loaded
    val scroll = rememberScrollState()
    Box(modifier = modifier) {
        Column(modifier = Modifier.verticalScroll(scroll)) {
            // Con il modello attivo l'elenco resta chiuso per lasciare spazio alla chat: si apre toccando.
            if (!loaded || expanded) ModelPicker(vm, model, state)
            LocalStatus(vm, model, state, onToggle = { expanded = !expanded })
        }
        // C'è altro più in basso (ad esempio il pulsante di download): lo si segnala.
        if (scroll.canScrollForward) {
            Text(
                "▼ scorri per vedere altro",
                color = Red,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 6.dp)
                    .background(Background.copy(alpha = 0.92f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    }
}

/** Elenco dei modelli locali: si tocca per scegliere. Bloccato mentre si carica o si risponde. */
@Composable
private fun ModelPicker(vm: AiViewModel, current: LocalModel, state: ModelState) {
    val busy by vm.busy.collectAsState()
    val locked = busy || state == ModelState.Loading || state is ModelState.Downloading
    val downloaded = remember(state, current) { ModelCatalog.all.map { vm.isDownloaded(it) } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(Panel, RoundedCornerShape(12.dp))
            .padding(vertical = 6.dp)
    ) {
        Text(
            "MODELLO",
            color = Grey,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
        )
        ModelCatalog.all.forEachIndexed { i, m ->
            val selected = m.id == current.id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !locked && !selected) { vm.selectLocalModel(m) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (selected) "●" else "○",
                    color = if (selected) Red else Grey,
                    modifier = Modifier.padding(end = 10.dp)
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        "${m.title} · ${m.name}",
                        color = if (selected) White else Grey,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        m.sizeLabel + " · " + if (downloaded[i]) "scaricato" else "da scaricare",
                        color = Grey,
                        fontSize = 11.sp
                    )
                }
            }
        }
        Text(
            current.about,
            color = Grey,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun LocalStatus(vm: AiViewModel, model: LocalModel, state: ModelState, onToggle: () -> Unit) {
    val cardModifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 4.dp)
        .background(Panel, RoundedCornerShape(12.dp))
        .padding(14.dp)

    when (state) {
        ModelState.Loaded -> {
            Text(
                "● ${model.name} attivo · offline · tocca per cambiare modello",
                color = Green,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle() }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }

        ModelState.Missing -> Column(cardModifier) {
            Text("ASSISTENTE AI LOCALE", color = Red, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "Serve scaricare il modello ${model.name} (${model.sizeLabel}). " +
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

// ------------------------------------------------------------------ messaggi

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
        if (msg.isError) {
            Text("✖ ${msg.text}", color = ErrorText, fontSize = 13.sp)
            return@Column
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
            val prose = TextGuard.plainProse(part).trim()
            if (prose.isNotEmpty()) result.add(false to prose)
        }
    }
    return result
}
