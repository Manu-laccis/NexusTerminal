package com.nexus.terminal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel

internal val Background = Color(0xFF080808)
internal val Panel = Color(0xFF151515)
/** Colore principale: cambia con la scelta nelle Impostazioni. */
internal val Red: Color get() = Look.accent

/** Rosso fisso per gli stati di errore (non cambia con il colore scelto). */
private val AlertRed = Color(0xFFFF3030)
internal val White = Color(0xFFEAEAEA)
internal val Grey = Color(0xFF888888)
private val OnlineGreen = Color(0xFF55DD88)

private enum class Page(val label: String) {
    HOME("Home"),
    CODE("Code"),
    SEARCH("Search"),
    ALERTS("Alerts"),
    GAME("Game"),
    SETTINGS("Settings")
}

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Il permesso per le notifiche si chiede solo quando parte un download (Android 13+).
        NotificationAccess.request = {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK

        Look.load(this)

        setContent {
            NexusRoot()
        }
    }

    override fun onDestroy() {
        NotificationAccess.request = null
        super.onDestroy()
    }
}

// ------------------------------------------------------------------ rete e versione

private fun isOnline(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/** Stato reale della connessione: si aggiorna da solo quando la rete cambia. */
@Composable
private fun rememberOnline(): Boolean {
    val context = LocalContext.current
    var online by remember { mutableStateOf(isOnline(context)) }

    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                online = true
            }

            override fun onLost(network: Network) {
                online = false
            }
        }
        try {
            cm?.registerDefaultNetworkCallback(callback)
        } catch (_: Exception) {
        }
        onDispose {
            try {
                cm?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
    }
    return online
}

private fun appVersion(context: Context): String = try {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
} catch (_: Exception) {
    "?"
}

private fun aiLabel(
    provider: Provider,
    cloud: Map<Provider, CloudState>,
    state: ModelState
): String = when (provider) {
    Provider.LOCAL -> "LOCALE · " + modelLabel(state)
    else -> provider.label +
        if (cloud[provider] is CloudState.Connected) " · CONNESSO" else " · NON CONNESSO"
}

private fun modelLabel(state: ModelState): String = when (state) {
    ModelState.Missing -> "NON SCARICATO"
    is ModelState.Downloading -> "DOWNLOAD..."
    ModelState.Ready -> "PRONTO"
    ModelState.Loading -> "CARICAMENTO..."
    ModelState.Loaded -> "ATTIVO"
    is ModelState.Failed -> "ERRORE"
}

// ------------------------------------------------------------------ app

/** App con sopra la schermata d'avvio (solo se le animazioni sono attive). */
@Composable
private fun NexusRoot() {
    val context = LocalContext.current
    var boot by rememberSaveable { mutableStateOf(Look.animations) }
    Box(Modifier.fillMaxSize().background(Background)) {
        NexusApp()
        if (boot) BootScreen(appVersion(context)) { boot = false }
    }
}

