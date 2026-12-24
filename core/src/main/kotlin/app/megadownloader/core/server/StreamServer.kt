package app.megadownloader.core.server

import app.megadownloader.core.api.DownloadTicket
import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.api.RemoteFile
import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.crypto.CtrCipher
import app.megadownloader.core.crypto.FileKey
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.util.EventLog
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * MEGA의 파일을 받으면서 복호화해 동영상 재생기에 보통의 HTTP 파일처럼 보여 준다.
 *
 * 재생 주소에는 추측할 수 없는 토큰이 들어 있어, 주소를 받은 재생기만 접근할 수 있다.
 */
class StreamServer(
    private val api: MegaApi,
    private val client: () -> OkHttpClient,
    private val log: EventLog,
    port: Int,
    /** 다른 기기에서도 접속할 수 있게 한다. */
    lan: Boolean = false,
    private val retryMillis: Long = 1000,
) : Closeable {
    private class Source(val link: MegaLink) {
        val mutex = Mutex()
        var ticket: DownloadTicket? = null
        var issuedAt = 0L
    }

    private val sources = ConcurrentHashMap<String, Source>()
    private val server = HttpServer(
        address = if (lan) InetAddress.getByName("0.0.0.0") else InetAddress.getByName("127.0.0.1"),
        port = port,
        name = "stream",
        log = log,
        handler = ::handle,
    )

    val port: Int get() = server.port

    /** 마지막으로 재생기에 데이터를 보낸 시각([System.nanoTime]). 오래 쓰지 않으면 서버를 끄는 데 쓴다. */
    @Volatile
    var lastUsed: Long = System.nanoTime()
        private set

    /** 재생할 주소를 만든다. 접속하기 전에 이름과 크기를 확인하므로 잘못된 링크는 여기서 걸러진다. */
    suspend fun open(link: MegaLink, host: String = "127.0.0.1"): String {
        lastUsed = System.nanoTime()
        val existing = sources.entries.firstOrNull { it.value.link.identity == link.identity }
        val token = existing?.key ?: Base64Url.encode(ByteArray(16).also(SecureRandom()::nextBytes))
        val source = existing?.value ?: Source(link)
        val file = ticket(source).file
        sources[token] = source
        return "http://$host:$port/stream/$token/" + URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
    }

    override fun close() = server.close()

    private suspend fun ticket(source: Source, expired: String? = null): DownloadTicket = source.mutex.withLock {
        val current = source.ticket
        val fresh = System.nanoTime() - source.issuedAt < TICKET_LIFETIME_NANOS
        if (current != null && fresh && current.url != expired) return current
        api.ticket(source.link).also {
            source.ticket = it
            source.issuedAt = System.nanoTime()
        }
    }

    private fun handle(request: HttpRequest): HttpResponse {
        if (request.method != "GET" && request.method != "HEAD") return HttpResponse.text(405, "GET only")
        val segments = request.path.split('/')
        val source = segments.takeIf { it.getOrNull(1) == "stream" }?.getOrNull(2)?.let { sources[it] }
            ?: return HttpResponse.text(404, "Not found")
        lastUsed = System.nanoTime()
        val file = try {
            runBlocking { ticket(source) }.file
        } catch (e: MegaException) {
            log.error("재생 준비 실패: ${e.code} ${e.message}")
            return HttpResponse.text(502, e.code.name)
        }
        val range = try {
            ByteRange.parse(request.headers["range"], file.size)
        } catch (_: IndexOutOfBoundsException) {
            return HttpResponse(416, listOf("Content-Range" to "bytes */${file.size}"))
        }
        val start = range?.start ?: 0
        val end = range?.end ?: file.size
        val headers = buildList {
            add("Content-Type" to MimeTypes.of(file.name))
            add("Accept-Ranges" to "bytes")
            add("Cache-Control" to "no-store")
            add("Content-Disposition" to "inline; filename*=UTF-8''" + URLEncoder.encode(file.name, "UTF-8").replace("+", "%20"))
            if (range != null) add("Content-Range" to "bytes $start-${end - 1}/${file.size}")
        }
        return HttpResponse(if (range != null) 206 else 200, headers, end - start) { output ->
            relay(source, file, start, end, output)
        }
    }

    /** [start]부터 [end] 앞까지 복호화해 보낸다. MEGA 쪽 연결이 끊기면 그 자리부터 다시 잇는다. */
    private fun relay(source: Source, file: RemoteFile, start: Long, end: Long, output: OutputStream) {
        val key = FileKey.parse(file.link.key) ?: return
        var position = start
        var failures = 0
        while (position < end) {
            val before = position
            var url: String? = null
            try {
                url = runBlocking { ticket(source) }.url
                val aligned = position / CtrCipher.BLOCK * CtrCipher.BLOCK
                val request = Request.Builder().url("$url/$aligned-${end - 1}")
                    .header("User-Agent", HttpClients.USER_AGENT)
                    .header("Accept-Encoding", "identity")
                    .build()
                client().newCall(request).execute().use { response ->
                    if (response.code == 509) {
                        throw MegaException(ErrorCode.QUOTA_EXCEEDED, "HTTP 509")
                    }
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val length = response.body.contentLength()
                    if (length >= 0 && length != end - aligned) throw IOException("길이 불일치: $length")
                    decrypt(response.body.byteStream(), CtrCipher(key, aligned), aligned, position, end) { buffer, offset, count ->
                        // 재생기가 연결을 끊으면 더 받지 않도록 구분해서 알린다.
                        try {
                            output.write(buffer, offset, count)
                            output.flush()
                        } catch (e: IOException) {
                            throw ClientGoneException(e)
                        }
                        position += count
                        lastUsed = System.nanoTime()
                    }
                }
            } catch (_: ClientGoneException) {
                return
            } catch (e: MegaException) {
                log.error("재생 중단: ${e.code} ${e.message}")
                return
            } catch (e: IOException) {
                if (position > before) failures = 0
                if (++failures >= MAX_FAILURES) {
                    log.error("재생 중단: $e")
                    return
                }
                try {
                    runBlocking { ticket(source, expired = url) }
                } catch (_: MegaException) {
                    // 다음 반복에서 다시 시도하고, 계속 안 되면 위에서 포기한다.
                }
                Thread.sleep(retryMillis * failures)
            }
        }
    }

    private class ClientGoneException(cause: IOException) : RuntimeException(cause)

    private inline fun decrypt(
        input: InputStream,
        cipher: CtrCipher,
        aligned: Long,
        start: Long,
        end: Long,
        emit: (buffer: ByteArray, offset: Int, count: Int) -> Unit,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var position = aligned
        var filled = 0
        while (position < end) {
            val room = minOf((buffer.size - filled).toLong(), end - position - filled).toInt()
            val read = input.read(buffer, filled, room)
            if (read < 0) throw IOException("응답이 일찍 끝남")
            filled += read
            val last = position + filled == end
            val usable = if (last) filled else filled - filled % CtrCipher.BLOCK
            if (usable == 0) continue
            cipher.process(buffer, 0, usable, last)
            val skip = (start - position).coerceIn(0, usable.toLong()).toInt()
            if (usable > skip) emit(buffer, skip, usable - skip)
            buffer.copyInto(buffer, 0, usable, filled)
            position += usable
            filled -= usable
        }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val MAX_FAILURES = 5
        val TICKET_LIFETIME_NANOS = TimeUnit.MINUTES.toNanos(30)
    }
}
