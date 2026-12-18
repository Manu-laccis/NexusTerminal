package com.nexus.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTest {

    @Test
    fun parsesBuiltinCommands() {
        assertEquals(TermCommand.Clear, TermParser.parse("clear"))
        assertEquals(TermCommand.Help, TermParser.parse("  help "))
        assertEquals(TermCommand.Python("a.py"), TermParser.parse("python a.py"))
        assertEquals(TermCommand.Python("a.py"), TermParser.parse("python3   a.py"))
        assertEquals(TermCommand.Node("x.js"), TermParser.parse("node x.js"))
        assertEquals(TermCommand.Edit("note.md"), TermParser.parse("nano note.md"))
    }

    @Test
    fun otherCommandsGoToTheShell() {
        assertEquals(TermCommand.Shell("ls -la"), TermParser.parse("ls -la"))
        assertEquals(TermCommand.Shell("cat a.txt | grep x"), TermParser.parse("cat a.txt | grep x"))
        assertEquals(TermCommand.Shell("clear all"), TermParser.parse("clear all"))
    }

    @Test
    fun missingOrFlagArgumentsShowUsage() {
        assertTrue(TermParser.parse("python") is TermCommand.Usage)
        assertTrue(TermParser.parse("python -c") is TermCommand.Usage)
        assertTrue(TermParser.parse("edit") is TermCommand.Usage)
    }

    @Test
    fun filterRemovesTheMarkerAndReportsExitAndFolder() {
        val f = OutputFilter()
        val out = f.feed("ciao\n<<NX:0:/data/code>>\n")
        assertEquals("ciao\n", out.text)
        assertEquals(listOf(OutputFilter.Event(0, "/data/code")), out.events)
    }

    @Test
    fun filterHandlesAMarkerSplitAcrossChunks() {
        val f = OutputFilter()
        val a = f.feed("ab<<N")
        assertEquals("ab", a.text)
        assertTrue(a.events.isEmpty())
        val b = f.feed("X:2:/x/y>>\nzz")
        assertEquals("zz", b.text)
        assertEquals(listOf(OutputFilter.Event(2, "/x/y")), b.events)
    }

    @Test
    fun filterLeavesOrdinaryAngleBracketsAlone() {
        val f = OutputFilter()
        val out = f.feed("1 < 2 and <b>bold</b>\n")
        assertEquals("1 < 2 and <b>bold</b>\n", out.text)
        assertTrue(out.events.isEmpty())
    }

    @Test
    fun curlPrintsAndWgetSaves() {
        assertEquals(
            TermCommand.Fetch("curl", "https://example.com", null),
            TermParser.parse("curl example.com")
        )
        assertEquals(
            TermCommand.Fetch("curl", "https://example.com/a.json", "a.json"),
            TermParser.parse("curl -s https://example.com/a.json -o a.json")
        )
        assertEquals(
            TermCommand.Fetch("wget", "https://example.com/dir/file.zip?x=1", "file.zip"),
            TermParser.parse("wget https://example.com/dir/file.zip?x=1")
        )
        assertEquals(
            TermCommand.Fetch("wget", "http://host/x", "mio.txt"),
            TermParser.parse("wget -O mio.txt http://host/x")
        )
    }

    @Test
    fun curlWithoutAddressShowsUsage() {
        assertTrue(TermParser.parse("curl") is TermCommand.Usage)
        assertTrue(TermParser.parse("wget -q") is TermCommand.Usage)
    }

    @Test
    fun storageAndOverdriveShowTheFileAccessState() {
        assertEquals(TermCommand.Storage, TermParser.parse("storage"))
        assertEquals(TermCommand.Storage, TermParser.parse(" overdrive "))
        // con argomenti resta un comando di shell normale
        assertTrue(TermParser.parse("storage -h") is TermCommand.Shell)
    }
}