@Composable
private fun NexusApp() {
    var page by remember { mutableStateOf(Page.HOME) }
    var openRequest by remember { mutableStateOf<String?>(null) }
    val aiViewModel: AiViewModel = viewModel()
    // Il Snake sta qui, così uscendo dalla pagina la partita resta in pausa e non si perde.
    val snakeGame = remember { SnakeGame() }

    val notices by NoticeCenter.items.collectAsState()
    val aiState by aiViewModel.modelState.collectAsState()
    val aiProvider by aiViewModel.provider.collectAsState()
    val aiCloud by aiViewModel.cloud.collectAsState()
    val online = rememberOnline()
    val unread = notices.count { !it.read }

    // Aprendo la schermata Notifiche il numeretto si azzera (anche per quelle arrivate mentre è aperta).
    LaunchedEffect(page, notices) {
        if (page == Page.ALERTS && notices.any { !it.read }) NoticeCenter.markAllRead()
    }

    MaterialTheme {
        Scaffold(
            containerColor = Background,
            bottomBar = {
                NavigationBar(containerColor = Panel) {
                    Page.entries.forEach { item ->
                        val icon = when (item) {
                            Page.HOME -> Icons.Default.Home
                            Page.CODE -> Icons.Default.Build
                            Page.SEARCH -> Icons.Default.Search
                            Page.ALERTS -> Icons.Default.Notifications
                            Page.GAME -> Icons.Default.PlayArrow
                            Page.SETTINGS -> Icons.Default.Settings
                        }

                        NavigationBarItem(
                            selected = page == item,
                            onClick = { page = item },
                            icon = {
                                if (item == Page.ALERTS && unread > 0) {
                                    BadgedBox(badge = { Badge { Text(unread.toString()) } }) {
                                        Icon(icon, contentDescription = item.label)
                                    }
                                } else {
                                    Icon(icon, contentDescription = item.label)
                                }
                            },
                            label = { Text(item.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Red,
                                selectedTextColor = Red,
                                unselectedIconColor = Grey,
                                unselectedTextColor = Grey,
                                indicatorColor = Background
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    // Dice ai figli che lo spazio della barra in basso è già occupato: così
                    // imePadding() toglie la tastiera una volta sola e non lascia un vuoto nero.
                    .consumeWindowInsets(padding)
                    .background(Background)
            ) {
                Header(online)

                when (page) {
                    Page.HOME -> Box(Modifier.fillMaxSize()) {
                        if (Look.animations) CodeRain(Modifier.fillMaxSize())
                        Dashboard(
                            online = online,
                            aiLabel = aiLabel(aiProvider, aiCloud, aiState),
                            unread = unread,
                            onNavigate = { page = it }
                        )
                    }

                    Page.CODE -> CodeRoomPage(
                        vm = aiViewModel,
                        openRequest = openRequest,
                        onOpenHandled = { openRequest = null }
                    )

                    Page.SEARCH -> SearchPage(
                        onOpenFile = {
                            openRequest = it
                            page = Page.CODE
                        },
                        onNavigate = { page = it }
                    )

                    Page.ALERTS -> AlertsPage(
                        notices = notices,
                        onReadAll = { NoticeCenter.markAllRead() }
                    )

                    Page.GAME -> GamePage(snakeGame)

                    Page.SETTINGS -> SettingsPage(aiViewModel, aiState)
                }
            }
        }
    }
}

@Composable
private fun Header(online: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Panel)
            .padding(18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            val cursorOn = rememberBlink(Look.animations)
            Text(
                "NEXUS" + if (Look.animations) (if (cursorOn) "_" else " ") else "",
                color = Red,
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "COMMAND CENTER",
                color = Grey,
                fontSize = 10.sp
            )
        }

        Text(
            if (online) "● ONLINE" else "● OFFLINE",
            color = if (online) OnlineGreen else AlertRed,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun Dashboard(
    online: Boolean,
    aiLabel: String,
    unread: Int,
    onNavigate: (Page) -> Unit
) {
    val context = LocalContext.current
    val fileCount = remember { CodeStore.list(context).size }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                "DASHBOARD",
                color = White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Pannello di controllo principale",
                color = Grey,
                fontSize = 12.sp
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("RETE", if (online) "ONLINE" else "OFFLINE", Modifier.weight(1f))
                StatCard("VERSIONE", appVersion(context), Modifier.weight(1f))
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("ASSISTENTE AI", aiLabel, Modifier.weight(1f))
                StatCard("FILE DI CODICE", fileCount.toString(), Modifier.weight(1f))
            }
        }

        item {
            Text(
                "QUICK ACCESS",
                color = Red,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            QuickCard(
                "Code Room",
                "Editor di codice con assistente AI offline",
                Icons.Default.Build
            ) { onNavigate(Page.CODE) }
        }

        item {
            QuickCard(
                "Ricerca",
                "Cerca nei tuoi file di codice",
                Icons.Default.Search
            ) { onNavigate(Page.SEARCH) }
        }

        item {
            QuickCard(
                "Notifiche",
                if (unread > 0) "$unread nuove" else "Nessuna nuova notifica",
                Icons.Default.Notifications
            ) { onNavigate(Page.ALERTS) }
        }

        item {
            QuickCard(
                "Impostazioni",
                "Assistente AI e anteprima HTML",
                Icons.Default.Settings
            ) { onNavigate(Page.SETTINGS) }
        }

        item {
            Text(
                "NEXUS SYSTEM // READY",
                color = Grey,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 12.dp)
            )
        }
    }
}

@Composable
private fun StatCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(Panel, RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        Text(title, color = Grey, fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            value,
            color = Red,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp
        )
    }
}

@Composable
private fun QuickCard(
    title: String,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Panel, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(17.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = Red)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, color = White, fontWeight = FontWeight.Bold)
            Text(description, color = Grey, fontSize = 12.sp)
        }
        Spacer(Modifier.weight(1f))
        Icon(Icons.Default.KeyboardArrowRight, null, tint = Grey)
    }
}

