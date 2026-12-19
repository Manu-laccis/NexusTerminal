package com.nexus.terminal

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FileOpsTest {
    private fun tmp(): File = Files.createTempDirectory("nx-fileops").toFile()

    @Test
    fun listPutsFoldersFirstThenFilesAlphabetically() {
        val d = tmp()
        File(d, "b.txt").writeText("x")
        File(d, "A.txt").writeText("x")
        File(d, "zeta").mkdir()
        File(d, "Alfa").mkdir()
        assertEquals(listOf("Alfa", "zeta", "A.txt", "b.txt"), FileOps.list(d).map { it.name })
        d.deleteRecursively()
    }

    @Test
    fun sizeLabels() {
        assertEquals("12 B", FileOps.sizeLabel(12))
        assertEquals("2 KB", FileOps.sizeLabel(2048))
        assertEquals("1.5 MB", FileOps.sizeLabel(1_572_864))
    }

    @Test
    fun winPathMapsKnownRootsAndFlipsSlashes() {
        val roots = listOf(File("/data/code") to "C:\\Nexus\\Code", File("/sdcard") to "D:\\")
        assertEquals("C:\\Nexus\\Code", FileOps.winPath(File("/data/code"), roots))
        assertEquals("C:\\Nexus\\Code\\sub\\x", FileOps.winPath(File("/data/code/sub/x"), roots))
        assertEquals("D:\\", FileOps.winPath(File("/sdcard"), roots))
        assertEquals("D:\\Download", FileOps.winPath(File("/sdcard/Download"), roots))
        assertEquals("\\system\\bin", FileOps.winPath(File("/system/bin"), roots))
    }

    @Test
    fun uniqueTargetAddsANumberBeforeTheExtension() {
        val d = tmp()
        File(d, "a.txt").writeText("1")
        assertEquals("a (2).txt", FileOps.uniqueTarget(d, "a.txt").name)
        File(d, "a (2).txt").writeText("2")
        assertEquals("a (3).txt", FileOps.uniqueTarget(d, "a.txt").name)
        assertEquals("nuovo.txt", FileOps.uniqueTarget(d, "nuovo.txt").name)
        d.deleteRecursively()
    }

    @Test
    fun validNamesRefusePathsAndDots() {
        assertNull(FileOps.validName(""))
        assertNull(FileOps.validName(".."))
        assertNull(FileOps.validName("a/b"))
        assertEquals("foto 1.png", FileOps.validName("  foto 1.png "))
    }

    @Test
    fun newFolderFileAndRename() {
        val d = tmp()
        val dir = FileOps.newFolder(d, "cart")
        assertTrue(dir.isDirectory)
        assertThrows(IOException::class.java) { FileOps.newFolder(d, "cart") }
        val f = FileOps.newFile(dir, "a.txt")
        val r = FileOps.rename(f, "b.txt")
        assertTrue(r.exists() && !f.exists())
        FileOps.newFile(dir, "c.txt")
        assertThrows(IOException::class.java) { FileOps.rename(r, "c.txt") }
        d.deleteRecursively()
    }

    @Test
    fun copyFolderRecursivelyAndNeverIntoItself() {
        val d = tmp()
        val src = File(d, "src").apply { mkdir() }
        File(src, "x.txt").writeText("ciao")
        File(src, "sub").mkdir()
        File(src, "sub/y.txt").writeText("yy")
        val out = File(d, "out").apply { mkdir() }
        val copied = FileOps.copy(src, out)
        assertEquals("ciao", File(copied, "x.txt").readText())
        assertEquals("yy", File(copied, "sub/y.txt").readText())
        // una seconda copia prende un nome libero
        assertEquals("src (2)", FileOps.copy(src, out).name)
        assertThrows(IOException::class.java) { FileOps.copy(src, File(src, "sub")) }
        assertThrows(IOException::class.java) { FileOps.move(src, File(src, "sub")) }
        d.deleteRecursively()
    }

    @Test
    fun moveAndDelete() {
        val d = tmp()
        val a = File(d, "a").apply { mkdir() }
        val b = File(d, "b").apply { mkdir() }
        val f = File(a, "f.txt").apply { writeText("1") }
        val moved = FileOps.move(f, b)
        assertTrue(moved.exists() && !f.exists())
        assertTrue(FileOps.delete(b))
        assertFalse(b.exists())
        d.deleteRecursively()
    }

    @Test
    fun deletingALinkLeavesTheTargetAlone() {
        val d = tmp()
        val target = File(d, "t").apply { mkdir() }
        File(target, "keep.txt").writeText("k")
        val link = File(d, "l")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertTrue(FileOps.delete(link))
        assertTrue(File(target, "keep.txt").exists())
        d.deleteRecursively()
    }

    @Test
    fun codeNamesFitTheEditorRules() {
        assertEquals("mia_foto.py", FileOps.codeName("mia foto.py"))
        assertEquals("_.bashrc", FileOps.codeName(".bashrc"))
        val long = FileOps.codeName("a".repeat(80) + ".py")
        assertTrue(long.length <= 40 && long.endsWith(".py"))
        assertNotNull(CodeStore.safeName(long))
        assertNotNull(CodeStore.safeName(FileOps.codeName("è già così.txt")))
    }

    @Test
    fun textDetection() {
        val d = tmp()
        val t = File(d, "t.txt").apply { writeText("ciao\n") }
        val b = File(d, "b.bin").apply { writeBytes(byteArrayOf(1, 0, 2)) }
        assertTrue(FileOps.looksLikeText(t))
        assertFalse(FileOps.looksLikeText(b))
        assertFalse(FileOps.looksLikeText(d))
        d.deleteRecursively()
    }
}
