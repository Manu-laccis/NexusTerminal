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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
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
 * Pioggia di codice leggera nello sfondo: poche colonne, pochi fotogrammi al secondo.
 * Si ferma da sola quando l'app non è visibile.
 */
@Composable
internal fun CodeRain(
    modifier: Modifier = Modifier,
    color: Color = Red,
    strength: Float = 1f
) {
    val cell = with(LocalDensity.current) { 16.dp.toPx() }
    var frame by remember { mutableIntStateOf(0) }
    val maxCols = 48
    val heads = remember { FloatArray(maxCols) { (it * 37 % 23).toFloat() } }
    val speeds = remember { FloatArray(maxCols) { 0.18f + (it * 13 % 7) * 0.05f } }
    val paint = remember {
        android.graphics.Paint().apply {
            typeface = android.graphics.Typeface.MONOSPACE
            isAntiAlias = true
        }
    }

    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (now - last >= 70_000_000L) {
                last = now
                for (i in heads.indices) heads[i] += speeds[i]
                frame++
            }
        }
    }

    Canvas(modifier) {
        val f = frame
        val cols = (size.width / cell).toInt().coerceIn(1, maxCols)
        val rows = (size.height / cell).toInt() + 1
        val tail = 12
        paint.textSize = cell * 0.9f
        drawIntoCanvas { canvas ->
            for (col in 0 until cols) {
                val headRow = heads[col].toInt() % (rows + tail)
                for (t in 0 until tail) {
                    val row = headRow - t
                    if (row < 0 || row >= rows) continue
                    val fade = 1f - t / tail.toFloat()
                    val alpha = ((if (t == 0) 0.40f else 0.20f) * strength * fade).coerceIn(0f, 1f)
                    paint.color = color.copy(alpha = alpha).toArgb()
                    val g = GLYPHS[(col * 7 + row * 13 + f / 4) % GLYPHS.size]
                    canvas.nativeCanvas.drawText(g, col * cell, (row + 1) * cell, paint)
                }
            }
        }
    }
}

/** Verde classico della pioggia "Matrix" della schermata di benvenuto. */
private val MatrixGreen = Color(0xFF00FF66)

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
        kotlinx.coroutines.delay(500)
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
