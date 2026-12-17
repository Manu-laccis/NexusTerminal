package com.nexus.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun hasThreeModelsWithUniqueIdsAndFiles() {
        val all = ModelCatalog.all
        assertEquals(3, all.size)
        assertEquals(3, all.map { it.id }.toSet().size)
        assertEquals(3, all.map { it.file }.toSet().size)
    }

    @Test
    fun theHeaviestModelIsLast() {
        val sizes = ModelCatalog.all.map { it.sizeBytes }
        assertEquals(sizes.max(), sizes.last())
    }

    @Test
    fun defaultIsTheCoderModelAndUnknownIdFallsBack() {
        assertEquals(ModelCatalog.CODER_ID, ModelCatalog.default.id)
        assertEquals(ModelCatalog.default, ModelCatalog.byId(null))
        assertEquals(ModelCatalog.default, ModelCatalog.byId("boh"))
        assertEquals(ModelCatalog.free, ModelCatalog.byId(ModelCatalog.FREE_ID))
    }

    @Test
    fun urlsPointToTheFileAndThresholdsAreSane() {
        for (m in ModelCatalog.all) {
            assertTrue(m.url.startsWith("https://huggingface.co/"))
            assertTrue(m.url.endsWith("/" + m.file))
            assertTrue(m.file.endsWith(".gguf"))
            assertTrue(m.minValidBytes in 1 until m.sizeBytes)
            assertTrue(m.parts in 1..8)
            assertTrue(m.textTokens in 50..400)
            assertTrue(m.batch in 128..512)
            assertTrue(m.topP in 0.5..1.0)
            assertTrue(m.historyChars in 100..3000)
            assertTrue(m.repeatPenalty in 1.0..1.5)
            assertTrue(m.textTemperature in 0.0..1.0)
        }
    }

    @Test
    fun coderKeepsTheOldFileSoNothingIsDownloadedAgain() {
        val coder = ModelCatalog.coder
        assertTrue("qwen2.5-coder-0.5b-instruct-q4_0.gguf" in coder.legacyFiles)
        // Il vecchio file (circa 429 MB) deve superare la soglia di validità.
        assertTrue(429_000_000L >= coder.minValidBytes)
    }
}
