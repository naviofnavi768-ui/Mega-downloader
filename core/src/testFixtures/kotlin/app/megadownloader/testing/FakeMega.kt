package app.megadownloader.testing

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.crypto.CtrCipher
import app.megadownloader.core.crypto.FileKey
import app.megadownloader.core.crypto.MegaCrypto
import app.megadownloader.core.crypto.MegaMac
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.BufferedSink

/** 평문 파일 내용. 큰 파일도 메모리에 올리지 않고 아무 위치에서나 읽을 수 있다. */
interface Content {
    val size: Long
    fun read(position: Long, target: ByteArray, offset: Int, length: Int)

    fun open(): InputStream = object : InputStream() {
        private var position = 0L
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= size) return -1
            val count = minOf(len.toLong(), size - position).toInt()
            this@Content.read(position, b, off, count)
            position += count
            return count
        }
    }
}

class Bytes(private val data: ByteArray) : Content {
    override val size: Long get() = data.size.toLong()
    override fun read(position: Long, target: ByteArray, offset: Int, length: Int) {
        data.copyInto(target, offset, position.toInt(), position.toInt() + length)
    }
}

/** 위치마다 값이 정해진 난수열. 조각이 하나라도 엉뚱한 자리에 쓰이면 바로 드러난다. */
class Noise(override val size: Long, private val seed: Long = 1) : Content {
    override fun read(position: Long, target: ByteArray, offset: Int, length: Int) {
        for (i in 0 until length) {
            val at = position + i
            target[offset + i] = (mix(at ushr 3) ushr ((at and 7) * 8).toInt()).toByte()
        }
    }

    private fun mix(index: Long): Long {
        var z = (index + seed) * -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }
}

/**
 * MEGA의 공개 링크 API와 다운로드 서버를 흉내 낸다.
 *
 * [onApi]와 [onDownload]로 응답을 가로채 오류, 전송 한도, 끊긴 연결 같은 상황을 만들 수 있다.
 */
