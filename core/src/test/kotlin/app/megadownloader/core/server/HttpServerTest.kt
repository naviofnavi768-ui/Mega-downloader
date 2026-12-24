package app.megadownloader.core.server

import app.megadownloader.core.util.EventLog
import java.net.InetAddress
import java.net.Socket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpServerTest {
    private val log = EventLog()
    private var last: HttpRequest? = null
    private val server = HttpServer(InetAddress.getByName("127.0.0.1"), 0, "test", log) { request ->
        last = request
        when (request.path) {
            "/crash" -> error("고장")
            "/crash-late" -> HttpResponse(200, length = 10) { error("고장") }
            else -> HttpResponse.text(200, "본문")
        }
    }

    @After
    fun tearDown() = server.close()

    /** 규격에서 벗어난 요청도 보낼 수 있도록 소켓에 그대로 쓴다. */
    private fun send(text: String): String = Socket("127.0.0.1", server.port).use { socket ->
        socket.soTimeout = 5000
        socket.getOutputStream().write(text.toByteArray())
        socket.getInputStream().readBytes().toString(Charsets.UTF_8)
    }

    private fun statusOf(text: String) = send(text).substringBefore("\r\n")

    @Test
    fun `request parts are decoded`() {
        val response = send("GET /a%20b/%ED%95%9C?x=1%262&y=a+b&z HTTP/1.1\r\nHost: h\r\nCookie: a=1; session=abc\r\n\r\n")
        assertTrue(response, response.startsWith("HTTP/1.1 200 OK\r\n") && response.endsWith("\r\n\r\n본문"))
        assertTrue(response, "Content-Length: 6\r\n" in response)
        val request = requireNotNull(last)
        assertEquals("/a b/한", request.path)
        assertEquals(mapOf("x" to "1&2", "y" to "a b", "z" to ""), request.query)
        assertEquals("h", request.headers["host"])
        assertEquals("abc", request.cookie("session"))
        assertNull(request.cookie("sess"))
    }

    @Test
    fun `body and head`() {
        send("POST /p HTTP/1.1\r\nContent-Length: 6\r\n\r\n한글나머지")
        assertEquals("한글", last?.body?.toString(Charsets.UTF_8))
        val head = send("HEAD /p HTTP/1.1\r\n\r\n")
        assertTrue(head, "Content-Length: 6\r\n" in head && head.endsWith("\r\n\r\n"))
    }

    @Test
    fun `malformed requests are refused`() {
        assertEquals("HTTP/1.1 400 Bad Request", statusOf("hello\r\n\r\n"))
        assertEquals("HTTP/1.1 400 Bad Request", statusOf("GET /%zz HTTP/1.1\r\n\r\n"))
        assertEquals("HTTP/1.1 400 Bad Request", statusOf("POST / HTTP/1.1\r\nContent-Length: x\r\n\r\n"))
        assertEquals("HTTP/1.1 413 Payload Too Large", statusOf("POST / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n"))
        assertEquals("HTTP/1.1 413 Payload Too Large", statusOf("POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n"))
        assertEquals("HTTP/1.1 411 Length Required", statusOf("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"))
        val long = "GET / HTTP/1.1\r\nX: " + "a".repeat(17_000)
        assertEquals("HTTP/1.1 431 Request Header Fields Too Large", statusOf(long.take(16 * 1024 + 1)))
        assertNull(last)
    }

    @Test
    fun `failing handler does not take the server down`() {
        assertEquals("HTTP/1.1 500 Internal Server Error", statusOf("GET /crash HTTP/1.1\r\n\r\n"))
        send("GET /crash-late HTTP/1.1\r\n\r\n")
        assertEquals("HTTP/1.1 200 OK", statusOf("GET / HTTP/1.1\r\n\r\n"))
        assertEquals(2, log.entries.value.count { it.level == EventLog.Level.ERROR })
    }

    @Test
    fun `header values cannot add lines`() {
        val response = HttpServer(InetAddress.getByName("127.0.0.1"), 0, "split", log) {
            HttpResponse(200, listOf("X-Name" to "a\r\nSet-Cookie: evil=1"))
        }.use { other ->
            Socket("127.0.0.1", other.port).use { socket ->
                socket.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray())
                socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            }
        }
        assertTrue(response, response.lines().none { it.startsWith("Set-Cookie") })
    }

    @Test
    fun `closing frees the port and open connections`() {
        val port = server.port
        val idle = Socket("127.0.0.1", port).apply { soTimeout = 5000 }
        assertEquals("HTTP/1.1 200 OK", statusOf("GET / HTTP/1.1\r\n\r\n"))
        server.close()
        assertEquals(-1, runCatching { idle.getInputStream().read() }.getOrDefault(-1))
        HttpServer(InetAddress.getByName("127.0.0.1"), port, "again", log) { HttpResponse.text(200, "") }.close()
    }

    @Test
    fun `byte ranges`() {
        assertNull(ByteRange.parse(null, 100))
        assertNull(ByteRange.parse("items=0-1", 100))
        assertNull(ByteRange.parse("bytes=0-1,5-6", 100))
        assertNull(ByteRange.parse("bytes=-", 100))
        assertEquals(ByteRange(0, 100), ByteRange.parse("bytes=0-", 100))
        assertEquals(ByteRange(10, 20), ByteRange.parse("bytes=10-19", 100))
        assertEquals(ByteRange(10, 100), ByteRange.parse("bytes=10-9999", 100))
        assertEquals(ByteRange(10, 100), ByteRange.parse("bytes=10-99999999999999999999", 100))
        assertEquals(ByteRange(95, 100), ByteRange.parse("bytes=-5", 100))
        assertEquals(ByteRange(0, 100), ByteRange.parse("bytes=-500", 100))
        for (outside in listOf("bytes=100-", "bytes=-0", "bytes=20-10", "bytes=99999999999999999999-")) {
            assertThrows(outside, IndexOutOfBoundsException::class.java) { ByteRange.parse(outside, 100) }
        }
        assertThrows(IndexOutOfBoundsException::class.java) { ByteRange.parse("bytes=0-", 0) }
    }
}
