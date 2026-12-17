package com.nexus.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextGuardTest {

    @Test
    fun normalItalianTextIsLeftAlone() {
        val r = TextGuard.guard("Ciao! Come posso aiutarti oggi? Dimmi pure cosa ti serve.")
        assertFalse(r.stop)
        assertEquals("Ciao! Come posso aiutarti oggi? Dimmi pure cosa ti serve.", r.text)
    }

    @Test
    fun cutsAtTheFirstChineseCharacter() {
        val r = TextGuard.guard("Certo, ecco la risposta. 你好，我可以帮你")
        assertTrue(r.stop)
        assertEquals("Certo, ecco la risposta.", r.text)
    }

    @Test
    fun cutsWhenTheSameSentenceKeepsRepeating() {
        val line = "Sono felice di aiutarti con questo. "
        val r = TextGuard.guard("Ciao. " + line.repeat(4))
        assertTrue(r.stop)
        assertTrue(r.text.length < ("Ciao. " + line.repeat(4)).length)
        assertTrue(r.text.startsWith("Ciao. Sono felice"))
    }

    @Test
    fun shortCodeWithSimilarLinesIsNotCut() {
        val code = "```python\nprint(1)\nprint(2)\nprint(3)\n```"
        assertFalse(TextGuard.guard(code).stop)
    }

    @Test
    fun plainProseRemovesMarkdownSymbols() {
        val md = "### Titolo\n**Importante**: usa `print`.\n- primo\n* secondo"
        assertEquals("Titolo\nImportante: usa print.\n• primo\n• secondo", TextGuard.plainProse(md))
    }
}
