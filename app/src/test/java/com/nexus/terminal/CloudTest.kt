package com.nexus.terminal

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/** Prove di rete vere contro un piccolo server locale che imita Groq e Anthropic. */
class CloudTest {

    private lateinit var server: HttpServer
    private val seen = mutableMapOf<String, String?>()
    private var reply: (HttpExchange) -> Unit = {}

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            seen["path"] = ex.requestURI.toString()
            seen["authorization"] = ex.requestHeaders.getFirst("Authorization")
            seen["x-api-key"] = ex.requestHeaders.getFirst("x-api-key")
            seen["anthropic-version"] = ex.requestHeaders.getFirst("anthropic-version")
            seen["user-agent"] = ex.requestHeaders.getFirst("User-Agent")
            seen["accept-encoding"] = ex.requestHeaders.getFirst("Accept-Encoding")
            seen["body"] = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            reply(ex)
            ex.close()
        }
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        Cloud.groqBase = "$base/openai/v1"
        Cloud.claudeBase = "$base/v1"
    }

    @After
    fun stop() {
        server.stop(0)
    }

    private fun HttpExchange.send(code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.use { it.write(bytes) }
    }

    @Test
    fun groqStream_sendsCorrectHeadersAndReadsTokens() {
        reply = { ex ->
            ex.send(
                200,
                "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Ciao\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\" mondo\"}}]}\n\n" +
                    "data: [DONE]\n\n"
            )
        }
        val key = Chat.sanitizeKey("  gsk_testkey1234567890abcd\r\n")
        val out = StringBuilder()
        Cloud.stream(Provider.GROQ, key, "llama-x", listOf(WireMsg("user", "ciao")), CloudCall()) {
            out.append(it)
        }
        assertEquals("Ciao mondo", out.toString())
        assertEquals("Bearer gsk_testkey1234567890abcd", seen["authorization"])
        assertTrue(seen["user-agent"]!!.startsWith("NexusTerminal"))
        assertEquals("identity", seen["accept-encoding"])
        assertTrue(seen["path"]!!.endsWith("/chat/completions"))
        assertTrue(seen["body"]!!.contains("\"stream\":true"))
    }

    @Test
    fun claudeStream_sendsCorrectHeadersAndReadsTokens() {
        reply = { ex ->
            ex.send(
                200,
                "event: message_start\ndata: {\"type\":\"message_start\"}\n\n" +
                    "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Ciao\"}}\n\n" +
                    "event: ping\ndata: {\"type\":\"ping\"}\n\n" +
                    "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"!\"}}\n\n" +
                    "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"
            )
        }
        val out = StringBuilder()
        Cloud.stream(Provider.CLAUDE, "sk-ant-test1234567890abcd", "claude-x", listOf(WireMsg("user", "hi")), CloudCall()) {
            out.append(it)
        }
        assertEquals("Ciao!", out.toString())
        assertEquals("sk-ant-test1234567890abcd", seen["x-api-key"])
        assertEquals("2023-06-01", seen["anthropic-version"])
        assertTrue(seen["path"]!!.endsWith("/messages"))
    }

    @Test
    fun unauthorized_givesClearItalianMessage() {
        reply = { ex -> ex.send(401, "{\"error\":{\"message\":\"Invalid API Key\"}}") }
        try {
            Cloud.stream(Provider.GROQ, "wrong", "m", listOf(WireMsg("user", "x")), CloudCall()) {}
            fail("doveva dare errore")
        } catch (e: CloudException) {
            assertEquals(401, e.code)
            assertTrue(e.message!!.contains("Chiave non valida"))
        }
    }

    @Test
    fun serverError_inStreamIsReported() {
        reply = { ex ->
            ex.send(200, "data: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}\n\n")
        }
        try {
            Cloud.stream(Provider.CLAUDE, "k", "m", listOf(WireMsg("user", "x")), CloudCall()) {}
            fail("doveva dare errore")
        } catch (e: CloudException) {
            assertEquals("Overloaded", e.message)
        }
    }

    @Test
    fun listModels_works_andReportsBadKey() {
        reply = { ex ->
            ex.send(200, "{\"data\":[{\"id\":\"llama-3.3-70b-versatile\"},{\"id\":\"whisper-large-v3\"}]}")
        }
        assertEquals(listOf("llama-3.3-70b-versatile"), Cloud.listModels(Provider.GROQ, "gsk_x"))
        assertTrue(seen["path"]!!.endsWith("/openai/v1/models"))

        reply = { ex -> ex.send(401, "{\"error\":{\"message\":\"bad\"}}") }
        try {
            Cloud.listModels(Provider.CLAUDE, "bad")
            fail("doveva dare errore")
        } catch (e: CloudException) {
            assertEquals(401, e.code)
        }
    }

    @Test
    fun cancelledCall_stopsReading() {
        reply = { ex ->
            ex.send(200, "data: {\"choices\":[{\"delta\":{\"content\":\"A\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"B\"}}]}\n\n")
        }
        val call = CloudCall()
        val out = StringBuilder()
        Cloud.stream(Provider.GROQ, "gsk_x", "m", listOf(WireMsg("user", "x")), call) {
            out.append(it)
            call.cancel()
        }
        assertEquals("A", out.toString())
    }
}
