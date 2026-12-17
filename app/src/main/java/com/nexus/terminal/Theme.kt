package com.nexus.terminal

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.withFrameNanos

/** Aspetto dell'app: colore principale e animazioni. Si cambia dalle Impostazioni. */
internal object Look {
    class Option(val label: String, val color: Color)

    val options = listOf(
        Option("ROSSO", Color(0xFFFF3030)),
        Option("VERDE", Color(0xFF39FF7A)),
        Option("CIANO", Color(0xFF22D3EE)),
        Option("VIOLA", Color(0xFFB57BFF)),
        Option("AMBRA", Color(0xFFFFB020))
    )

    var accentIndex by mutableStateOf(0)
        private set

    /** Animazioni (schermata di avvio, pioggia di codice, cursore): attive di base. */
    var animations by mutableStateOf(true)
        private set

    val accent: Color get() = options[accentIndex.coerceIn(0, options.lastIndex)].color

    fun load(context: Context) {
        accentIndex = Prefs.accent(context).coerceIn(0, options.lastIndex)
        animations = Prefs.animations(context)
    }

    fun selectAccent(context: Context, index: Int) {
        accentIndex = index.coerceIn(0, options.lastIndex)
        Prefs.setAccent(context, accentIndex)
    }

    fun setAnimations(context: Context, value: Boolean) {
        animations = value
        Prefs.setAnimations(context, value)
    }
}

/** Vale vero e falso a turno: serve al cursore lampeggiante. Fermo (sempre vero) se disattivato. */
@Composable
internal fun rememberBlink(enabled: Boolean): Boolean {
    var on by remember { mutableStateOf(true) }
    LaunchedEffect(enabled) {
        on = true
        while (enabled) {
            kotlinx.coroutines.delay(500)
            on = !on
        }
    }
    return on
}

private val GLYPHS = "01<>{}/;=+*#$%&?ﾊﾐﾋｰｳｼﾅﾓﾆｻﾜﾂｵﾘｱ".map { it.toString() }.toTypedArray()

/**
 * Pioggia di codice: le scie scendono in modo continuo (non a scatti), con la testa più luminosa
 * e la coda che sfuma. Il movimento segue il tempo reale, quindi resta fluido anche se qualche
 * fotogramma salta. Disegna al massimo 30 volte al secondo per non pesare sui telefoni vecchi e
 * si ferma da sola quando l'app non è visibile.
 */
@Composable
internal fun CodeRain(
    modifier: Modifier = Modifier,
    color: Color = Red,
    strength: Float = 1f
) {
    val cell = with(LocalDensity.current) { 16.dp.toPx() }
    var nowNanos by remember { mutableLongStateOf(0L) }
    val maxCols = 48
    val tail = 14
    // Posizione (in righe) della testa di ogni colonna e velocità in righe al secondo.
    val heads = remember { FloatArray(maxCols) { (it * 37 % 29).toFloat() } }
    val speeds = remember { FloatArray(maxCols) { 6f + (it * 13 % 7) * 1.3f } }
    val paint = remember {
        android.graphics.Paint().apply {
            typeface = android.graphics.Typeface.MONOSPACE
            isAntiAlias = true
        }
    }
    val headColor = remember(color) { lerp(color, Color.White, 0.55f) }

    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (last == 0L) last = now
            val elapsed = now - last
            if (elapsed >= 33_000_000L) {
                // Dopo una pausa il tempo trascorso può essere lungo: si limita per non far saltare le scie.
                val dt = minOf(elapsed, 100_000_000L) / 1_000_000_000f
                last = now
                for (i in heads.indices) heads[i] += speeds[i] * dt
                nowNanos = now
            }
        }
    }

    Canvas(modifier) {
        val t0 = nowNanos
        val ms = t0 / 1_000_000L
        val cols = (size.width / cell).toInt().coerceIn(1, maxCols)
        val rows = (size.height / cell).toInt() + 1
        paint.textSize = cell * 0.9f
        drawIntoCanvas { canvas ->
            for (col in 0 until cols) {
                val period = (rows + tail + (col * 5 % 9)).toFloat()
                val head = heads[col] % period
                val headRow = kotlin.math.floor(head).toInt()
                for (t in 0 until tail) {
                    val rowPos = head - t
                    if (rowPos < -1f || rowPos > rows) continue
                    val row = headRow - t
                    val fade = 1f - t / tail.toFloat()
                    val isHead = t == 0
                    val alpha = (if (isHead) 0.5f else 0.24f * fade * fade) * strength
                    paint.color = (if (isHead) headColor else color)
                        .copy(alpha = alpha.coerceIn(0f, 1f)).toArgb()
                    // La testa cambia lettera in fretta, la coda lentamente: effetto "codice che scorre".
                    val change = if (isHead) ms / 90 else ms / 700
                    val g = GLYPHS[Math.floorMod(col * 7 + row * 13 + change.toInt(), GLYPHS.size)]
                    canvas.nativeCanvas.drawText(g, col * cell, (rowPos.toFloat() + 1f) * cell, paint)
                }
            }
        }
    }
}

