package app.megadownloader.core.server

import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.util.EventLog
import app.megadownloader.testing.Content
import app.megadownloader.testing.FakeMega
import app.megadownloader.testing.Noise
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class StreamServerTest {
    @get:Rule
    val limit: Timeout = Timeout.seconds(40)

    private val mega = FakeMega()
    private val clients = HttpClients()
    private val log = EventLog()
    private val api = MegaApi({ clients.client }, mega.endpoint, requireHttps = false, retryDelay = 1.milliseconds)
    private val server = StreamServer(api, { clients.client }, log, port = 0, retryMillis = 1)
    private val player = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()

    @After
    fun tearDown() {
        server.close()
        mega.close()
    }

    private fun Content.slice(start: Long, end: Long) = ByteArray((end - start).toInt()).also { read(start, it, 0, it.size) }

    private fun link(name: String, content: Content): MegaLink = requireNotNull(LinkParser.parseOne(mega.addFile(name, content)))

    private fun open(link: MegaLink) = runBlocking { server.open(link) }

    private fun <T> get(url: String, range: String? = null, method: String = "GET", block: (Response) -> T): T {
        val request = Request.Builder().url(url).method(method, null).apply { if (range != null) header("Range", range) }.build()
        return player.newCall(request).execute().use(block)
    }

    @Test
    fun `whole file and any part of it`() {
        val movie = Noise(700_001)
        val url = open(link("한글 영화 #1.mkv", movie))
        assertTrue(url, url.endsWith("/%ED%95%9C%EA%B8%80%20%EC%98%81%ED%99%94%20%231.mkv"))
        get(url) { response ->
            assertEquals(200, response.code)
            assertEquals("video/x-matroska", response.header("Content-Type"))
            assertEquals("bytes", response.header("Accept-Ranges"))
            assertArrayEquals(movie.slice(0, movie.size), response.body.bytes())
        }
        for ((start, end) in listOf(0L to 1L, 0L to 16L, 5L to 6L, 15L to 17L, 16L to 48L, 131_071L to 400_003L, 700_000L to 700_001L)) {
            get(url, "bytes=$start-${end - 1}") { response ->
                assertEquals(206, response.code)
                assertEquals("bytes $start-${end - 1}/700001", response.header("Content-Range"))
                assertArrayEquals("$start-$end", movie.slice(start, end), response.body.bytes())
            }
        }
        get(url, "bytes=-7") { assertArrayEquals(movie.slice(699_994, 700_001), it.body.bytes()) }
        get(url, "bytes=700001-") { response ->
            assertEquals(416, response.code)
            assertEquals("bytes */700001", response.header("Content-Range"))
        }
    }

    @Test
    fun `head request does not download anything`() {
        val url = open(link("a.mp4", Noise(1000)))
        get(url, method = "HEAD") { response ->
            assertEquals(200, response.code)
            assertEquals("1000", response.header("Content-Length"))
        }
        assertEquals(0, mega.downloads.size)
    }

    @Test
    fun `broken and expired upstream connections are resumed`() {
        val movie = Noise(900_000)
        val link = link("a.mp4", movie)
        val url = open(link)
        mega.onDownload = { request ->
            when (request.number) {
                // 절반쯤 보내고 끊는다.
                1 -> MockResponse.Builder().code(200).addHeader("Content-Length", request.end - request.start)
                    .body(okio.Buffer().also { buffer -> mega.encrypted(request.handle, request.start, 333_333).writeTo(buffer) })
                    .setHeader("Content-Length", request.end - request.start)
                    .onResponseEnd(SocketEffect.CloseSocket()).build()
                2 -> MockResponse(code = 500)
                3 -> {
                    mega.expireUrls()
                    MockResponse(code = 403)
                }
                else -> null
            }
        }
        get(url) { assertArrayEquals(movie.slice(0, movie.size), it.body.bytes()) }
        assertTrue(mega.downloads.drop(1).all { it.start in 1..333_333 && it.start % 16 == 0L })
    }

    @Test
    fun `giving up ends the response early`() {
        val url = open(link("a.mp4", Noise(100_000)))
        mega.onDownload = { MockResponse(code = 509) }
        assertThrows(java.io.IOException::class.java) { get(url) { it.body.bytes() } }
        assertEquals(1, mega.downloads.size)
        mega.onDownload = { MockResponse(code = 500) }
        assertThrows(java.io.IOException::class.java) { get(url) { it.body.bytes() } }
        assertEquals(2, log.entries.value.count { it.level == EventLog.Level.ERROR })
    }

    @Test
    fun `player that leaves stops the download`() {
        val url = open(link("a.mp4", Noise(50_000_000)))
        mega.bytesPerSecond = 2_000_000
        get(url) { it.body.source().readByteArray(100_000) }
        Thread.sleep(1000)
        val sent = mega.bytesSent.get()
        Thread.sleep(500)
        assertTrue("$sent", mega.bytesSent.get() - sent < 200_000)
        assertTrue(mega.bytesSent.get() < 10_000_000)
        assertEquals(1, mega.downloads.size)
    }

    @Test
    fun `only the exact address works`() {
        val url = open(link("a.mp4", Noise(10)))
        val base = "http://127.0.0.1:${server.port}"
        for (wrong in listOf("$base/", "$base/stream", "$base/stream/", "$base/stream/x/a.mp4", url.replace("/stream/", "/other/"))) {
            get(wrong) { assertEquals(wrong, 404, it.code) }
        }
        val post = Request.Builder().url(url).post(okhttp3.RequestBody.EMPTY).build()
        assertEquals(405, player.newCall(post).execute().use { it.code })
    }

    @Test
    fun `same link keeps its address and bad links are reported at once`() {
        val link = link("a.mp4", Noise(10))
        assertEquals(open(link), open(link))
        mega.onApi = { FakeMega.number(-9) }
        assertThrows(MegaException::class.java) { open(link.copy(id = "NoSuchId")) }
    }

    @Test
    fun `server listens on this device only unless told otherwise`() {
        val lan = java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address } ?: return
        assertThrows(java.io.IOException::class.java) { Socket(lan, server.port).close() }
        StreamServer(api, { clients.client }, log, port = 0, lan = true).use { Socket(lan, it.port).close() }
    }

    @Test
    fun `empty file`() {
        val url = open(link("empty.mp4", Noise(0)))
        get(url) { assertEquals(0, it.body.bytes().size) }
        get(url, "bytes=0-") { assertEquals(416, it.code) }
    }
}