// ------------------------------------------------------------------ ricerca

private data class SearchHit(val file: String, val detail: String)

private data class Section(val page: Page, val title: String, val description: String)

private val sections = listOf(
    Section(Page.HOME, "Dashboard", "Stato di rete, assistente AI e file"),
    Section(Page.CODE, "Code Room", "Editor di codice con assistente AI offline"),
    Section(Page.ALERTS, "Notifiche", "Eventi dell'app: modello, errori di esecuzione"),
    Section(Page.SETTINGS, "Impostazioni", "Anteprima HTML e assistente AI")
)

private fun searchFiles(context: Context, files: List<String>, q: String): List<SearchHit> {
    val found = ArrayList<SearchHit>()
    for (name in files) {
        if (name.contains(q, ignoreCase = true)) {
            found.add(SearchHit(name, "nome del file"))
        }
        var shown = 0
        for ((index, line) in CodeStore.read(context, name).lines().withIndex()) {
            if (line.contains(q, ignoreCase = true)) {
                found.add(SearchHit(name, "riga ${index + 1}: ${line.trim().take(80)}"))
                shown++
                if (shown >= 3) break
            }
        }
        if (found.size >= 40) break
    }
    return found
}

@Composable
private fun SearchPage(
    onOpenFile: (String) -> Unit,
    onNavigate: (Page) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val files = remember { CodeStore.list(context) }
    val q = query.trim()

    val hits = remember(q) {
        if (q.length < 2) emptyList<SearchHit>() else searchFiles(context, files, q)
    }
    val matchedSections = remember(q) {
        if (q.isEmpty()) {
            emptyList<Section>()
        } else {
            sections.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.description.contains(q, ignoreCase = true)
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp)
    ) {
        item {
            Text("SEARCH", color = Red, fontSize = 21.sp)
            Spacer(Modifier.height(16.dp))

            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Panel, RoundedCornerShape(10.dp))
                    .padding(16.dp),
                textStyle = TextStyle(
                    color = White,
                    fontSize = 16.sp
                ),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) {
                            Text("Cerca nei file e nelle sezioni...", color = Grey)
                        }
                        inner()
                    }
                }
            )
            Spacer(Modifier.height(20.dp))
        }

        if (q.isEmpty()) {
            item {
                Text("I TUOI FILE", color = Grey, fontSize = 11.sp)
            }
            items(files) { name ->
                Text(
                    "›  $name",
                    color = White,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenFile(name) }
                        .padding(vertical = 10.dp)
                )
            }
        } else {
            if (matchedSections.isNotEmpty()) {
                item {
                    Text("SEZIONI", color = Grey, fontSize = 11.sp)
                }
                items(matchedSections) { section ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onNavigate(section.page) }
                            .padding(vertical = 10.dp)
                    ) {
                        Text("›  ${section.title}", color = White)
                        Text(section.description, color = Grey, fontSize = 11.sp)
                    }
                }
            }

            if (q.length >= 2) {
                item {
                    Spacer(Modifier.height(10.dp))
                    Text("FILE", color = Grey, fontSize = 11.sp)
                }
                if (hits.isEmpty()) {
                    item {
                        Text(
                            "Nessun risultato nei file.",
                            color = Grey,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 10.dp)
                        )
                    }
                }
                items(hits) { hit ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenFile(hit.file) }
                            .padding(vertical = 10.dp)
                    ) {
                        Text("›  ${hit.file}", color = White)
                        Text(hit.detail, color = Grey, fontSize = 11.sp)
                    }
                }
            } else {
                item {
                    Text(
                        "Scrivi almeno 2 lettere per cercare nei file.",
                        color = Grey,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ notifiche

@Composable
private fun AlertsPage(
    notices: List<Notice>,
    onReadAll: () -> Unit
) {
    // Quali notifiche erano nuove all'apertura: restano evidenziate in questa visita,
    // mentre il numeretto sulla barra si azzera subito.
    val newIds = remember { notices.filter { !it.read }.map { it.id }.toSet() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("NOTIFICATIONS", color = Red, fontSize = 20.sp)
            Text(
                "LEGGI TUTTO",
                color = White,
                fontSize = 10.sp,
                modifier = Modifier
                    .clickable { onReadAll() }
                    .padding(6.dp)
            )
        }

        Spacer(Modifier.height(18.dp))

        if (notices.isEmpty()) {
            Text("Nessuna notifica.", color = Grey, fontSize = 13.sp)
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(notices, key = { it.id }) { notice ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Panel, RoundedCornerShape(10.dp))
                        .padding(15.dp)
                ) {
                    Text(
                        notice.title,
                        color = if (notice.id in newIds) Red else Grey,
                        fontWeight = FontWeight.Bold
                    )
                    Text(notice.message, color = White, fontSize = 13.sp)
                    Text(
                        (if (notice.id in newIds) "NUOVA" else "LETTA") + " · " + notice.time,
                        color = Grey,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ impostazioni

@Composable
private fun SettingsPage(vm: AiViewModel, aiState: ModelState) {
    val context = LocalContext.current
    val aiProvider by vm.provider.collectAsState()
    var blockNet by remember { mutableStateOf(Prefs.blockNet(context)) }
    var showConsole by remember { mutableStateOf(Prefs.showConsole(context)) }
    val currentModel by vm.model.collectAsState()
    var deleteTarget by remember { mutableStateOf<LocalModel?>(null) }

    // Il modello in uso si elimina solo quando non sta caricando o scaricando.
    val currentIdle = aiState == ModelState.Ready ||
        aiState == ModelState.Loaded ||
        aiState is ModelState.Failed

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
    ) {
        Text("SETTINGS", color = Red, fontSize = 21.sp)
        Spacer(Modifier.height(18.dp))

        Text("ASPETTO", color = Grey, fontSize = 11.sp)
        AccentPicker(Look.accentIndex) { Look.selectAccent(context, it) }
        SettingRow("Animazioni (avvio e pioggia di codice)", Look.animations) {
            Look.setAnimations(context, it)
        }

        Spacer(Modifier.height(20.dp))

        Text("ASSISTENTE AI", color = Grey, fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Text("Servizio attivo: ${aiProvider.title}", color = White, fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            "Groq e Claude si collegano dal Code Room, scheda Assistente, con la tua chiave API. " +
                "Il costo dell'uso è a carico del tuo account sul servizio scelto.",
            color = Grey,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(10.dp))
        Text("Modelli locali (si scelgono nell'Assistente):", color = Grey, fontSize = 12.sp)
        ModelCatalog.all.forEach { m ->
            val here = vm.isDownloaded(m)
            val isCurrent = m.id == currentModel.id
            val status = when {
                isCurrent -> modelLabel(aiState)
                here -> "SCARICATO"
                else -> "NON SCARICATO"
            }
            Text(
                "${m.title} · ${m.name} · $status",
                color = White,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
            if (here && (!isCurrent || currentIdle)) {
                Text(
                    "ELIMINA (libera ${m.sizeLabel})",
                    color = Red,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { deleteTarget = m }
                        .padding(vertical = 8.dp)
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        Text("ANTEPRIMA HTML", color = Grey, fontSize = 11.sp)
        SettingRow("Blocca la rete nell'anteprima", blockNet) {
            blockNet = it
            Prefs.setBlockNet(context, it)
        }
        SettingRow("Mostra la console", showConsole) {
            showConsole = it
            Prefs.setShowConsole(context, it)
        }

        Spacer(Modifier.height(24.dp))

        Text("NEXUS TERMINAL", color = White)
        Text("Versione ${appVersion(context)}", color = Grey, fontSize = 12.sp)
        Text(
            "Le impostazioni sono salvate sul telefono.",
            color = Grey,
            fontSize = 11.sp
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = Panel,
            title = { Text("Eliminare ${target.name}?", color = White) },
            text = {
                Text(
                    "L'assistente non potrà usare questo modello finché non lo scarichi di nuovo.",
                    color = Grey
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteModel(target)
                    NoticeCenter.post("Modello eliminato", "${target.name}: spazio liberato sul telefono.")
                    deleteTarget = null
                }) { Text("ELIMINA", color = Red) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("ANNULLA", color = White)
                }
            }
        )
    }
}

@Composable
private fun SettingRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title,
            color = White,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Red,
                checkedTrackColor = Red.copy(alpha = 0.3f)
            )
        )
    }
}