/** Verde classico della pioggia "Matrix" della schermata di benvenuto. */
private val MatrixGreen = Color(0xFF00FF66)

/** Durata minima della schermata di benvenuto, in millisecondi. */
private const val BOOT_MIN_MS = 5000L

/** Schermata di benvenuto: pioggia di codice Matrix, logo NEXUS e righe da terminale. Un tocco la salta. */
@Composable
internal fun BootScreen(version: String, onDone: () -> Unit) {
    val lines = remember {
        listOf(
            "> avvio del sistema...",
            "> controllo rete ............ OK",
            "> moduli di codice .......... OK",
            "> assistente AI ............. OK",
            "> benvenuto"
        )
    }
    var logo by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(listOf<String>()) }
    var typing by remember { mutableStateOf("") }
    val blink = rememberBlink(true)

    LaunchedEffect(Unit) {
        val start = System.currentTimeMillis()
        for (ch in "NEXUS") {
            logo += ch
            kotlinx.coroutines.delay(110)
        }
        kotlinx.coroutines.delay(250)
        for (line in lines) {
            typing = ""
            for (ch in line) {
                typing += ch
                kotlinx.coroutines.delay(12)
            }
            shown = shown + line
            typing = ""
            kotlinx.coroutines.delay(90)
        }
        // La schermata resta almeno 5 secondi (un tocco la salta comunque).
        val left = BOOT_MIN_MS - (System.currentTimeMillis() - start)
        kotlinx.coroutines.delay(maxOf(500L, left))
        onDone()
    }

    MaterialTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Background)
                .pointerInput(Unit) { detectTapGestures { onDone() } }
        ) {
            CodeRain(Modifier.fillMaxSize(), color = MatrixGreen, strength = 2.2f)

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Background.copy(alpha = 0.72f))
                    .padding(horizontal = 28.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    logo + if (blink && shown.isEmpty() && typing.isEmpty()) "█" else "",
                    color = Red,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 44.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 6.sp
                )
                Text(
                    "COMMAND CENTER · v$version",
                    color = Grey,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(10.dp))
                shown.forEach { line ->
                    Text(
                        line,
                        color = White,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp
                    )
                }
                if (logo.length == 5) {
                    Text(
                        typing + if (blink) "█" else " ",
                        color = MatrixGreen,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp
                    )
                }
            }

            Text(
                "tocca per saltare",
                color = Grey,
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp)
            )
        }
    }
}

/** Fila di cerchi colorati per scegliere il colore principale. */
@Composable
internal fun AccentPicker(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Look.options.forEachIndexed { i, option ->
            val isSelected = i == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { onSelect(i) }
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(option.color, CircleShape)
                        .then(
                            if (isSelected) Modifier.border(3.dp, White, CircleShape) else Modifier
                        )
                )
                Text(
                    option.label,
                    color = if (isSelected) White else Grey,
                    fontSize = 9.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}
