package app.megadownloader.testing

import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.download.FileDownloader
import app.megadownloader.core.link.ContainerClient
import app.megadownloader.core.link.LinkResolver
import app.megadownloader.core.queue.AddRequest
import app.megadownloader.core.queue.Connectivity
import app.megadownloader.core.queue.DownloadQueue
import app.megadownloader.core.server.WebRemote
import app.megadownloader.core.settings.Settings
import app.megadownloader.core.settings.WebRemoteSettings
import app.megadownloader.core.util.EventLog
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod

/**
 * 진짜 MEGA 없이 앱을 시험하기 위한 서버. 받을 수 있는 가짜 링크들을 `이름=주소` 형태로 출력한다.
 *
 *     ./gradlew :core:devServer --args="8090 10.0.2.2"
 *
 * 둘째 인자는 앱이 이 서버에 접속할 때 쓰는 주소다. 에뮬레이터에서는 10.0.2.2가 이 컴퓨터를 가리킨다.
 * 그 뒤에 폴더 경로를 주면 그 안의 파일도 받을 수 있게 올린다. 재생을 시험할 동영상 같은 것에 쓴다.
 * `web`을 주면 웹 원격 제어 화면도 54322번 포트에 띄운다(비밀번호 `devpassword`).
 */
fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toInt() ?: 8090
    val mega = FakeMega(port, InetAddress.getByName("0.0.0.0"), args.getOrNull(1) ?: "10.0.2.2")
    val extras = args.drop(2)
    val files = extras.flatMap { File(it).listFiles().orEmpty().filter(File::isFile).sorted() }
    val links = samples(mega) + files.associate { it.name to mega.addFile(it.name, Local(it)) }
    links.forEach { (name, link) -> println("$name=$link") }
    if ("web" in extras) startWebRemote(mega, links)
    println("준비됨: ${mega.endpoint}")
    Thread.currentThread().join()
}

private class Local(file: File) : Content {
    private val input = RandomAccessFile(file, "r")
    override val size: Long = input.length()

    @Synchronized
    override fun read(position: Long, target: ByteArray, offset: Int, length: Int) {
        input.seek(position)
        input.readFully(target, offset, length)
    }
}

private fun samples(mega: FakeMega): Map<String, String> {
    val slow = mega.addFile("느린 파일.bin", Noise(60_000_000, seed = 2))
    val limited = mega.addFile("한도 초과.bin", Noise(3_000_000, seed = 3))
    val archive = archiveParts("secret1")
    val samples = linkedMapOf(
        "file" to mega.addFile("여름 휴가 영상.mp4", Noise(25_000_000)),
        "small" to mega.addFile("메모.txt", Bytes("안녕하세요\n".repeat(200).toByteArray())),
        "slow" to slow,
        "quota" to limited,
        "damaged" to mega.addFile("손상된 파일.bin", Noise(500_000, seed = 4), breakMac = true),
        "folder" to mega.addFolder(
            "사진 모음",
            mapOf(
                "안내.txt" to Bytes("사진 모음입니다.\n".toByteArray()),
                "2026/여름/바다.jpg" to Noise(2_300_000, seed = 5),
                "2026/여름/산.jpg" to Noise(1_800_000, seed = 6),
                "2026/가을/단풍.jpg" to Noise(3_100_000, seed = 7),
            ),
        ),
        "archive" to mega.addFolder("압축 자료", archive),
    )
    val slowHandle = handleOf(slow)
    val limitedHandle = handleOf(limited)
    var refused = false
    mega.onDownload = { request ->
        when (request.handle) {
            slowHandle -> MockResponse.Builder().code(200)
                .body(mega.encrypted(request.handle, request.start, request.end, rate = 150_000)).build()
            limitedHandle -> if (refused) null else {
                refused = true
                MockResponse.Builder().code(509).addHeader("X-MEGA-Time-Left", 60).build()
            }
            else -> null
        }
    }
    return samples
}

private fun handleOf(link: String) = link.substringAfter("/file/").substringBefore('#')

private fun archiveParts(password: String): Map<String, Content> {
    val folder = Files.createTempDirectory("megadownloader").toFile()
    try {
        val source = File(folder, "문서.bin").apply { writeBytes(Noise(700_000, seed = 8).open().readBytes()) }
        val parameters = ZipParameters().apply {
            isEncryptFiles = true
            encryptionMethod = EncryptionMethod.AES
        }
        ZipFile(File(folder, "자료.zip"), password.toCharArray()).use { zip ->
            zip.createSplitZipFile(listOf(source), parameters, true, 300_000)
        }
        return folder.listFiles().orEmpty().filter { it.name.startsWith("자료") }.sortedBy { it.name }
            .associate { it.name to Bytes(it.readBytes()) }
    } finally {
        folder.deleteRecursively()
    }
}

private fun startWebRemote(mega: FakeMega, links: Map<String, String>) {
    val folder = Files.createTempDirectory("megadownloader").toFile()
    Runtime.getRuntime().addShutdownHook(Thread { folder.deleteRecursively() })
    val clients = HttpClients()
    val log = EventLog()
    val queue = DownloadQueue(
        parentScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        api = MegaApi({ clients.client }, mega.endpoint, requireHttps = false),
        downloader = FileDownloader({ clients.client }),
        settings = MutableStateFlow(Settings()),
        connectivity = MutableStateFlow(Connectivity.UNMETERED),
        stateDirectory = File(folder, "state"),
        defaultDirectory = { File(folder, "downloads") },
        log = log,
    )
    val resolver = LinkResolver(ContainerClient({ clients.client })) { emptyList() }
    queue.open(autoStart = false)
    runBlocking {
        links.forEach { (_, link) -> queue.add(AddRequest(resolver.resolve(link).links)) }
        queue.start()
    }
    val web = WebRemote(queue, WebRemoteSettings(enabled = true, password = "devpassword"), log, resolver)
    println("웹 원격 제어: http://127.0.0.1:${web.port}")
}
