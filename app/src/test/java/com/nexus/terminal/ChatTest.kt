package com.nexus.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTest {

    // ---------------------------------------------------------------- chiave

    @Test
    fun sanitizeKey_removesWhitespaceNewlinesQuotesAndBearer() {
        assertEquals("gsk_abcdefghijklmnopqrstuvwxyz", Chat.sanitizeKey("  gsk_abcdefghijklmnopqrstuvwxyz\n"))
        assertEquals("gsk_abc", Chat.sanitizeKey("\"gsk_abc\""))
        assertEquals("gsk_abc", Chat.sanitizeKey("Bearer gsk_abc"))
        assertEquals("sk-ant-abcdef", Chat.sanitizeKey("sk-ant-abc\ndef"))
    }

    @Test
    fun sanitizeKey_removesInvisibleCharacters() {
        assertEquals("gsk_abc", Chat.sanitizeKey("gsk_abc​ "))
        assertEquals("gsk_abc", Chat.sanitizeKey("﻿gsk_abc"))
    }

    @Test
    fun keyProblem_detectsEmptyAndShort() {
        assertEquals("Incolla prima la chiave.", Chat.keyProblem(""))
        assertTrue(Chat.keyProblem("abc")!!.contains("corta"))
        assertEquals(null, Chat.keyProblem("gsk_" + "a".repeat(40)))
    }

    // ---------------------------------------------------------------- cronologia

    @Test
    fun toWire_skipsErrorsMergesRolesAndStartsWithUser() {
        val history = listOf(
            ChatMsg(false, "messaggio orfano"),
            ChatMsg(true, "ciao"),
            ChatMsg(true, "scusa, riprovo"),
            ChatMsg(false, "", null),
            ChatMsg(false, "Errore di rete", isError = true),
            ChatMsg(true, "spiega", context = "File: a.py")
        )
        val wire = Chat.toWire(history)
        assertEquals(1, wire.size)
        assertEquals("user", wire[0].role)
        assertEquals("ciao\n\nscusa, riprovo\n\nspiega\n\nFile: a.py", wire[0].content)
    }

    @Test
    fun toWire_keepsAlternatingConversation() {
        val wire = Chat.toWire(
            listOf(
                ChatMsg(true, "a"),
                ChatMsg(false, "b"),
                ChatMsg(true, "c", context = "CTX")
            )
        )
        assertEquals(listOf("user", "assistant", "user"), wire.map { it.role })
        assertEquals("c\n\nCTX", wire.last().content)
    }

    @Test
    fun chatMl_keepsLastMessageAndDropsOldOnesOverBudget() {
        val msgs = listOf(
            WireMsg("user", "x".repeat(500)),
            WireMsg("assistant", "y".repeat(500)),
            WireMsg("user", "domanda")
        )
        val prompt = Chat.chatMl("SYS", msgs, budgetChars = 100)
        assertTrue(prompt.startsWith("<|im_start|>system\nSYS<|im_end|>\n"))
        assertTrue(prompt.contains("domanda"))
        assertFalse(prompt.contains("xxxx"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n"))
    }

    @Test
    fun codeBlock_truncatesLongFiles() {
        val block = Chat.codeBlock("a.py", "z".repeat(100), 10)
        assertTrue(block.contains("troncato"))
        assertFalse(block.contains("z".repeat(11)))
    }

    // ---------------------------------------------------------------- streaming

    @Test
    fun parseSse_groq() {
        val text = """{"choices":[{"delta":{"content":"Ciao"}}]}"""
        assertEquals(SseEvent.Text("Ciao"), Chat.parseSse(Provider.GROQ, text))
        assertEquals(SseEvent.Ignore, Chat.parseSse(Provider.GROQ, """{"choices":[{"delta":{"role":"assistant"}}]}"""))
        assertEquals(SseEvent.Ignore, Chat.parseSse(Provider.GROQ, """{"choices":[{"delta":{"content":null}}]}"""))
        assertEquals(SseEvent.Done, Chat.parseSse(Provider.GROQ, "[DONE]"))
        assertEquals(SseEvent.Ignore, Chat.parseSse(Provider.GROQ, "non è json"))
    }

    @Test
    fun parseSse_claude() {
        val delta = """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Ciao"}}"""
        assertEquals(SseEvent.Text("Ciao"), Chat.parseSse(Provider.CLAUDE, delta))
        assertEquals(SseEvent.Ignore, Chat.parseSse(Provider.CLAUDE, """{"type":"ping"}"""))
        assertEquals(SseEvent.Done, Chat.parseSse(Provider.CLAUDE, """{"type":"message_stop"}"""))
        val err = """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""
        assertEquals(SseEvent.Error("Overloaded"), Chat.parseSse(Provider.CLAUDE, err))
    }

    @Test
    fun parseModels_filtersGroqNonChatModels() {
        val body = """{"data":[{"id":"whisper-large-v3"},{"id":"llama-3.3-70b-versatile"},
            {"id":"llama-guard-4-12b"},{"id":"playai-tts"},{"id":"gemma2-9b-it"}]}"""
        assertEquals(
            listOf("gemma2-9b-it", "llama-3.3-70b-versatile"),
            Chat.parseModels(Provider.GROQ, body)
        )
        assertEquals(emptyList<String>(), Chat.parseModels(Provider.GROQ, "boom"))
    }

    @Test
    fun parseModels_keepsClaudeOrder() {
        val body = """{"data":[{"id":"claude-b"},{"id":"claude-a"}]}"""
        assertEquals(listOf("claude-b", "claude-a"), Chat.parseModels(Provider.CLAUDE, body))
    }

    @Test
    fun defaultModel_prefersKnownOnes() {
        assertEquals(
            "llama-3.3-70b-versatile",
            Chat.defaultModel(Provider.GROQ, listOf("a-model", "llama-3.3-70b-versatile"))
        )
        assertEquals(
            "claude-sonnet-x",
            Chat.defaultModel(Provider.CLAUDE, listOf("claude-haiku-x", "claude-sonnet-x"))
        )
    }

    // ---------------------------------------------------------------- errori

    @Test
    fun httpError_messages() {
        assertTrue(Chat.httpError(Provider.GROQ, 401, "{}", "abc").contains("Chiave non valida"))
        assertTrue(Chat.httpError(Provider.GROQ, 401, "{}", "abc").contains("gsk_"))
        assertTrue(Chat.httpError(Provider.CLAUDE, 401, "{}", "abc").contains("sk-ant-"))
        assertFalse(Chat.httpError(Provider.GROQ, 401, "{}", "gsk_" + "a".repeat(30)).contains("iniziano"))
        assertTrue(Chat.httpError(Provider.GROQ, 429, "{}").contains("Troppe richieste"))
        assertTrue(Chat.httpError(Provider.GROQ, 503, "").contains("non disponibile"))
        assertTrue(Chat.httpError(Provider.GROQ, 404, """{"error":{"message":"model x not found"}}""").contains("model x not found"))
        assertTrue(Chat.httpError(Provider.GROQ, 403, "<html>cloudflare</html>").contains("VPN"))
    }

    @Test
    fun friendlyNetworkError_messages() {
        assertTrue(Chat.friendlyNetworkError(java.net.UnknownHostException("x")).contains("internet"))
        assertTrue(Chat.friendlyNetworkError(java.net.SocketTimeoutException("x")).contains("non risponde"))
        assertTrue(Chat.friendlyNetworkError(javax.net.ssl.SSLException("x")).contains("VPN"))
    }

    // ---------------------------------------------------------------- corpi delle richieste

    @Test
    fun requestBodies_haveExpectedShape() {
        val msgs = listOf(WireMsg("user", "ciao"))
        val groq = org.json.JSONObject(Chat.groqBody("m1", msgs))
        assertEquals("m1", groq.getString("model"))
        assertTrue(groq.getBoolean("stream"))
        assertEquals("system", groq.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals("user", groq.getJSONArray("messages").getJSONObject(1).getString("role"))

        val claude = org.json.JSONObject(Chat.claudeBody("m2", msgs))
        assertEquals("m2", claude.getString("model"))
        assertTrue(claude.has("system"))
        assertTrue(claude.getInt("max_tokens") > 0)
        assertEquals("user", claude.getJSONArray("messages").getJSONObject(0).getString("role"))
    }

    // ---------------------------------------------------------------- codice in testa al prompt

    @Test
    fun toWire_canLeaveTheCodeOutOfTheLastQuestion() {
        val history = listOf(ChatMsg(true, "Spiega", "File: a.py\n```\nprint(1)\n```"))
        assertEquals("Spiega", Chat.toWire(history, attachContext = false).single().content)
        assertTrue(Chat.toWire(history).single().content.contains("print(1)"))
    }

    @Test
    fun toWire_withoutCodeSkipsEarlierTurnsThatHadCode() {
        val history = listOf(
            ChatMsg(true, "Spiega", "File: a.py\n```\nprint(\"Ciao\")\n```"),
            ChatMsg(false, "Stampa Ciao."),
            ChatMsg(true, "Chi era Dante?", null)
        )
        val wire = Chat.toWire(history)
        assertEquals(1, wire.size)
        assertEquals("Chi era Dante?", wire.single().content)
    }

    @Test
    fun toWire_withCodeKeepsEarlierTurns() {
        val history = listOf(
            ChatMsg(true, "Spiega", "File: a.py\n```\nprint(1)\n```"),
            ChatMsg(false, "Stampa 1."),
            ChatMsg(true, "E ora?", "File: a.py\n```\nprint(2)\n```")
        )
        assertEquals(3, Chat.toWire(history).size)
    }
}