class FakeMega(
    port: Int = 0,
    address: InetAddress = InetAddress.getByName("127.0.0.1"),
    /** 앱이 접속할 때 쓰는 이름. 에뮬레이터에서는 10.0.2.2가 호스트를 가리킨다. */
    private val publicHost: String = "127.0.0.1",
) : Closeable {
    class DownloadRequest(val handle: String, val start: Long, val end: Long, val number: Int)

    private class Entry(val name: String, val content: Content, val key: FileKey, val encryptedName: String)
    private class Folder(val publicHandle: String, val nodes: JsonArray, val files: Set<String>)

    private val server = MockWebServer()
    private val random = Random(20261224)
    private val entries = ConcurrentHashMap<String, Entry>()
    private val folders = ConcurrentHashMap<String, Folder>()
    private val tokens = ConcurrentHashMap<String, String>()
    private val downloadNumber = AtomicInteger()

    /** 값을 돌려주면 정상 처리 대신 그것이 응답이 된다. */
    @Volatile
    var onApi: (JsonObject) -> MockResponse? = { null }

    @Volatile
    var onDownload: (DownloadRequest) -> MockResponse? = { null }

    /** 연결 하나가 초당 보낼 수 있는 바이트 수. 0이면 제한하지 않는다. */
    @Volatile
    var bytesPerSecond: Long = 0

    val downloads = CopyOnWriteArrayList<DownloadRequest>()
    val commands = CopyOnWriteArrayList<JsonObject>()
    val bytesSent = AtomicLong()

    init {
        Logger.getLogger(MockWebServer::class.java.name).level = Level.WARNING
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.url.encodedPath == "/cs" -> api(request)
                request.url.encodedPath.startsWith("/dl/") -> download(request.url.pathSegments)
                else -> MockResponse(code = 404)
            }
        }
        server.start(address, port)
    }

    val endpoint: String = "http://$publicHost:${server.port}"

    fun addFile(name: String, content: Content, breakMac: Boolean = false): String {
        val handle = newHandle()
        val key = register(handle, name, content, breakMac)
        return "https://mega.nz/file/$handle#${key.encoded()}"
    }

    /** [files]의 열쇠는 `하위 폴더/파일 이름` 형태의 경로다. */
    fun addFolder(name: String, files: Map<String, Content>): String {
        val folderKey = random.nextBytes(16)
        val publicHandle = newHandle()
        val root = newHandle()
        val handles = HashMap<String, String>().apply { put("", root) }
        val contained = HashSet<String>()

        val nodes = buildJsonArray {
            fun addFolderNode(handle: String, parent: String, title: String) {
                val key = random.nextBytes(16)
                add(
                    buildJsonObject {
                        put("h", handle)
                        put("p", parent)
                        put("t", 1)
                        put("a", Base64Url.encode(MegaCrypto.encryptName(title, key)))
                        // 진짜 서버처럼 풀 수 없는 다른 소유자의 키도 앞에 섞어 둔다.
                        put("k", "ABCDEFGH:${Base64Url.encode(random.nextBytes(16))}/$root:${wrap(key, folderKey)}")
                    },
                )
            }

            fun folderHandle(path: String): String = handles.getOrPut(path) {
                val handle = newHandle()
                addFolderNode(handle, folderHandle(path.substringBeforeLast('/', "")), path.substringAfterLast('/'))
                handle
            }

            addFolderNode(root, "PARENT00", name)
            for ((path, content) in files) {
                val handle = newHandle()
                val title = path.substringAfterLast('/')
                val key = register(handle, title, content, breakMac = false)
                contained += handle
                val parent = folderHandle(path.substringBeforeLast('/', ""))
                add(
                    buildJsonObject {
                        put("h", handle)
                        put("p", parent)
                        put("t", 0)
                        put("a", entries.getValue(handle).encryptedName)
                        put("k", "$root:${wrap(Base64Url.decode(key.encoded()), folderKey)}")
                        put("s", content.size)
                    },
                )
            }
        }
        folders[publicHandle] = Folder(publicHandle, nodes, contained)
        return "https://mega.nz/folder/$publicHandle#${Base64Url.encode(folderKey)}"
    }

    /** 폴더 안의 하위 폴더나 파일의 핸들. */
    fun handlesIn(folderLink: String): Map<String, String> {
        val key = Base64Url.decode(folderLink.substringAfter('#'))
        val folder = folders.getValue(folderLink.substringAfter("folder/").substringBefore('#'))
        return folder.nodes.associate { node ->
            val fields = node.jsonObject
            val wrapped = (fields["k"] as JsonPrimitive).content.substringAfterLast(':')
            val nodeKey = MegaCrypto.decryptNodeKey(Base64Url.decode(wrapped), key)
            val name = MegaCrypto.decryptName(Base64Url.decode((fields["a"] as JsonPrimitive).content), nodeKey)
            name.orEmpty() to (fields["h"] as JsonPrimitive).content
        }
    }

    /** 지금까지 발급한 다운로드 주소를 모두 만료시킨다. */
    fun expireUrls() = tokens.clear()

    override fun close() = server.close()

    private fun register(handle: String, name: String, content: Content, breakMac: Boolean): FileKey {
        val aes = random.nextBytes(16)
        val nonce = random.nextBytes(8)
        val draft = compose(aes, nonce, ByteArray(8))
        val mac = requireNotNull(content.open().buffered(1 shl 16).use { MegaMac.compute(it, draft) })
        if (breakMac) mac[0] = (mac[0] + 1).toByte()
        val key = compose(aes, nonce, mac)
        val encryptedName = Base64Url.encode(MegaCrypto.encryptName(name, Base64Url.decode(key.encoded())))
        entries[handle] = Entry(name, content, key, encryptedName)
        return key
    }

    private fun compose(aes: ByteArray, nonce: ByteArray, mac: ByteArray): FileKey {
        val tail = nonce + mac
        return FileKey(ByteArray(16) { (aes[it].toInt() xor tail[it].toInt()).toByte() } + tail)
    }

    private fun wrap(key: ByteArray, folderKey: ByteArray): String {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(folderKey, "AES"))
        return Base64Url.encode(cipher.doFinal(key))
    }

    private fun newHandle(): String = Base64Url.encode(random.nextBytes(6))

    private fun api(request: RecordedRequest): MockResponse {
        val text = request.body?.utf8() ?: return number(-2)
        val command = (Json.parseToJsonElement(text) as JsonArray).first().jsonObject
        commands += command
        onApi(command)?.let { return it }
        val folder = request.url.queryParameter("n")?.let { folders[it] ?: return number(-9) }
        return when (command.text("a")) {
            "g" -> {
                val handle = command.text("p") ?: command.text("n") ?: return number(-2)
                val entry = entries[handle] ?: return number(-9)
                if (folder != null && handle !in folder.files) return number(-9)
                val body = buildJsonObject {
                    put("s", entry.content.size)
                    put("at", entry.encryptedName)
                    put("msd", 1)
                    put("tl", 0)
                    if (command.text("g") == "1") {
                        val token = newHandle() + newHandle()
                        tokens[token] = handle
                        put("g", "$endpoint/dl/$token")
                    }
                }
                json("[$body]")
            }
            "f" -> if (folder == null) number(-9) else json("""[{"f":${folder.nodes},"sn":"abc"}]""")
            else -> number(-2)
        }
    }

    private fun download(path: List<String>): MockResponse {
        val handle = tokens[path[1]] ?: return MockResponse(code = 403)
        val entry = entries.getValue(handle)
        val (start, last) = path[2].split('-').map { it.toLong() }
        val request = DownloadRequest(handle, start, last + 1, downloadNumber.incrementAndGet())
        downloads += request
        onDownload(request)?.let { return it }
        return MockResponse.Builder().code(200).addHeader("Content-Type", "application/octet-stream")
            .body(encrypted(handle, start, last + 1)).build()
    }

    /** [start]부터 [end] 앞까지의 암호문. [rate]는 이 응답만의 초당 바이트 수다. */
    fun encrypted(handle: String, start: Long, end: Long, rate: Long? = null): MockResponseBody {
        val entry = entries.getValue(handle)
        return object : MockResponseBody {
            override val contentLength: Long get() = end - start
            override fun writeTo(sink: BufferedSink) {
                val aligned = start / BLOCK * BLOCK
                val cipher = CtrCipher(entry.key, aligned)
                val buffer = ByteArray(16 * 1024)
                var position = aligned
                val began = System.nanoTime()
                while (position < end) {
                    val length = minOf(buffer.size.toLong(), entry.content.size - position).toInt()
                    entry.content.read(position, buffer, 0, length)
                    cipher.process(buffer, 0, length, last = position + length == entry.content.size)
                    val from = maxOf(start - position, 0).toInt()
                    val to = minOf(end - position, length.toLong()).toInt()
                    if (to > from) sink.write(buffer, from, to - from)
                    sink.flush()
                    bytesSent.addAndGet((to - from).coerceAtLeast(0).toLong())
                    position += length
                    pace(position - start, began, rate ?: bytesPerSecond)
                }
            }
        }
    }

    private fun pace(sent: Long, began: Long, rate: Long) {
        if (rate <= 0) return
        val due = began + (sent * 1e9 / rate).toLong()
        val wait = (due - System.nanoTime()) / 1_000_000
        if (wait > 0) Thread.sleep(wait)
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val BLOCK = 16

        fun number(value: Int): MockResponse = json(value.toString())

        fun json(text: String): MockResponse =
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(text).build()

        /** 작업 증명 문제. 답은 [isSolved]로 확인한다. */
        fun challenge(token: String, easiness: Int = 180): MockResponse =
            MockResponse.Builder().code(402).addHeader("X-Hashcash", "1:$easiness:1700000000:$token").build()

        /** 앱의 구현과 따로, 정의 그대로 계산한다: SHA-256(접두어 4바이트 + 토큰 262144번)의 앞 32비트가 기준 이하. */
        fun isSolved(answer: String?, token: String, easiness: Int = 180): Boolean {
            val parts = answer?.split(':') ?: return false
            if (parts.size != 3 || parts[0] != "1" || parts[1] != token) return false
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(Base64Url.decode(parts[2]).also { if (it.size != 4) return false })
            val unit = Base64Url.decode(token)
            repeat(262_144) { digest.update(unit) }
            val head = ByteBuffer.wrap(digest.digest()).int.toLong() and 0xFFFFFFFFL
            return head <= ((((easiness and 63) shl 1) + 1).toLong() shl ((easiness shr 6) * 7 + 3))
        }
    }
}
