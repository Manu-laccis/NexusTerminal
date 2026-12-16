package com.nexus.terminal

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/** Prove di rete vere contro un piccolo server locale che imita Groq e Anthropic. */
class CloudTest {

    private class Req(val path: String, val headers: Map<String, String>, val body: String)

    private lateinit var socket: ServerSocket
    private val seen = ConcurrentHashMap<String, String>()

    @Volatile
    private var reply: (Req) -> Pair<Int, String> = { 200 to "" }

    @Before
    fun start() {
        socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!socket.isClosed) {
                try {
                    handle(socket.accept())
                } catch (_: Exception) {
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val base = "http://127.0.0.1:${socket.localPort}"
        Cloud.groqBase = "$base/openai/v1"
        Cloud.claudeBase = "$base/v1"
    }

    @After
    fun stop() {
        socket.close()
    }

    private fun handle(c: Socket) {
        c.use {
            val input = c.getInputStream().buffered()

            fun readLine(): String? {
                val sb = StringBuilder()
                while (true) {
                    val b = input.read()
                    if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                    if (b == '\n'.code) return sb.toString()
                    if (b != '\r'.code) sb.append(b.toChar())
                }
            }

            val requestLine = readLine() ?: return
            val path = requestLine.split(" ")[1]
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine() ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val body = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = input.read(body, off, len - off)
                if (n < 0) break
                off += n
            }

            seen["path"] = path
            seen["body"] = String(body, Charsets.UTF_8)
            headers.forEach { (k, v) -> seen[k] = v }

            val (code, text) = reply(Req(path, headers, String(body, Charsets.UTF_8)))
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = c.getOutputStream()
            out.write(
                ("HTTP/1.1 $code X\r\nContent-Type: text/event-stream\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.UTF_8)
            )
            out.write(bytes)
            out.flush()
        }
    }

    @Test
    fun groqStream_sendsCorrectHeadersAndReadsTokens() {
        reply = {
            200 to (
                "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Ciao\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\" mondo\"}}]}\n\n" +
                    "data: [DONE]\n\n"
                )
        }
        // La chiave arriva incollata con spazi e a capo, come succede dalle app di chat.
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
        reply = {
            200 to (
                "event: message_start\ndata: {\"type\":\"message_start\"}\n\n" +
                    "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Ciao\"}}\n\n" +
                    "event: ping\ndata: {\"type\":\"ping\"}\n\n" +
                    "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"!\"}}\n\n" +
                    "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"
                )
        }
        val out = StringBuilder()
        Cloud.stream(
            Provider.CLAUDE,
            "sk-ant-test1234567890abcd",
            "claude-x",
            listOf(WireMsg("user", "hi")),
            CloudCall()
        ) { out.append(it) }
        assertEquals("Ciao!", out.toString())
        assertEquals("sk-ant-test1234567890abcd", seen["x-api-key"])
        assertEquals("2023-06-01", seen["anthropic-version"])
        assertTrue(seen["path"]!!.endsWith("/messages"))
    }

    @Test
    fun unauthorized_givesClearItalianMessage() {
        reply = { 401 to "{\"error\":{\"message\":\"Invalid API Key\"}}" }
        try {
            Cloud.stream(Provider.GROQ, "wrong", "m", listOf(WireMsg("user", "x")), CloudCall()) {}
            fail("doveva dare errore")
        } catch (e: CloudException) {
            assertEquals(401, e.code)
            assertTrue(e.message!!.contains("Chiave non valida"))
        }
    }

    @Test
    fun errorInsideStream_isReported() {
        reply = {
            200 to "data: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}\n\n"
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
        reply = { 200 to "{\"data\":[{\"id\":\"llama-3.3-70b-versatile\"},{\"id\":\"whisper-large-v3\"}]}" }
        assertEquals(listOf("llama-3.3-70b-versatile"), Cloud.listModels(Provider.GROQ, "gsk_x"))
        assertTrue(seen["path"]!!.endsWith("/openai/v1/models"))

        reply = { 401 to "{\"error\":{\"message\":\"bad\"}}" }
        try {
            Cloud.listModels(Provider.CLAUDE, "bad")
            fail("doveva dare errore")
        } catch (e: CloudException) {
            assertEquals(401, e.code)
        }
    }

    @Test
    fun cancelledCall_stopsReading() {
        reply = {
            200 to (
                "data: {\"choices\":[{\"delta\":{\"content\":\"A\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"B\"}}]}\n\n"
                )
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
