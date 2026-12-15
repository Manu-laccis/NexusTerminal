package com.nexus.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val FieldBg = Color(0xFF0D0D0D)
private val ChipSelected = Color(0xFF2A1212)

private data class Preset(val name: String, val url: String)

private val presets = listOf(
    Preset("Groq", "https://api.groq.com/openai/v1"),
    Preset("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai"),
    Preset("OpenRouter", "https://openrouter.ai/api/v1"),
    Preset("OpenAI", "https://api.openai.com/v1")
)

private const val MAX_MODELS_SHOWN = 30

/** Selettore Online / Locale dell'assistente AI. */
@Composable
fun AiModeChips(mode: AiMode, onSelect: (AiMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(AiMode.ONLINE to "ONLINE", AiMode.LOCAL to "LOCALE (offline)").forEach { (m, label) ->
            val selected = m == mode
            Text(
                label,
                color = if (selected) Red else Grey,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(if (selected) ChipSelected else Panel, RoundedCornerShape(16.dp))
                    .clickable { onSelect(m) }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun ConfigField(
    label: String,
    value: String,
    secret: Boolean,
    hint: String,
    onChange: (String) -> Unit
) {
    Text(label, color = Grey, fontSize = 11.sp)
    Spacer(Modifier.height(4.dp))
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false
        ),
        textStyle = TextStyle(
            color = White,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp
        ),
        cursorBrush = SolidColor(Red),
        modifier = Modifier
            .fillMaxWidth()
            .background(FieldBg, RoundedCornerShape(8.dp))
            .padding(12.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(hint, color = Grey, fontSize = 13.sp)
                inner()
            }
        }
    )
    Spacer(Modifier.height(12.dp))
}

/** Impostazioni del servizio online: indirizzo, chiave e modello. */
@Composable
fun AiConfigDialog(onDismiss: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var url by remember { mutableStateOf(Prefs.cloudUrl(context)) }
    var key by remember { mutableStateOf(Prefs.cloudKey(context)) }
    var model by remember { mutableStateOf(Prefs.cloudModel(context)) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    val complete = CloudConfig(url.trim(), key.trim(), model.trim()).isComplete()

    fun loadModels() {
        val base = url.trim()
        val apiKey = key.trim()
        if (!base.startsWith("https://")) {
            status = "L'indirizzo deve iniziare con https://"
            return
        }
        if (apiKey.isEmpty()) {
            status = "Inserisci prima la chiave API."
            return
        }
        loading = true
        status = "Controllo in corso..."
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { CloudAi.listModels(base, apiKey) }
                models = found.take(MAX_MODELS_SHOWN)
                status = if (found.isEmpty()) {
                    "Chiave valida, ma il servizio non ha elencato modelli. Scrivi il nome a mano."
                } else {
                    "Chiave valida. Tocca un modello per sceglierlo."
                }
            } catch (e: Exception) {
                models = emptyList()
                status = "Non riesco a collegarmi: ${e.message ?: "errore di rete"}"
            } finally {
                loading = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text("Assistente AI online", color = White) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Scegli un servizio compatibile OpenAI e inserisci la tua chiave API. " +
                        "Le richieste partono dal telefono verso il servizio che scegli.",
                    color = Grey,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.forEach { preset ->
                        Text(
                            preset.name,
                            color = if (url.trim().trimEnd('/') == preset.url) Red else White,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .background(FieldBg, RoundedCornerShape(14.dp))
                                .clickable {
                                    url = preset.url
                                    models = emptyList()
                                    status = null
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                ConfigField("INDIRIZZO", url, false, "https://...") { url = it }
                ConfigField("CHIAVE API", key, true, "incolla la chiave") { key = it }
                ConfigField("MODELLO", model, false, "nome del modello") { model = it }

                Text(
                    if (loading) "CONTROLLO..." else "CONTROLLA CHIAVE ED ELENCA I MODELLI",
                    color = if (loading) Grey else Red,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable(enabled = !loading) { loadModels() }
                        .padding(vertical = 6.dp)
                )

                status?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = Grey, fontSize = 12.sp)
                }

                models.forEach { id ->
                    Text(
                        "›  $id",
                        color = if (id == model) Red else White,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { model = id }
                            .padding(vertical = 7.dp)
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "La chiave resta salvata solo su questo telefono. Alcuni servizi hanno " +
                        "un piano gratuito, altri sono a pagamento: controlla le condizioni del servizio scelto.",
                    color = Grey,
                    fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = complete,
                onClick = {
                    Prefs.saveCloud(context, url, key, model)
                    NoticeCenter.post(
                        "Assistente AI online",
                        "Servizio configurato, modello ${model.trim()}."
                    )
                    onSaved()
                }
            ) { Text("SALVA", color = if (complete) Red else Grey) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ANNULLA", color = White) }
        }
    )
}
