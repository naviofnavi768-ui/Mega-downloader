package app.megadownloader.core.download

import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.crypto.FileKey
import app.megadownloader.core.crypto.MegaMac
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.link.MegaLink
import app.megadownloader.testing.Content
import app.megadownloader.testing.FakeMega
import app.megadownloader.testing.Noise
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileDownloaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val mega = FakeMega()
    private val clients = HttpClients()
    private val api = MegaApi({ clients.client }, mega.endpoint, requireHttps = false, retryDelay = 1.milliseconds)
    private val downloader = FileDownloader({ clients.client }, retryDelay = 5.milliseconds)

    @After
    fun tearDown() = mega.close()

    private inner class Case(val content: Content, connections: Int = 3, segments: Segments? = null) {
        val link: MegaLink = LinkParser.parseOne(mega.addFile("a.bin", content))!!
        val key: FileKey = FileKey.parse(link.key)!!
        val part: File = File(folder.root, "하위/a.bin.part")
        val transfer = Transfer(key, segments ?: Segments.create(content.size, connections), part, connections)

        suspend fun run(target: Transfer = transfer) {
            val url = RenewableUrl(api.ticket(link).url) { api.ticket(link).url }
            withTimeout(60.seconds) { downloader.download(target, url) }
        }

        fun assertDownloaded() {
            assertEquals(content.size, part.length())
            assertArrayEquals(key.metaMac, part.inputStream().use { MegaMac.compute(it, key) })
            assertArrayEquals(content.open().readBytes(), part.readBytes())
        }
    }

    private fun failure(block: suspend () -> Unit): MegaException {
        try {
            runBlocking { block() }
        } catch (e: MegaException) {
            return e
        }
        fail("실패해야 함")
        throw IllegalStateException()
    }

    @Test
    fun `downloads files of many sizes`() = runBlocking {
        for (size in listOf(0L, 1L, 15L, 16L, 17L, 131_072L, 1_048_577L, 7_000_003L)) {
            Case(Noise(size, seed = size)).apply {
                run()
                assertDownloaded()
                part.delete()
            }
        }
    }

    @Test
    fun `splits the rest of a slow segment`() = runBlocking {
        // 첫 요청만 아주 느리게 보내도 나머지 연결이 그 뒤쪽을 가져가야 한다.
        val case = Case(Noise(12_000_000), connections = 3)
        mega.onDownload = { request ->
            val body = mega.encrypted(request.handle, request.start, request.end, rate = if (request.number == 1) 1_000_000 else 0)
            MockResponse.Builder().code(200).body(body).build()
        }
        case.run()
        case.assertDownloaded()
        assertTrue("구간이 더 나뉘어야 함", case.transfer.segments.snapshot().size > 3)
    }

    @Test
    fun `continues where a broken connection stopped`() = runBlocking {
        val case = Case(Noise(3_000_000), connections = 2)
        mega.onDownload = { request ->
            if (request.number <= 6) {
                // 본문을 절반쯤 보냈을 때 소켓을 닫는다.
                MockResponse.Builder().code(200).body(mega.encrypted(request.handle, request.start, request.end))
                    .onResponseBody(SocketEffect.CloseSocket()).build()
            } else {
                null
            }
        }
        case.run()
        case.assertDownloaded()
        assertTrue("끊긴 뒤 다시 요청해야 함", mega.downloads.size > 6)
        // 끊길 때마다 블록 하나(16바이트)보다 많이 버리면 안 된다.
        assertTrue("다시 받은 양이 많음: ${case.transfer.received.get()}", case.transfer.received.get() <= 3_000_000 + 6 * 16)
    }

    @Test
    fun `renews an expired address`() = runBlocking {
        val case = Case(Noise(4_000_000), connections = 4)
        val once = AtomicInteger()
        mega.onDownload = { request ->
            if (once.getAndIncrement() == 2) {
                mega.expireUrls()
                MockResponse(code = 403)
            } else {
                null
            }
        }
        case.run()
        case.assertDownloaded()
        val renewed = mega.commands.count { it["g"] != null }
        assertTrue("주소를 너무 많이 발급받음: $renewed", renewed in 2..3)
    }

    @Test
    fun `stops at once when the quota is exceeded`() {
        val case = Case(Noise(3_000_000))
        mega.onDownload = { MockResponse.Builder().code(509).addHeader("X-MEGA-Time-Left", "1234").build() }
        val error = failure { case.run() }
        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.code)
        assertEquals(1234L, error.retryAfterSeconds)
        assertTrue("한도를 넘긴 뒤 계속 요청하면 안 됨", mega.downloads.size <= 3)
    }

    @Test
    fun `finishes with fewer connections when the server refuses some`() = runBlocking {
        val case = Case(Noise(6_000_000), connections = 4)
        val open = AtomicInteger()
        mega.onDownload = { request ->
            if (open.incrementAndGet() > 2) {
                open.decrementAndGet()
                MockResponse(code = 503)
            } else {
                val body = mega.encrypted(request.handle, request.start, request.end)
                MockResponse.Builder().code(200).body(
                    object : mockwebserver3.MockResponseBody by body {
                        override fun writeTo(sink: okio.BufferedSink) = try {
                            body.writeTo(sink)
                        } finally {
                            open.decrementAndGet()
                        }
                    },
                ).build()
            }
        }
        case.run()
        case.assertDownloaded()
    }

    @Test
    fun `reports the cause after repeated failures`() {
        val case = Case(Noise(100_000))
        mega.onDownload = { MockResponse(code = 503) }
        assertEquals(ErrorCode.SERVER, failure { case.run() }.code)
    }

    @Test
    fun `rejects a response that ignores the range`() {
        val case = Case(Noise(3_000_000), connections = 3)
        mega.onDownload = { request ->
            MockResponse.Builder().code(200).body(mega.encrypted(request.handle, 0, 3_000_000)).build()
        }
        val error = failure { case.run() }
        assertEquals(ErrorCode.SERVER, error.code)
        assertEquals(0, case.transfer.segments.downloaded)
    }

    @Test
    fun `resumes from the saved state after a cancel`() = runBlocking {
        val case = Case(Noise(5_000_000), connections = 3)
        mega.bytesPerSecond = 1_500_000
        val job = CoroutineScope(Dispatchers.Default).launch { case.run() }
        while (case.transfer.segments.downloaded < 1_000_000) delay(10)
        val checkpoint = case.transfer.checkpoint()
        assertTrue(checkpoint.sumOf { it.position - it.start } >= 1_000_000)
        job.cancelAndJoin()
        assertEquals("취소 뒤에는 열린 연결이 없어야 함", 0, case.transfer.openConnections.get())

        val saved = case.transfer.segments.snapshot()
        val before = saved.sumOf { it.position - it.start }
        assertTrue(before in 1_000_000 until 5_000_000)
        mega.bytesPerSecond = 0
        mega.downloads.clear()

        val restored = Transfer(case.key, Segments.restore(5_000_000, saved)!!, case.part, 3)
        case.run(restored)
        case.assertDownloaded()
        assertTrue("이미 받은 곳을 다시 요청함", mega.downloads.minOf { it.start } > 0)
        assertTrue(restored.received.get() <= 5_000_000 - before + 400_000)
    }

    @Test
    fun `respects the speed limit`() = runBlocking {
        val case = Case(Noise(1_500_000), connections = 3)
        case.transfer.limiter.bytesPerSecond = 1_000_000
        val began = System.nanoTime()
        case.run()
        val seconds = (System.nanoTime() - began) / 1e9
        case.assertDownloaded()
        assertTrue("${seconds}초", seconds in 1.2..2.6)
    }

    @Test
    fun `reports a storage error when it cannot write`() {
        val case = Case(Noise(100_000))
        folder.root.resolve("하위").writeText("폴더 자리에 파일이 있음")
        assertEquals(ErrorCode.STORAGE_ERROR, failure { case.run() }.code)
    }

    @Test
    fun `rejects an inconsistent saved state`() {
        fun state(start: Long, end: Long, position: Long) = SegmentState(start, end, position)
        assertNull("빈 목록", Segments.restore(100, emptyList()))
        assertNull("크기가 다름", Segments.restore(100, listOf(state(0, 96, 0))))
        assertNull("구멍", Segments.restore(100, listOf(state(0, 32, 0), state(48, 100, 48))))
        assertNull("블록 경계가 아님", Segments.restore(100, listOf(state(0, 100, 17))))
        assertNull("범위를 벗어남", Segments.restore(100, listOf(state(0, 100, 112))))
        val restored = Segments.restore(100, listOf(state(48, 100, 100), state(0, 48, 16)))!!
        assertEquals(68, restored.downloaded)
        assertFalse(restored.isComplete)
    }
}
