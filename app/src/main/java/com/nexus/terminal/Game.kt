package com.nexus.terminal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Logica del Snake, senza nulla di grafico (così si può provare con i test). */
class SnakeGame(val size: Int = 16, private val rnd: java.util.Random = java.util.Random()) {

    data class Pt(val x: Int, val y: Int)

    enum class Dir(val dx: Int, val dy: Int) { UP(0, -1), DOWN(0, 1), LEFT(-1, 0), RIGHT(1, 0) }

    /** Il serpente, con la testa per prima. */
    var snake: List<Pt> = emptyList()
        private set
    var food: Pt = Pt(0, 0)
        private set
    var dir: Dir = Dir.RIGHT
        private set
    var score: Int = 0
        private set
    var over: Boolean = false
        private set

    /** Vero dopo la prima mossa: serve a scegliere tra "VIA" e "CONTINUA". */
    var started: Boolean = false
        private set

    private var next: Dir = Dir.RIGHT

    init {
        reset()
    }

    fun reset() {
        val c = size / 2
        snake = listOf(Pt(c, c), Pt(c - 1, c), Pt(c - 2, c))
        dir = Dir.RIGHT
        next = Dir.RIGHT
        score = 0
        over = false
        started = false
        food = newFood()
    }

    /** Cambia direzione; il dietrofront immediato è ignorato. */
    fun turn(d: Dir) {
        if (d.dx + dir.dx == 0 && d.dy + dir.dy == 0) return
        next = d
    }

    fun step() {
        if (over) return
        started = true
        dir = next
        val head = snake.first()
        val to = Pt(head.x + dir.dx, head.y + dir.dy)
        val eat = to == food
        val body = if (eat) snake else snake.dropLast(1)
        if (to.x !in 0 until size || to.y !in 0 until size || to in body) {
            over = true
            return
        }
        snake = listOf(to) + body
        if (eat) {
            score++
            if (snake.size >= size * size) over = true else food = newFood()
        }
    }

    /** Solo per i test. */
    internal fun placeFood(p: Pt) {
        food = p
    }

    private fun newFood(): Pt {
        val free = ArrayList<Pt>()
        for (y in 0 until size) for (x in 0 until size) {
            val p = Pt(x, y)
            if (p !in snake) free.add(p)
        }
        return if (free.isEmpty()) Pt(0, 0) else free[rnd.nextInt(free.size)]
    }
}

/** Mini game: Snake. Si gira scorrendo il dito sul campo o con le frecce. */
@Composable
internal fun GamePage(game: SnakeGame) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var best by remember { mutableIntStateOf(Prefs.snakeBest(context)) }

    // Il gioco gira solo quando la pagina è aperta e in corso; uscendo va in pausa.
    LaunchedEffect(running) {
        while (running) {
            delay((170L - game.score * 4L).coerceAtLeast(80L))
            game.step()
            tick++
            if (game.over) {
                running = false
                if (game.score > best) {
                    best = game.score
                    Prefs.setSnakeBest(context, best)
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("SNAKE", color = Red, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(
                "PUNTI ${game.score}  ·  RECORD $best",
                color = White,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
        }
        Spacer(Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .background(Panel, RoundedCornerShape(6.dp))
        ) {
            val accent = Red
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        var acc = Offset.Zero
                        detectDragGestures(
                            onDragStart = { acc = Offset.Zero },
                            onDrag = { change, drag ->
                                change.consume()
                                acc += drag
                                if (abs(acc.x) > 28f || abs(acc.y) > 28f) {
                                    game.turn(
                                        if (abs(acc.x) > abs(acc.y)) {
                                            if (acc.x > 0) SnakeGame.Dir.RIGHT else SnakeGame.Dir.LEFT
                                        } else {
                                            if (acc.y > 0) SnakeGame.Dir.DOWN else SnakeGame.Dir.UP
                                        }
                                    )
                                    acc = Offset.Zero
                                }
                            }
                        )
                    }
            ) {
                tick // si ridisegna a ogni mossa
                val cell = size.width / game.size
                val gap = cell * 0.08f
                val corner = CornerRadius(cell * 0.2f)
                game.snake.forEachIndexed { i, p ->
                    drawRoundRect(
                        color = if (i == 0) accent else accent.copy(alpha = 0.65f),
                        topLeft = Offset(p.x * cell + gap, p.y * cell + gap),
                        size = Size(cell - 2 * gap, cell - 2 * gap),
                        cornerRadius = corner
                    )
                }
                drawRoundRect(
                    color = Color(0xFF55DD88),
                    topLeft = Offset(game.food.x * cell + cell * 0.2f, game.food.y * cell + cell * 0.2f),
                    size = Size(cell * 0.6f, cell * 0.6f),
                    cornerRadius = CornerRadius(cell * 0.3f)
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        val label = when {
            running -> "PAUSA"
            game.over -> "RIPROVA"
            game.started -> "CONTINUA"
            else -> "VIA"
        }
        Box(
            modifier = Modifier
                .background(Panel, RoundedCornerShape(6.dp))
                .clickable {
                    if (running) {
                        running = false
                    } else {
                        if (game.over) {
                            game.reset()
                            tick++
                        }
                        running = true
                    }
                }
                .padding(horizontal = 28.dp, vertical = 12.dp)
        ) {
            Text(label, color = Red, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.height(14.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ArrowKey("◀") { game.turn(SnakeGame.Dir.LEFT) }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ArrowKey("▲") { game.turn(SnakeGame.Dir.UP) }
                ArrowKey("▼") { game.turn(SnakeGame.Dir.DOWN) }
            }
            ArrowKey("▶") { game.turn(SnakeGame.Dir.RIGHT) }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "Scorri il dito sul campo o usa le frecce. Mangia i punti verdi, evita muri e coda.",
            color = Grey,
            fontSize = 11.sp
        )
    }
}

@Composable
private fun ArrowKey(symbol: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .background(Panel, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = White, fontSize = 18.sp)
    }
}
