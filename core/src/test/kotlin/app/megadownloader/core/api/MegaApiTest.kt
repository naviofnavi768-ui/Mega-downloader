package app.megadownloader.core.api

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.link.MegaLink
import app.megadownloader.testing.Bytes
import app.megadownloader.testing.FakeMega
import app.megadownloader.testing.Noise
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MegaApiTest {
    private val mega = FakeMega()
    private val clients = HttpClients()
    private val api = MegaApi({ clients.client }, mega.endpoint, requireHttps = false, retryDelay = 1.milliseconds)

    @After
    fun tearDown() = mega.close()

    private fun link(url: String): MegaLink = requireNotNull(LinkParser.parseOne(url))

    private fun expect(code: ErrorCode, block: suspend () -> Unit): MegaException {
        try {
            runBlocking { block() }
        } catch (e: MegaException) {
            assertEquals(code, e.code)
            return e
        }
        fail("$code 오류가 나야 함")
        throw IllegalStateException()
    }

    @Test
    fun `reads the name and size of a file`() = runBlocking {
        val url = mega.addFile("한글 이름.mkv", Noise(123_456))
        val file = api.fileInfo(link(url))
        assertEquals("한글 이름.mkv", file.name)
        assertEquals(123_456, file.size)
    }

    @Test
    fun `requests a download address`() = runBlocking {
        val ticket = api.ticket(link(mega.addFile("a.bin", Noise(10))))
        assertTrue(ticket.url, ticket.url.startsWith("${mega.endpoint}/dl/"))
        assertEquals("a.bin", ticket.file.name)
    }

    @Test
    fun `upgrades plain addresses to HTTPS`() {
        assertEquals("https://gfs.example/dl/x", MegaApi.secure("http://gfs.example/dl/x", requireHttps = true))
    }

    @Test
    fun `expands a folder with nested folders`() = runBlocking {
        val url = mega.addFolder(
            "내 폴더",
            mapOf("b.txt" to Bytes("b".toByteArray()), "하위/깊은 곳/a.txt" to Noise(5000), "하위/c.txt" to Noise(1)),
        )
        val folder = api.folder(link(url))
        assertEquals("내 폴더", folder.name)
        assertEquals(
            listOf("" to "b.txt", "하위" to "c.txt", "하위/깊은 곳" to "a.txt"),
            folder.files.map { it.path to it.name },
        )
        assertEquals(listOf(1L, 1L, 5000L), folder.files.map { it.size })

        // 목록에서 얻은 링크로 바로 주소를 받을 수 있어야 한다.
        assertTrue(api.ticket(folder.files.last().link).url.isNotEmpty())
    }

    @Test
    fun `limits a sub-folder link to its own contents`() = runBlocking {
        val url = mega.addFolder("루트", mapOf("밖.txt" to Noise(1), "안/속/a.txt" to Noise(2), "안/b.txt" to Noise(3)))
        val handle = mega.handlesIn(url).getValue("안")
        val folder = api.folder(link("$url/folder/$handle"))
        assertEquals("안", folder.name)
        assertEquals(listOf("" to "b.txt", "속" to "a.txt"), folder.files.map { it.path to it.name })
    }

    @Test
    fun `finds the key of a file inside a folder`() = runBlocking {
        val url = mega.addFolder("루트", mapOf("안/a.txt" to Noise(77)))
        val handle = mega.handlesIn(url).getValue("a.txt")
        val file = api.fileInfo(link("$url/file/$handle"))
        assertEquals("a.txt", file.name)
        assertEquals(77, file.size)
        assertEquals(43, file.link.key?.length)
        assertEquals("$url/file/$handle", file.link.toUrl())
    }

    @Test
    fun `detects a wrong key before downloading`() {
        val url = mega.addFile("a.bin", Noise(10))
        val wrong = url.substringBefore('#') + "#" + Base64Url.encode(ByteArray(32) { 7 })
        expect(ErrorCode.KEY_INVALID) { api.fileInfo(link(wrong)) }
        expect(ErrorCode.KEY_MISSING) { api.fileInfo(link(url.substringBefore('#'))) }

        val folder = mega.addFolder("루트", mapOf("a" to Noise(1)))
        expect(ErrorCode.KEY_INVALID) {
            api.folder(link(folder.substringBefore('#') + "#" + Base64Url.encode(ByteArray(16) { 7 })))
        }
    }

    @Test
    fun `maps API error numbers`() {
        val target = link(mega.addFile("a.bin", Noise(10)))
        for ((number, code) in listOf(
            -9 to ErrorCode.LINK_NOT_FOUND,
            -16 to ErrorCode.LINK_BLOCKED,
            -17 to ErrorCode.QUOTA_EXCEEDED,
            -11 to ErrorCode.ACCESS_DENIED,
        )) {
            mega.onApi = { FakeMega.number(number) }
            expect(code) { api.fileInfo(target) }
            mega.onApi = { FakeMega.json("[$number]") }
            expect(code) { api.fileInfo(target) }
            mega.onApi = { FakeMega.json("[{\"e\":$number}]") }
            expect(code) { api.ticket(target) }
        }
    }

    @Test
    fun `retries EAGAIN and server errors`() = runBlocking {
        val target = link(mega.addFile("a.bin", Noise(10)))
        val count = AtomicInteger()
        mega.onApi = {
            when (count.incrementAndGet()) {
                1 -> FakeMega.number(-3)
                2 -> MockResponse(code = 500)
                3 -> FakeMega.json("[-3]")
                else -> null
            }
        }
        assertEquals("a.bin", api.fileInfo(target).name)
        assertEquals(4, count.get())
    }

    @Test
    fun `reports the last cause after giving up`() {
        val target = link(mega.addFile("a.bin", Noise(10)))
        mega.onApi = { FakeMega.number(-3) }
        expect(ErrorCode.TEMPORARILY_UNAVAILABLE) { api.fileInfo(target) }
        mega.onApi = { MockResponse(code = 500) }
        expect(ErrorCode.SERVER) { api.fileInfo(target) }
        mega.onApi = { FakeMega.json("<html>점검 중</html>") }
        expect(ErrorCode.SERVER) { api.fileInfo(target) }
        mega.close()
        expect(ErrorCode.NETWORK) { api.fileInfo(target) }
    }

    @Test
    fun `reports the remaining quota time`() {
        val target = link(mega.addFile("a.bin", Noise(10)))
        val at = Regex("\"at\":\"([^\"]+)\"")
        var name = ""
        runBlocking {
            api.fileInfo(target)
        }
        // 이름은 그대로 두고 주소만 빠진 응답을 만든다.
        val body = clients.client.newCall(
            okhttp3.Request.Builder().url("${mega.endpoint}/cs")
                .post(okhttp3.RequestBody.create(MegaApi.JSON_TYPE, "[{\"a\":\"g\",\"p\":\"${target.id}\"}]")).build(),
        ).execute().use { it.body.string() }
        name = at.find(body)!!.groupValues[1]
        mega.onApi = { FakeMega.json("[{\"s\":10,\"at\":\"$name\",\"tl\":4321}]") }
        assertEquals(4321L, expect(ErrorCode.QUOTA_EXCEEDED) { api.ticket(target) }.retryAfterSeconds)
    }

    @Test
    fun `answers a hashcash challenge`() = runBlocking {
        val token = Base64Url.encode(ByteArray(48) { (it * 7).toByte() })
        val requests = AtomicInteger()
        MockWebServer().use { server ->
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    requests.incrementAndGet()
                    return if (FakeMega.isSolved(request.headers["X-Hashcash"], token)) {
                        FakeMega.number(-9)
                    } else {
                        FakeMega.challenge(token)
                    }
                }
            }
            server.start()
            val guarded = MegaApi(
                { clients.client },
                "http://127.0.0.1:${server.port}",
                requireHttps = false,
                retryDelay = 1.milliseconds,
            )
            val target = link(mega.addFile("a.bin", Noise(10)))
            try {
                guarded.fileInfo(target)
                fail("모의 서버는 -9를 돌려준다")
            } catch (e: MegaException) {
                assertEquals("답이 맞아야 -9에 도달한다", ErrorCode.LINK_NOT_FOUND, e.code)
            }
        }
        assertEquals(2, requests.get())
    }

    @Test
    fun `resolves crypter links`() = runBlocking {
        val key = mega.addFile("원래 이름", Noise(10)).substringAfter('#')
        MockWebServer().use { server ->
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    val body = request.body?.utf8().orEmpty()
                    return when {
                        "\"!bad!link\"" in body -> FakeMega.json("""{"error":21}""")
                        "\"m\":\"info\"" in body -> FakeMega.json("""{"name":"크립터.zip","size":"4096","key":"$key"}""")
                        "\"m\":\"dl\"" in body -> FakeMega.json("""{"url":"http://127.0.0.1:1/dl/abc"}""")
                        else -> MockResponse(code = 400)
                    }
                }
            }
            server.start()
            val service = "127.0.0.1:${server.port}"
            val target = MegaLink(MegaLink.Kind.CRYPTER, id = "!abc!def", service = service)
            val ticket = api.ticket(target)
            assertEquals("크립터.zip", ticket.file.name)
            assertEquals(4096, ticket.file.size)
            assertEquals(key, ticket.file.link.key)
            assertEquals("http://127.0.0.1:1/dl/abc", ticket.url)
            expect(ErrorCode.LINK_NOT_FOUND) { api.fileInfo(target.copy(id = "!bad!link")) }
        }
        assertNull(LinkParser.parseOne("https://example.com/!a!b"))
    }
}
