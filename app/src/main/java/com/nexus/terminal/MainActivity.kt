package com.nexus.terminal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel

internal val Background = Color(0xFF080808)
internal val Panel = Color(0xFF151515)
internal val Red = Color(0xFFFF3030)
internal val White = Color(0xFFEAEAEA)
internal val Grey = Color(0xFF888888)

private enum class Page(val label: String) {
    HOME("Home"),
    CODE("Code"),
    SEARCH("Search"),
    ALERTS("Alerts"),
    SETTINGS("Settings")
}

private data class Notice(
    val title: String,
    val message: String,
    val read: Boolean = false
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK

        setContent {
            NexusApp()
        }
    }
}

@Composable
private fun NexusApp() {
    var page by remember { mutableStateOf(Page.HOME) }
    val aiViewModel: AiViewModel = viewModel()

    var notices by remember {
        mutableStateOf(
            listOf(
                Notice("Sistema avviato", "NEXUS è operativo."),
                Notice("Connessione", "Interfaccia locale pronta."),
                Notice("Benvenuto", "Centro comandi inizializzato.")
            )
        )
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
                            Page.SETTINGS -> Icons.Default.Settings
                        }

                        NavigationBarItem(
                            selected = page == item,
                            onClick = { page = item },
                            icon = {
                                Icon(
                                    icon,
                                    contentDescription = item.label
                                )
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
                    .background(Background)
            ) {
                Header()

                when (page) {
                    Page.HOME -> Dashboard(
                        onNavigate = { page = it }
                    )

                    Page.CODE -> CodeRoomPage(aiViewModel)

                    Page.SEARCH -> SearchPage()

                    Page.ALERTS -> AlertsPage(
                        notices = notices,
                        onReadAll = {
                            notices = notices.map {
                                it.copy(read = true)
                            }
                        }
                    )

                    Page.SETTINGS -> SettingsPage()
                }
            }
        }
    }
}

@Composable
private fun Header() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Panel)
            .padding(18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                "NEXUS",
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
            "● ONLINE",
            color = Color(0xFF55DD88),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun Dashboard(onNavigate: (Page) -> Unit) {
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
                StatCard("STATUS", "ONLINE", Modifier.weight(1f))
                StatCard("VERSION", "1.3", Modifier.weight(1f))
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
                "Cerca all'interno di NEXUS",
                Icons.Default.Search
            ) { onNavigate(Page.SEARCH) }
        }

        item {
            QuickCard(
                "Notifiche",
                "Visualizza gli avvisi del sistema",
                Icons.Default.Notifications
            ) { onNavigate(Page.ALERTS) }
        }

        item {
            QuickCard(
                "Impostazioni",
                "Configura l'interfaccia",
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
            fontSize = 20.sp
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

@Composable
private fun SearchPage() {
    var query by remember { mutableStateOf("") }

    val options = listOf(
        "Dashboard",
        "Notifiche",
        "Impostazioni",
        "Sistema",
        "NEXUS Terminal"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp)
    ) {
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
            textStyle = androidx.compose.ui.text.TextStyle(
                color = White,
                fontSize = 16.sp
            ),
            decorationBox = { inner ->
                Box {
                    if (query.isEmpty()) {
                        Text("Cerca...", color = Grey)
                    }
                    inner()
                }
            }
        )

        Spacer(Modifier.height(20.dp))

        options.filter {
            it.contains(query, ignoreCase = true)
        }.forEach {
            Text(
                "›  $it",
                color = White,
                modifier = Modifier.padding(vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun AlertsPage(
    notices: List<Notice>,
    onReadAll: () -> Unit
) {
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
                modifier = Modifier.clickable { onReadAll() }
            )
        }

        Spacer(Modifier.height(18.dp))

        notices.forEach { notice ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .background(Panel, RoundedCornerShape(10.dp))
                    .padding(15.dp)
            ) {
                Text(
                    notice.title,
                    color = if (notice.read) Grey else Red,
                    fontWeight = FontWeight.Bold
                )
                Text(notice.message, color = White, fontSize = 13.sp)
                Text(
                    if (notice.read) "LETTA" else "NUOVA",
                    color = Grey,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun SettingsPage() {
    var sound by remember { mutableStateOf(true) }
    var vibration by remember { mutableStateOf(false) }
    var darkMode by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp)
    ) {
        Text("SETTINGS", color = Red, fontSize = 21.sp)
        Spacer(Modifier.height(18.dp))

        SettingRow("Suoni", sound) { sound = it }
        SettingRow("Vibrazione", vibration) { vibration = it }
        SettingRow("Dark mode", darkMode) { darkMode = it }

        Spacer(Modifier.height(24.dp))

        Text("NEXUS TERMINAL", color = White)
        Text("Versione 1.3.0", color = Grey, fontSize = 12.sp)
        Text(
            "Le preferenze sono temporanee in questa versione.",
            color = Grey,
            fontSize = 11.sp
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
        Text(title, color = White)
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
