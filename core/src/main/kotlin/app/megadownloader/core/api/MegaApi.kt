package app.megadownloader.core.api

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.crypto.FileKey
import app.megadownloader.core.crypto.MegaCrypto
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.link.MegaLink.Kind
import app.megadownloader.core.util.FileNames
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 링크가 가리키는 파일의 정보. [link]에는 다운로드에 필요한 키가 채워져 있다. */
data class RemoteFile(
    val link: MegaLink,
    val name: String,
    val size: Long,
    /** 폴더 링크 안에서의 상대 경로. `/`로 구분하며 최상위는 빈 문자열. */
    val path: String = "",
)

data class RemoteFolder(val name: String, val files: List<RemoteFile>)

/** 실제로 데이터를 받을 임시 주소. */
data class DownloadTicket(val file: RemoteFile, val url: String)

/** 계정 없이 공개 링크만 다루는 MEGA API 클라이언트. */
class MegaApi(
    private val client: () -> OkHttpClient,
    private val endpoint: String = "https://g.api.mega.co.nz",
    /** 평문 HTTP 주소를 받으면 HTTPS로 바꾼다. 로컬 모의 서버를 쓰는 테스트에서만 끈다. */
    private val requireHttps: Boolean = true,
    private val retryDelay: Duration = 1.seconds,
) {
    private val sequence = AtomicInteger(Random.nextInt(1, 1_000_000_000))
    private val permits = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val crypters = CrypterApi(client, requireHttps)

    /** 파일 하나의 이름과 크기를 조회한다. */
    suspend fun fileInfo(link: MegaLink): RemoteFile = when (link.kind) {
        Kind.FILE, Kind.FOLDER_FILE -> {
            val resolved = withNodeKey(link)
            describe(resolved, requestFile(resolved, withUrl = false))
        }
        Kind.CRYPTER -> crypters.fileInfo(link)
        Kind.FOLDER -> throw MegaException(ErrorCode.UNSUPPORTED, "폴더 링크")
    }

    /** 다운로드 주소를 새로 발급받는다. 주소는 일정 시간이 지나면 만료된다. */
    suspend fun ticket(link: MegaLink): DownloadTicket {
        if (link.kind == Kind.CRYPTER) return crypters.ticket(link)
        val resolved = withNodeKey(link)
        val response = requestFile(resolved, withUrl = true)
        val file = describe(resolved, response)
        val url = (response.g as? JsonPrimitive)?.contentOrNull
        if (url == null || !url.startsWith("http")) {
            // 전송 한도를 넘기면 주소 대신 남은 시간만 오기도 한다.
            val wait = response.tl?.longOrNull
            throw if (wait != null && wait > 0) {
                MegaException(ErrorCode.QUOTA_EXCEEDED, "tl=$wait", retryAfterSeconds = wait)
            } else {
                MegaException(ErrorCode.TEMPORARILY_UNAVAILABLE, "다운로드 주소 없음")
            }
        }
        return DownloadTicket(file, secure(url, requireHttps))
    }

    /** 폴더 링크의 모든 파일을 하위 폴더까지 펼쳐서 돌려준다. */
    suspend fun folder(link: MegaLink): RemoteFolder {
        val folderKey = Base64Url.decode(link.key ?: throw MegaException(ErrorCode.KEY_MISSING))
        if (folderKey.size != MegaLink.FOLDER_KEY_SIZE) throw MegaException(ErrorCode.KEY_INVALID, "폴더 키 길이 ${folderKey.size}")

        val command = buildJsonObject {
            put("a", "f")
            put("c", 1)
            put("ca", 1)
            put("r", 1)
        }
        val nodes = call(command, link.id, FolderResponse.serializer()) { it.e }.f
        if (nodes.isEmpty()) throw MegaException(ErrorCode.LINK_NOT_FOUND, "빈 응답")

        val decoded = nodes.mapNotNull { decodeNode(it, folderKey) }
        // 이름을 하나도 풀지 못했다면 폴더 키가 틀린 것이다.
        if (decoded.isEmpty()) throw MegaException(ErrorCode.KEY_INVALID, "노드 ${nodes.size}개 복호화 실패")

        val byHandle = decoded.associateBy { it.handle }
        val root = findRoot(nodes)
        val start = link.node ?: root
        if (link.node != null && byHandle[link.node]?.isFolder != true) {
            throw MegaException(ErrorCode.LINK_NOT_FOUND, "하위 폴더 ${link.node}")
        }

        val files = decoded.filter { !it.isFolder }.mapNotNull { node ->
            val path = relativePath(node, start, root, byHandle) ?: return@mapNotNull null
            RemoteFile(
                link = MegaLink(
                    kind = Kind.FOLDER_FILE,
                    id = link.id,
                    node = node.handle,
                    key = node.key,
                    folderKey = link.key,
                    hidden = link.hidden,
                ),
                name = node.name,
                size = node.size,
                path = path,
            )
        }.sortedWith(compareBy({ it.path.lowercase() }, { it.name.lowercase() }))

        return RemoteFolder(name = byHandle[start]?.name ?: link.id, files = files)
    }

    private class Node(
        val handle: String,
        val parent: String,
        val isFolder: Boolean,
        val name: String,
        val key: String,
        val size: Long,
    )

    private fun decodeNode(node: NodeResponse, folderKey: ByteArray): Node? {
        if (node.t != 0 && node.t != 1) return null
        // k는 "소유자:키"가 여러 개 이어진 형태일 수 있고, 그중 폴더 키로 풀리는 것을 찾아야 한다.
        for (part in node.k.split('/')) {
            val encrypted = Base64Url.decode(part.substringAfter(':', ""))
            if (encrypted.size != MegaLink.FOLDER_KEY_SIZE && encrypted.size != FileKey.SIZE) continue
            val key = MegaCrypto.decryptNodeKey(encrypted, folderKey)
            val name = MegaCrypto.decryptName(Base64Url.decode(node.a), key) ?: continue
            return Node(node.h, node.p, node.t == 1, name, Base64Url.encode(key), node.s)
        }
        return null
    }

    /** 공유 폴더 자신은 핸들이 키 목록의 소유자와 같다. 찾지 못하면 부모가 목록에 없는 폴더로 본다. */
    private fun findRoot(nodes: List<NodeResponse>): String? {
        nodes.firstOrNull { node -> node.t == 1 && node.k.split('/').any { it.substringBefore(':') == node.h } }
            ?.let { return it.h }
        val handles = nodes.mapTo(HashSet()) { it.h }
        return nodes.firstOrNull { it.t == 1 && it.p !in handles }?.h
    }

    /** [start] 폴더를 기준으로 한 경로. 그 아래에 있지 않으면 null. */
    private fun relativePath(node: Node, start: String?, root: String?, byHandle: Map<String, Node>): String? {
        val segments = ArrayDeque<String>()
        var parent = node.parent
        var depth = 0
        while (parent != start) {
            val folder = byHandle[parent] ?: return if (start == null || start == root) segments.joinToString("/") else null
            segments.addFirst(FileNames.sanitize(folder.name))
            parent = folder.parent
            if (++depth > MAX_DEPTH) return null
        }
        return segments.joinToString("/")
    }

    /** `folder/ID#KEY/file/HANDLE` 링크에는 파일 키가 없으므로 폴더 목록에서 찾아 채운다. */
    private suspend fun withNodeKey(link: MegaLink): MegaLink {
        if (link.kind != Kind.FOLDER_FILE || FileKey.parse(link.key) != null) return link
        val folderKey = link.folderKey ?: throw MegaException(ErrorCode.KEY_MISSING)
        val parent = MegaLink(Kind.FOLDER, id = link.id, key = folderKey, hidden = link.hidden)
        return folder(parent).files.firstOrNull { it.link.node == link.node }?.link
            ?: throw MegaException(ErrorCode.LINK_NOT_FOUND, "파일 ${link.node}")
    }

    private suspend fun requestFile(link: MegaLink, withUrl: Boolean): FileResponse {
        if (link.key.isNullOrEmpty()) throw MegaException(ErrorCode.KEY_MISSING)
        if (FileKey.parse(link.key) == null) throw MegaException(ErrorCode.KEY_INVALID, "키 길이 ${link.key.length}")
        val inFolder = link.kind == Kind.FOLDER_FILE
        val command = buildJsonObject {
            put("a", "g")
            if (withUrl) put("g", 1)
            // 2는 HTTPS 다운로드 주소를 달라는 뜻이다.
            put("ssl", 2)
            if (inFolder) put("n", link.node) else put("p", link.id)
        }
        return call(command, if (inFolder) link.id else null, FileResponse.serializer()) { it.e }
    }

    private fun describe(link: MegaLink, response: FileResponse): RemoteFile {
        if (response.s < 0) throw MegaException(ErrorCode.SERVER, "파일 크기 없음")
        val name = MegaCrypto.decryptName(Base64Url.decode(response.at), Base64Url.decode(link.key.orEmpty()))
            ?: throw MegaException(ErrorCode.KEY_INVALID, "속성 복호화 실패")
        return RemoteFile(link, name, response.s)
    }

    private sealed interface Reply {
        class Body(val text: String) : Reply
        class Challenge(val header: String) : Reply
        class Failure(val status: Int) : Reply
    }

    private suspend fun <T> call(
        command: JsonObject,
        folderId: String?,
        serializer: KSerializer<T>,
        errorOf: (T) -> JsonElement?,
    ): T = permits.withPermit {
        val url = "$endpoint/cs?id=${sequence.incrementAndGet()}" + (folderId?.let { "&n=$it" } ?: "")
        val body = "[$command]"
        var hashcash: String? = null
        var failure = MegaException(ErrorCode.NETWORK)

        for (attempt in 0 until MAX_ATTEMPTS) {
            if (attempt > 0 && hashcash == null) delay(backoff(attempt))
            val reply = try {
                send(url, body, hashcash)
            } catch (e: IOException) {
                currentCoroutineContextEnsureActive()
                failure = MegaException(ErrorCode.NETWORK, e.toString(), cause = e)
                hashcash = null
                continue
            }
            hashcash = null
            when (reply) {
                is Reply.Challenge -> {
                    hashcash = solve(reply.header)
                        ?: throw MegaException(ErrorCode.UNSUPPORTED, "해시캐시 형식: ${reply.header.take(40)}")
                    failure = MegaException(ErrorCode.TEMPORARILY_UNAVAILABLE, "HTTP 402")
                }
                is Reply.Failure -> failure = MegaException(ErrorCode.SERVER, "API HTTP ${reply.status}")
                is Reply.Body -> {
                    val text = reply.text.trim()
                    val number = text.removeSurrounding("[", "]").toIntOrNull()
                    if (number != null) {
                        failure = MegaException.fromApi(number)
                        // -3은 "잠시 뒤 다시"라는 뜻이라 그대로 재시도하면 된다.
                        if (number == E_AGAIN) continue
                        throw failure
                    }
                    val value = try {
                        JSON.decodeFromString(ListSerializer(serializer), text).first()
                    } catch (e: SerializationException) {
                        throw MegaException(ErrorCode.SERVER, "해석할 수 없는 응답: ${text.take(80)}", cause = e)
                    } catch (e: NoSuchElementException) {
                        throw MegaException(ErrorCode.SERVER, "빈 응답", cause = e)
                    }
                    (errorOf(value) as? JsonPrimitive)?.intOrNull?.takeIf { it < 0 }?.let { throw MegaException.fromApi(it) }
                    return@withPermit value
                }
            }
        }
        throw failure
    }

    private suspend fun send(url: String, body: String, hashcash: String?): Reply {
        val request = Request.Builder().url(url)
            .header("User-Agent", HttpClients.USER_AGENT)
            .apply { if (hashcash != null) header("X-Hashcash", hashcash) }
            .post(body.toRequestBody(JSON_TYPE))
            .build()
        return client().execute(request, Dispatchers.IO) { _, response ->
            val challenge = response.header("X-Hashcash")
            when {
                challenge != null -> Reply.Challenge(challenge)
                response.isSuccessful -> Reply.Body(response.body.string())
                else -> Reply.Failure(response.code)
            }
        }
    }

    /** 작업 증명은 CPU를 쓰는 탐색이라 여러 스레드로 나눠 푼다. */
    private suspend fun solve(challenge: String): String? = coroutineScope {
        val workers = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        val answer = AtomicReference<String?>()
        val jobs = List(workers) { index ->
            launch(Dispatchers.Default) {
                MegaCrypto.solveHashcash(challenge, start = index, step = workers) { answer.get() != null || !isActive }
                    ?.let { answer.compareAndSet(null, it) }
            }
        }
        jobs.forEach { it.join() }
        ensureActive()
        answer.get()
    }

    private fun backoff(attempt: Int): Duration =
        (retryDelay * (1 shl (attempt - 1))) + Random.nextInt(0, 250).milliseconds

    @Serializable
    private data class FileResponse(
        val s: Long = -1,
        val at: String = "",
        val g: JsonElement? = null,
        val tl: JsonPrimitive? = null,
        val e: JsonElement? = null,
    )

    @Serializable
    private data class FolderResponse(val f: List<NodeResponse> = emptyList(), val e: JsonElement? = null)

    @Serializable
    private data class NodeResponse(
        val h: String,
        val p: String = "",
        val t: Int = 0,
        val a: String = "",
        val k: String = "",
        val s: Long = 0,
    )

    companion object {
        private const val E_AGAIN = -3
        private const val MAX_ATTEMPTS = 6
        private const val MAX_CONCURRENT_REQUESTS = 4
        private const val MAX_DEPTH = 64
        internal val JSON_TYPE = "application/json".toMediaType()
        internal val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun secure(url: String, requireHttps: Boolean): String =
            if (requireHttps && url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
    }
}

private suspend fun currentCoroutineContextEnsureActive() = kotlinx.coroutines.currentCoroutineContext().ensureActive()
