package app.megadownloader.core.queue

import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.download.FileDownloader
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.link.ParsedLink
import app.megadownloader.core.settings.Settings
import app.megadownloader.core.util.EventLog
import app.megadownloader.testing.Bytes
import app.megadownloader.testing.Content
import app.megadownloader.testing.FakeMega
import app.megadownloader.testing.Noise
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

class DownloadQueueTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @get:Rule
    val limit: Timeout = Timeout.seconds(40)

    private val mega = FakeMega()
    private val clients = HttpClients()
    private val clock = AtomicLong(1_800_000_000_000)
    private val settings = MutableStateFlow(Settings())
    private val connectivity = MutableStateFlow(Connectivity.UNMETERED)
    private val events = CopyOnWriteArrayList<QueueEvent>()
    private val log = EventLog()
    private val downloads by lazy { temporary.newFolder("downloads") }
    private val stateFolder by lazy { temporary.newFolder("state") }
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        mega.close()
    }

    private fun newQueue(autoStart: Boolean = true): DownloadQueue {
        val api = MegaApi({ clients.client }, mega.endpoint, requireHttps = false, retryDelay = 1.milliseconds)
        val queue = DownloadQueue(
            parentScope = scope,
            api = api,
            downloader = FileDownloader({ clients.client }, retryDelay = 1.milliseconds),
            settings = settings,
            connectivity = connectivity,
            stateDirectory = stateFolder,
            defaultDirectory = { downloads },
            log = log,
            clock = clock::get,
            progressInterval = 50.milliseconds,
        )
        scope.launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { queue.events.collect(events::add) }
        queue.open(autoStart)
        return queue
    }

    /** 앱 프로세스가 죽는 상황. 저장된 파일만 남기고 모든 작업이 사라진다. */
    private suspend fun kill() {
        scope.coroutineContext.job.cancelAndJoin()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    private fun links(vararg urls: String): List<MegaLink> =
        urls.flatMap { LinkParser.extract(it) }.map { (it as ParsedLink.Mega).link }

    private suspend fun DownloadQueue.await(what: String, condition: (QueueState) -> Boolean): QueueState = try {
        withTimeout(20.seconds) { state.first(condition) }
    } catch (e: TimeoutCancellationException) {
        throw AssertionError("기다리던 상태가 오지 않음: $what\n${state.value}\n${log.entries.value.joinToString("\n")}", e)
    }

    private suspend fun DownloadQueue.awaitAll(state: ItemState) =
        await("모두 $state") { current -> current.items.any() && current.items.all { it.state == state } }

    private suspend fun DownloadQueue.awaitProgress(id: Long, bytes: Long) = withTimeout(20.seconds) {
        progress.first { (it.items[id]?.downloaded ?: 0) >= bytes }
    }

    private fun assertContent(expected: Content, file: File) {
        assertTrue("파일이 없음: $file", file.isFile)
        assertArrayEquals(expected.open().readBytes(), file.readBytes())
    }

    private fun tree(root: File = downloads): List<String> =
        root.walk().filter { it != root }.map { it.relativeTo(root).invariantSeparatorsPath + if (it.isDirectory) "/" else "" }
            .sorted().toList()

    @Test
    fun `downloads a file into a folder named after it`() = runBlocking {
        val content = Noise(2_345_678)
        val queue = newQueue()
        val result = queue.add(AddRequest(links(mega.addFile("영화 1편.mkv", content))))
        assertEquals(1, result.added)
        // 시작을 누르기 전에도 이름과 크기는 확인된다.
        val waiting = queue.await("이름 확인") { it.items.first().name != null }
        assertEquals("영화 1편", waiting.packages.single().name)
        assertEquals(ItemState.QUEUED, waiting.items.single().state)
        assertEquals(emptyList<String>(), tree())

        queue.start()
        val item = queue.awaitAll(ItemState.COMPLETED).items.single()
        assertEquals(listOf("영화 1편/", "영화 1편/영화 1편.mkv"), tree())
        assertContent(content, File(downloads, "영화 1편/영화 1편.mkv"))
        assertEquals(File(downloads, "영화 1편/영화 1편.mkv").path, item.file)
        assertEquals(content.size, item.downloaded)
        withTimeout(5.seconds) { while (events.none { it is QueueEvent.AllDone }) delay(10) }
        assertEquals(1, events.count { it is QueueEvent.FileCompleted })
        assertEquals(QueueEvent.AllDone(completed = 1, failed = 0, name = "영화 1편.mkv"), events.last())
        assertFalse(queue.state.value.hasPending)
    }

    @Test
    fun `expands a folder link and keeps its structure`() = runBlocking {
        val url = mega.addFolder("강의 자료", mapOf("1강/영상.mp4" to Noise(300_000), "1강/교안.pdf" to Noise(20), "안내.txt" to Noise(5)))
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(url)))
        queue.await("펼치고 완료") { state -> state.items.count() == 3 && state.items.all { it.state == ItemState.COMPLETED } }
        assertEquals("강의 자료", queue.state.value.packages.single().name)
        assertEquals(
            listOf("강의 자료/", "강의 자료/1강/", "강의 자료/1강/교안.pdf", "강의 자료/1강/영상.mp4", "강의 자료/안내.txt"),
            tree(),
        )
    }

    @Test
    fun `keeps the folder name when several links share a package`() = runBlocking {
        val folder = mega.addFolder("폴더", mapOf("a.txt" to Noise(5)))
        val file = mega.addFile("b.txt", Noise(6))
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(folder, file), name = "묶음: 1/2"))
        queue.await("완료") { state -> state.items.all { it.state == ItemState.COMPLETED } }
        assertEquals("묶음: 1/2", queue.state.value.packages.single().name)
        assertEquals(listOf("묶음_ 1_2/", "묶음_ 1_2/b.txt", "묶음_ 1_2/폴더/", "묶음_ 1_2/폴더/a.txt"), tree())
    }

    @Test
    fun `without a package folder files with the same name do not collide`() = runBlocking {
        val queue = newQueue()
        val urls = List(3) { mega.addFile("같은 이름.bin", Noise(50_000, seed = it.toLong())) }
        queue.start()
        queue.add(AddRequest(links(*urls.toTypedArray()), subfolder = false))
        queue.awaitAll(ItemState.COMPLETED)
        assertEquals(listOf("같은 이름 (2).bin", "같은 이름 (3).bin", "같은 이름.bin"), tree())
        assertEquals(3, queue.state.value.items.map { File(it.file!!).readBytes().toList().hashCode() }.toSet().size)
    }

    @Test
    fun `skips links that are already waiting`() = runBlocking {
        val url = mega.addFile("a.bin", Noise(10))
        val folder = mega.addFolder("폴더", mapOf("x" to Noise(1), "y" to Noise(2)))
        val queue = newQueue()
        assertEquals(AddResult(packageId = 1, added = 1, duplicates = 0), queue.add(AddRequest(links(url))))
        assertEquals(AddResult(packageId = null, added = 0, duplicates = 1), queue.add(AddRequest(links(url))))
        queue.add(AddRequest(links(folder)))
        queue.await("폴더 펼침") { it.items.count() == 3 }
        // 이미 펼쳐진 폴더를 다시 넣으면 새 파일이 없으므로 묶음도 남지 않는다.
        queue.add(AddRequest(links(folder)))
        queue.await("빈 묶음 정리") { it.packages.size == 2 && it.items.count() == 3 }

        // 이미 받은 파일은 다시 받을 수 있어야 한다.
        queue.start()
        queue.awaitAll(ItemState.COMPLETED)
        assertEquals(1, queue.add(AddRequest(links(url))).added)
    }

    @Test
    fun `reports links without a key at once`() = runBlocking {
        val queue = newQueue()
        queue.add(AddRequest(links("https://mega.nz/file/AbCd1234")))
        val item = queue.state.value.items.single()
        assertEquals(ErrorCode.KEY_MISSING, item.error?.code)
        assertNull(item.error?.retryAt)
    }

    @Test
    fun `pauses and resumes a single item`() = runBlocking {
        val content = Noise(4_000_000)
        mega.bytesPerSecond = 1_500_000
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(mega.addFile("a.bin", content))))
        val id = queue.state.value.items.single().id
        for (received in listOf(500_000L, 1_200_000L)) {
            queue.resume(setOf(id))
            queue.awaitProgress(id, received)
            queue.pause(setOf(id))
            val paused = queue.await("멈춤") { it.items.single().state == ItemState.PAUSED }
            assertTrue(paused.running)
            // 이어받은 뒤에 멈춰도 화면의 받은 양이 되돌아가지 않아야 한다.
            assertTrue("${paused.items.single().downloaded}", paused.items.single().downloaded >= received)
            delay(200)
            val stopped = queue.state.value.items.single()
            assertEquals("멈춘 뒤에는 더 받지 않는다", ItemState.PAUSED, stopped.state)
            delay(100)
            assertEquals(stopped, queue.state.value.items.single())
        }

        mega.bytesPerSecond = 0
        queue.resume(setOf(id))
        queue.awaitAll(ItemState.COMPLETED)
        assertContent(content, File(downloads, "a/a.bin"))
        assertTrue("처음부터 다시 받음", mega.bytesSent.get() < 4_000_000 + 2_000_000)
    }

    @Test
    fun `global pause stops everything and start continues`() = runBlocking {
        mega.bytesPerSecond = 1_000_000
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(*Array(4) { mega.addFile("$it.bin", Noise(3_000_000, it.toLong())) }), name = "묶음"))
        queue.await("동시에 3개") { state -> state.items.count { it.state == ItemState.DOWNLOADING } == 3 }
        queue.pause()
        val stopped = queue.await("모두 대기") { state -> !state.running && state.items.all { it.state == ItemState.QUEUED } }
        assertFalse(stopped.hasPending)
        delay(150)
        assertTrue(events.none { it is QueueEvent.AllDone })
        val sent = mega.bytesSent.get()
        delay(200)
        assertTrue("멈춘 뒤에도 데이터를 받음", mega.bytesSent.get() - sent < 200_000)
        mega.bytesPerSecond = 0
        queue.start()
        queue.awaitAll(ItemState.COMPLETED)
        repeat(4) { assertContent(Noise(3_000_000, it.toLong()), File(downloads, "묶음/$it.bin")) }
    }

    @Test
    fun `never runs more downloads than allowed`() = runBlocking {
        settings.value = Settings(maxDownloads = 2)
        mega.bytesPerSecond = 2_000_000
        val queue = newQueue()
        var most = 0
        val watcher = scope.launch { queue.state.collect { s -> most = maxOf(most, s.items.count { it.state == ItemState.DOWNLOADING }) } }
        queue.start()
        queue.add(AddRequest(links(*Array(7) { mega.addFile("$it.bin", Noise(400_000, it.toLong())) })))
        queue.awaitAll(ItemState.COMPLETED)
        watcher.cancel()
        assertEquals(2, most)
    }

    @Test
    fun `forced items ignore the limit and the global pause`() = runBlocking {
        settings.value = Settings(maxDownloads = 1)
        mega.bytesPerSecond = 300_000
        val queue = newQueue()
        queue.add(AddRequest(links(*Array(3) { mega.addFile("$it.bin", Noise(2_000_000, it.toLong())) })))
        val named = queue.await("이름 확인") { state -> state.items.all { it.name != null } }
        val ids = named.items.map { it.id }.toList()
        queue.force(setOf(ids[2]))
        val forced = queue.await("하나만 시작") { it.item(ids[2])?.state == ItemState.DOWNLOADING }
        assertFalse(forced.running)
        assertTrue(forced.hasPending || forced.isBusy)
        assertEquals(ItemState.QUEUED, forced.item(ids[0])?.state)
        queue.force(setOf(ids[1]))
        queue.await("한도와 상관없이 시작") { state -> state.items.count { it.state == ItemState.DOWNLOADING } == 2 }
        queue.pause()
        queue.await("전체 일시정지가 우선") { state -> state.items.none { it.isActive || it.forced } }
        Unit
    }

    @Test
    fun `continues after the app is killed`() = runBlocking {
        val content = Noise(5_000_000)
        mega.bytesPerSecond = 1_000_000
        val url = mega.addFile("큰 파일.iso", content)
        val first = newQueue()
        first.start()
        first.add(AddRequest(links(url), password = "암호"))
        val id = first.state.value.items.single().id
        first.awaitProgress(id, 1_500_000)
        first.flush()
        kill()
        assertTrue(File(downloads, "큰 파일/큰 파일.iso.part").exists())

        mega.bytesPerSecond = 0
        val sentBefore = mega.bytesSent.get()
        val second = newQueue()
        val restored = second.await("이어받기 시작") { it.running }
        assertEquals("암호", restored.packages.single().password)
        second.awaitAll(ItemState.COMPLETED)
        assertContent(content, File(downloads, "큰 파일/큰 파일.iso"))
        assertEquals(listOf("큰 파일/", "큰 파일/큰 파일.iso"), tree())
        val again = mega.bytesSent.get() - sentBefore
        assertTrue("이미 받은 부분을 다시 받음: $again", again < 5_000_000 - 1_000_000)
    }

    @Test
    fun `does not start by itself when auto start is off`() = runBlocking {
        mega.bytesPerSecond = 500_000
        val first = newQueue()
        first.start()
        first.add(AddRequest(links(mega.addFile("a.bin", Noise(3_000_000)))))
        first.awaitProgress(first.state.value.items.single().id, 200_000)
        first.flush()
        kill()
        val second = newQueue(autoStart = false)
        delay(200)
        assertFalse(second.state.value.running)
        val item = second.state.value.items.single()
        assertEquals(ItemState.QUEUED, item.state)
        assertTrue("지난번에 받은 양을 보여 줘야 함", item.downloaded >= 100_000)
    }

    @Test
    fun `waits while the network is not allowed`() = runBlocking {
        settings.value = Settings(wifiOnly = true)
        connectivity.value = Connectivity.METERED
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(mega.addFile("a.bin", Noise(3_000_000)))))
        queue.await("Wi-Fi 기다림") { it.waitingForNetwork }
        delay(100)
        assertEquals("모바일 데이터를 쓰면 안 됨", 0, mega.commands.size)

        mega.bytesPerSecond = 500_000
        connectivity.value = Connectivity.UNMETERED
        queue.await("받는 중") { it.items.single().state == ItemState.DOWNLOADING && !it.waitingForNetwork }
        connectivity.value = Connectivity.OFFLINE
        queue.await("끊기면 대기") { it.items.single().state == ItemState.QUEUED && it.waitingForNetwork }
        mega.bytesPerSecond = 0
        connectivity.value = Connectivity.UNMETERED
        assertNull(queue.awaitAll(ItemState.COMPLETED).items.single().error)
    }

    @Test
    fun `waits until the quota recovers`() = runBlocking {
        mega.onDownload = { MockResponse.Builder().code(509).addHeader("X-MEGA-Time-Left", "3600").build() }
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(mega.addFile("a.bin", Noise(200_000)), mega.addFile("b.bin", Noise(200_000)))))
        val blocked = queue.await("한도 초과") { it.wakeAt != null && !it.isBusy }
        assertEquals(clock.get() + 3_600_000, blocked.quotaUntil)
        assertEquals(blocked.quotaUntil, blocked.wakeAt)
        assertTrue(blocked.items.all { it.state == ItemState.QUEUED && it.error == null })
        assertTrue(blocked.hasPending)
        assertEquals(1, events.count { it is QueueEvent.QuotaExceeded })

        mega.onDownload = { null }
        val requests = mega.downloads.size
        clock.addAndGet(3_500_000)
        queue.wake()
        delay(100)
        assertEquals("아직 기다려야 함", requests, mega.downloads.size)
        clock.addAndGet(100_000)
        queue.wake()
        assertNull(queue.awaitAll(ItemState.COMPLETED).quotaUntil)
    }

    @Test
    fun `retries temporary errors later and gives up on permanent ones`() = runBlocking {
        val queue = newQueue()
        queue.start()
        mega.onDownload = { MockResponse(code = 503) }
        queue.add(AddRequest(links(mega.addFile("a.bin", Noise(100_000)))))
        val failed = queue.await("오류") { it.items.single().state == ItemState.ERROR }
        assertEquals(ErrorCode.SERVER, failed.items.single().error?.code)
        assertEquals("처음에는 1분 뒤", clock.get() + 60_000, failed.items.single().error?.retryAt)
        assertTrue(failed.hasPending)
        clock.addAndGet(60_000)
        queue.wake()
        val again = queue.await("두 번째 오류") { it.items.single().failures == 2 && it.items.single().state == ItemState.ERROR }
        assertEquals("간격이 늘어난다", clock.get() + 120_000, again.items.single().error?.retryAt)
        mega.onDownload = { null }
        clock.addAndGet(120_000)
        queue.wake()
        queue.awaitAll(ItemState.COMPLETED)

        val gone = LinkParser.parseOne(mega.addFile("b.bin", Noise(1)))!!.copy(id = "xxxxxxxx")
        queue.add(AddRequest(listOf(gone)))
        val missing = queue.await("없는 링크") { state -> state.items.any { it.state == ItemState.ERROR } }
        assertEquals(ErrorCode.LINK_NOT_FOUND, missing.items.last().error?.code)
        assertNull(missing.items.last().error?.retryAt)
        assertFalse(missing.hasPending)
    }

    @Test
    fun `keeps a damaged file until the user decides`() = runBlocking {
        val content = Noise(300_000)
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(mega.addFile("a.bin", content, breakMac = true)), subfolder = false))
        val damaged = queue.await("손상 감지") { it.items.single().state == ItemState.ERROR }.items.single()
        assertEquals(ErrorCode.INTEGRITY, damaged.error?.code)
        assertNull(damaged.error?.retryAt)
        assertEquals(listOf("a.bin.part"), tree())

        // 다시 시도하면 처음부터 새로 받는다.
        val sent = mega.bytesSent.get()
        queue.resume(setOf(damaged.id))
        queue.await("다시 받아도 손상") { mega.bytesSent.get() >= sent + 300_000 && it.items.single().state == ItemState.ERROR }

        queue.accept(damaged.id)
        queue.awaitAll(ItemState.COMPLETED)
        assertEquals(listOf("a.bin"), tree())
        assertContent(content, File(downloads, "a.bin"))

        // 검사를 꺼 두면 그대로 완료된다.
        settings.value = Settings(verifyIntegrity = false)
        queue.add(AddRequest(links(mega.addFile("b.bin", content, breakMac = true)), subfolder = false))
        queue.awaitAll(ItemState.COMPLETED)
        Unit
    }

    @Test
    fun `removing deletes partial files and empty folders only`() = runBlocking {
        mega.bytesPerSecond = 500_000
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(mega.addFolder("폴더", mapOf("안/큰.bin" to Noise(3_000_000), "작은.txt" to Noise(10))))))
        queue.await("작은 파일 완료") { s -> s.items.count() == 2 && s.items.any { it.state == ItemState.COMPLETED } }
        val big = queue.state.value.items.first { it.name == "큰.bin" }
        queue.awaitProgress(big.id, 100_000)
        assertTrue("폴더/안/큰.bin.part" in tree())
        queue.remove(setOf(big.id), deleteFiles = false)
        withTimeout(5.seconds) { while ("폴더/안/" in tree()) delay(10) }
        assertEquals(listOf("폴더/", "폴더/작은.txt"), tree())

        val small = queue.state.value.items.single()
        queue.remove(setOf(small.id), deleteFiles = true)
        withTimeout(5.seconds) { while (tree().isNotEmpty()) delay(10) }
        assertTrue(downloads.isDirectory)
        assertTrue(queue.state.value.packages.isEmpty())
    }

    @Test
    fun `clearing completed items leaves the files`() = runBlocking {
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(mega.addFile("a.bin", Noise(10)), "https://mega.nz/file/AbCd1234")))
        queue.await("완료") { state -> state.items.any { it.state == ItemState.COMPLETED } }
        queue.clearCompleted()
        queue.await("정리") { it.items.count() == 1 }
        assertEquals(listOf("a/", "a/a.bin"), tree())
    }

    @Test
    fun `restart discards what was received`() = runBlocking {
        mega.bytesPerSecond = 1_000_000
        val content = Noise(2_000_000)
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(mega.addFile("a.bin", content))))
        val id = queue.state.value.items.single().id
        queue.awaitProgress(id, 500_000)
        mega.bytesPerSecond = 0
        mega.downloads.clear()
        queue.restart(setOf(id))
        queue.awaitAll(ItemState.COMPLETED)
        assertEquals("처음부터 다시 받아야 함", 0, mega.downloads.minOf { it.start })
        assertContent(content, File(downloads, "a/a.bin"))
        assertEquals(listOf("a/", "a/a.bin"), tree())
    }

    @Test
    fun `moves packages and items`() = runBlocking {
        val queue = newQueue()
        val ids = List(3) { index ->
            queue.add(AddRequest(links(mega.addFile("$index", Noise(1)), mega.addFile("$index-b", Noise(1))), name = "$index")).packageId!!
        }
        suspend fun order() = queue.run { flush(); state.value.packages.map { it.name } }
        queue.movePackage(ids[2], MoveTo.TOP)
        assertEquals(listOf("2", "0", "1"), order())
        queue.movePackage(ids[2], MoveTo.DOWN)
        assertEquals(listOf("0", "2", "1"), order())
        queue.movePackage(ids[1], MoveTo.UP)
        queue.movePackage(ids[1], MoveTo.UP)
        queue.movePackage(ids[1], MoveTo.UP)
        assertEquals(listOf("1", "0", "2"), order())
        queue.movePackage(ids[1], MoveTo.BOTTOM)
        assertEquals(listOf("0", "2", "1"), order())
        val items = queue.state.value.packages[0].items.map { it.id }
        queue.moveItem(items[1], MoveTo.UP)
        queue.flush()
        assertEquals(items.reversed(), queue.state.value.packages[0].items.map { it.id })
    }

    private fun splitZip(password: String): List<File> {
        val source = temporary.newFile("내용.bin").apply { writeBytes(Noise(200_000).open().readBytes()) }
        val zip = ZipFile(File(temporary.root, "자료.zip"), password.toCharArray())
        val parameters = ZipParameters().apply {
            isEncryptFiles = true
            encryptionMethod = EncryptionMethod.AES
        }
        zip.createSplitZipFile(listOf(source), parameters, true, 70_000)
        return zip.splitZipFiles
    }

    @Test
    fun `extracts a split archive once every part has arrived`() = runBlocking {
        val parts = splitZip("비밀 1")
        assertTrue("분할되어야 함: $parts", parts.size >= 3)
        val urls = parts.map { mega.addFile(it.name, Bytes(it.readBytes())) }
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(*urls.toTypedArray()), name = "묶음", extract = true, password = "틀린 암호"))
        val failed = queue.await("틀린 암호") { state -> state.items.any { it.extraction == ExtractResult.WRONG_PASSWORD } }
        val archive = failed.items.single { it.extraction != ExtractResult.NONE }
        assertEquals("자료.zip", archive.name)
        assertEquals("실패하면 풀던 폴더를 남기지 않는다", parts.map { "묶음/${it.name}" }.sorted(), tree().filter { it != "묶음/" })

        settings.value = Settings(deleteArchives = true)
        queue.extract(archive.id, "비밀 1")
        queue.await("성공") { it.item(archive.id)?.extraction == ExtractResult.DONE }
        assertEquals(listOf("묶음/", "묶음/자료/", "묶음/자료/내용.bin"), tree())
        assertContent(Noise(200_000), File(downloads, "묶음/자료/내용.bin"))
        assertNotNull(events.filterIsInstance<QueueEvent.Extracted>().singleOrNull())
    }

    @Test
    fun `extracts every archive when only the extensions differ`() = runBlocking {
        settings.value = Settings(deleteArchives = true)
        val archives = listOf("plain.tar.gz", "plain.tar.xz", "plain.zip").associateWith { name ->
            File(checkNotNull(javaClass.getResource(if (name == "plain.zip") "/archives/cp949.zip" else "/archives/$name")).toURI())
        }
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(*archives.map { (name, file) -> mega.addFile(name, Bytes(file.readBytes())) }.toTypedArray()), name = "묶음", extract = true))
        queue.await("모두 풀림") { state -> state.items.any() && state.items.all { it.extraction == ExtractResult.DONE } }
        queue.flush()
        assertEquals(listOf("plain", "plain (2)", "plain (3)"), File(downloads, "묶음").list().orEmpty().sorted())
    }

    @Test
    fun `resumes an extraction that was interrupted by a kill`() = runBlocking {
        val parts = splitZip("x")
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(*parts.map { mega.addFile(it.name, Bytes(it.readBytes())) }.toTypedArray()), name = "묶음", password = "x"))
        queue.awaitAll(ItemState.COMPLETED)
        queue.flush()
        kill()
        // 압축을 풀던 중에 죽은 것처럼 저장 파일을 고친다.
        val saved = File(stateFolder, "queue.json")
        val archive = saved.readText()
        val marked = archive.replace(Regex("(\"name\":\"자료\\.zip\"[^}]*?)\"state\":\"COMPLETED\""), "$1\"state\":\"EXTRACTING\"")
        assertTrue("상태를 바꾸지 못함: $archive", marked != archive)
        saved.writeText(marked)
        val second = newQueue()
        second.await("이어서 압축 해제") { state -> state.items.any { it.extraction == ExtractResult.DONE } }
        assertTrue("묶음/자료/내용.bin" in tree())
    }

    @Test
    fun `applies the speed limit to all downloads together`() = runBlocking {
        settings.value = Settings(speedLimitKb = 1000)
        val queue = newQueue()
        queue.add(AddRequest(links(*Array(3) { mega.addFile("$it.bin", Noise(512_000, it.toLong())) })))
        queue.await("이름 확인") { state -> state.items.all { it.name != null } }
        val began = System.nanoTime()
        queue.start()
        queue.awaitAll(ItemState.COMPLETED)
        val seconds = (System.nanoTime() - began) / 1e9
        assertTrue("${seconds}초", seconds in 1.2..3.0)
    }

    @Test
    fun `never logs keys`() = runBlocking {
        val url = mega.addFile("a.bin", Noise(10))
        val queue = newQueue()
        queue.start()
        queue.add(AddRequest(links(url, "https://mega.nz/file/xxxxxxxx#${"A".repeat(43)}")))
        queue.await("끝") { state -> state.items.none { it.isActive || it.state == ItemState.QUEUED } }
        val text = log.entries.value.joinToString("\n") { it.message }
        assertFalse(text, url.substringAfter('#') in text || "AAAAAAAA" in text)
    }
}
