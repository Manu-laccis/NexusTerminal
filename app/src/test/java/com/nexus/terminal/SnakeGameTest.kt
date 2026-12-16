package com.nexus.terminal

import com.nexus.terminal.SnakeGame.Dir
import com.nexus.terminal.SnakeGame.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class SnakeGameTest {

    private fun game() = SnakeGame(16, Random(1))

    @Test
    fun startsWithThreeCellsAndMovesRight() {
        val g = game()
        assertEquals(3, g.snake.size)
        val head = g.snake.first()
        g.placeFood(Pt(0, 0))
        g.step()
        assertEquals(Pt(head.x + 1, head.y), g.snake.first())
        assertEquals(3, g.snake.size)
        assertTrue(g.started)
    }

    @Test
    fun reverseTurnIsIgnored() {
        val g = game()
        g.placeFood(Pt(0, 0))
        val head = g.snake.first()
        g.turn(Dir.LEFT)
        g.step()
        assertEquals(Pt(head.x + 1, head.y), g.snake.first())
    }

    @Test
    fun eatingGrowsAndScores() {
        val g = game()
        val head = g.snake.first()
        g.placeFood(Pt(head.x + 1, head.y))
        g.step()
        assertEquals(4, g.snake.size)
        assertEquals(1, g.score)
        assertFalse(g.snake.contains(g.food))
    }

    @Test
    fun hittingTheWallEndsTheGame() {
        val g = game()
        g.placeFood(Pt(0, 0))
        repeat(7) { g.step() }
        assertFalse(g.over)
        g.step()
        assertTrue(g.over)
    }

    @Test
    fun hittingItselfEndsTheGame() {
        val g = game()
        repeat(2) {
            val h = g.snake.first()
            g.placeFood(Pt(h.x + 1, h.y))
            g.step()
        }
        assertEquals(5, g.snake.size)
        g.placeFood(Pt(0, 0))
        g.turn(Dir.DOWN)
        g.step()
        g.turn(Dir.LEFT)
        g.step()
        g.turn(Dir.UP)
        g.step()
        assertTrue(g.over)
    }

    @Test
    fun resetRestartsTheGame() {
        val g = game()
        repeat(10) { g.step() }
        assertTrue(g.over)
        g.reset()
        assertFalse(g.over)
        assertFalse(g.started)
        assertEquals(0, g.score)
        assertEquals(3, g.snake.size)
    }
}
