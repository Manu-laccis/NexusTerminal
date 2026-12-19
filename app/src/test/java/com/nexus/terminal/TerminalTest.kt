package com.nexus.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class TerminalTest {

    private val us = "\u001f"

    @Test
    fun parsesARequestFromTheShell() {
        val line = listOf("pyrun", "3", "/data/code", "", "a.py", "x y").joinToString(us)
        assertEquals(BridgeRequest("pyrun", 3, "/data/code", "", listOf("a.py", "x y")), BridgeRequest.parse(line))
    }

    @Test
    fun parsesARequestWithoutArguments() {
        val r = BridgeRequest.parse(listOf("pyreset", "1", "/c", "").joinToString(us))
        assertNotNull(r)
        assertEquals(emptyList<String>(), r!!.args)
    }

    @Test
    fun anEmptyLastArgumentIsKept() {
        val r = BridgeRequest.parse(listOf("ai", "2", "/c", "/c/in.2", "").joinToString(us))!!
        assertEquals(listOf(""), r.args)
        assertEquals("/c/in.2", r.stdin)
    }

    @Test
    fun lineEndingsAreIgnored() {
        val r = BridgeRequest.parse(listOf("edit", "1", "/c", "", "a.py").joinToString(us) + "\r\n")!!
        assertEquals(listOf("a.py"), r.args)
    }

    @Test
    fun badRequestsAreRejected() {
        assertNull(BridgeRequest.parse(""))
        assertNull(BridgeRequest.parse("python"))
        assertNull(BridgeRequest.parse(listOf("pyrun", "x", "/c", "").joinToString(us)))
        assertNull(BridgeRequest.parse(listOf("", "1", "/c", "").joinToString(us)))
    }

    @Test
    fun environmentDropsLibraryOverridesAndAddsTheTerminalVariables() {
        val env = TerminalEnv.merge(
            mapOf("LD_PRELOAD" to "x.so", "LD_LIBRARY_PATH" to "/y", "FOO" to "1", "TERM" to "dumb"),
            mapOf("TERM" to "xterm-256color", "NEXUS_SID" to "4")
        ).toList()
        assertTrue("FOO=1" in env)
        assertTrue("TERM=xterm-256color" in env)
        assertTrue("NEXUS_SID=4" in env)
        assertFalse(env.any { it.startsWith("LD_PRELOAD=") || it.startsWith("LD_LIBRARY_PATH=") })
        assertFalse("TERM=dumb" in env)
    }

    @Test
    fun pathAlwaysHasTheAndroidCommandFolders() {
        assertEquals("/system/bin:/system/xbin:/vendor/bin", TerminalEnv.withSystemPaths("/vendor/bin"))
        assertEquals("/system/bin:/system/xbin", TerminalEnv.withSystemPaths(null))
        assertEquals("/vendor/bin:/system/bin:/system/xbin", TerminalEnv.withSystemPaths("/vendor/bin:/system/bin:/system/xbin"))
    }

    @Test
    fun curlPrintsAndWgetSaves() {
        assertEquals(FetchPlan("curl", "https://example.com", null), FetchPlan.parse("curl", listOf("example.com")))
        assertEquals(
            FetchPlan("curl", "https://example.com/a.json", "a.json"),
            FetchPlan.parse("curl", listOf("-s", "https://example.com/a.json", "-o", "a.json"))
        )
        assertEquals(
            FetchPlan("wget", "https://example.com/dir/file.zip?x=1", "file.zip"),
            FetchPlan.parse("wget", listOf("https://example.com/dir/file.zip?x=1"))
        )
        assertEquals(
            FetchPlan("wget", "http://host/x", "mio.txt"),
            FetchPlan.parse("wget", listOf("-O", "mio.txt", "http://host/x"))
        )
        assertEquals("index.html", FetchPlan.parse("wget", listOf("https://example.com/"))!!.saveAs)
    }

    @Test
    fun curlWithoutAddressHasNoPlan() {
        assertNull(FetchPlan.parse("curl", emptyList()))
        assertNull(FetchPlan.parse("wget", listOf("-q")))
    }

    private fun rcFile(): File? =
        listOf("src/main/assets/nexusrc.sh", "app/src/main/assets/nexusrc.sh").map { File(it) }.firstOrNull { it.exists() }

    private fun runSh(vararg args: String): Pair<Int, String> {
        val p = ProcessBuilder(listOf("sh") + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(20, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    @Test
    fun shellScriptHasValidSyntax() {
        val rc = rcFile()
        assumeTrue(rc != null && File("/bin/sh").exists())
        val (code, out) = runSh("-n", rc!!.path)
        assertEquals(out, 0, code)
    }

    @Test
    fun shellScriptDefinesTheNexusCommands() {
        val rc = rcFile()
        assumeTrue(rc != null && File("/bin/sh").exists())
        val (code, out) = runSh(
            "-c",
            ". \"\$1\" >/dev/null; for c in python python3 node edit ai explain fix review curl wget pkg storage overdrive nexus help nx_call; do command -v \$c >/dev/null || { echo mancante \$c; exit 1; }; done",
            "sh", rc!!.path
        )
        assertEquals(out, 0, code)
    }
}
