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
    fun repeatedClosingTagsInHtmlAreNotCut() {
        val html = "Ecco la pagina:\n```html\n<div>\n  <div>\n    <div>\n      <p>Ciao a tutti</p>\n" +
            "    </div>\n  </div>\n</div>\n<div>\n  <div>\n    <div>\n      <p>Ciao a tutti</p>\n" +
            "    </div>\n  </div>\n</div>\n<div>\n  <div>\n    <div>\n      <p>Ciao a tutti</p>\n" +
            "    </div>\n  </div>\n</div>"
        assertTrue(html.length > 200)
        assertFalse(TextGuard.guard(html).stop)
    }

    @Test
    fun longSimilarCodeLinesAreNotCut() {
        val line = "    risultato = calcola_somma_dei_numeri(primo_numero, secondo_numero)  # somma\n"
        val code = "Ecco:\n```python\ndef f(primo_numero, secondo_numero):\n" + line.repeat(4)
        assertTrue(code.length > 80)
        assertFalse(TextGuard.guard(code).stop)
    }

    @Test
    fun sameLineRepeatedManyTimesInCodeIsCut() {
        val code = "Ecco:\n```python\nprint(1)\n" + "x = x + 1\n".repeat(10) + "x = x"
        val r = TextGuard.guard(code)
        assertTrue(r.stop)
        assertTrue(r.text.startsWith("Ecco:\n```python\nprint(1)\nx = x + 1"))
        assertTrue(r.text.length < code.length)
    }

    @Test
    fun finishedCodeBlockWithProseAfterIsLeftAlone() {
        val text = "Ecco:\n```python\nprint(1)\n```\nFatto. Fatto. Fatto. Fatto. Fatto. Fatto. Fatto."
        assertFalse(TextGuard.guard(text).stop)
    }

    @Test
    fun plainProseRemovesMarkdownSymbols() {
        val md = "### Titolo\n**Importante**: usa `print`.\n- primo\n* secondo"
        assertEquals("Titolo\nImportante: usa print.\n• primo\n• secondo", TextGuard.plainProse(md))
    }
}
