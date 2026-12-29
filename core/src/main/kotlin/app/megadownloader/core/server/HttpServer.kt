package app.megadownloader.core.server

import app.megadownloader.core.util.EventLog
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HttpRequest(
    val method: String,
    /** 퍼센트 인코딩을 푼 경로. */
    val path: String,
    val query: Map<String, String>,
    /** 이름은 모두 소문자다. */
    val headers: Map<String, String>,
    val body: ByteArray,
    val remote: InetAddress,
) {
    fun cookie(name: String): String? = headers["cookie"]?.split(';')
        ?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
}

class HttpResponse(
    val status: Int,
    val headers: List<Pair<String, String>> = emptyList(),
    /** 본문 길이. 이만큼 쓰지 못하고 끝나면 연결이 끊긴 것으로 보인다. */
    val length: Long = 0,
    val write: (OutputStream) -> Unit = {},
) {
    companion object {
        fun of(status: Int, type: String, body: ByteArray, headers: List<Pair<String, String>> = emptyList()) =
            HttpResponse(status, headers + ("Content-Type" to type), body.size.toLong()) { it.write(body) }

        fun text(status: Int, message: String) =
            of(status, "text/plain; charset=utf-8", message.toByteArray(Charsets.UTF_8))
    }
}

/**
 * 앱 안에서만 쓰는 작은 HTTP 서버. 요청 하나를 처리하면 연결을 닫는다.
 *
 * 동영상 재생기와 웹 브라우저가 보내는 평범한 요청만 이해하면 되므로 일부러 단순하게 두었다.
 */
class HttpServer(
    address: InetAddress,
    port: Int,
    private val name: String,
    private val log: EventLog,
    private val handler: (HttpRequest) -> HttpResponse,
) : Closeable {
    private val socket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(address, port))
    }
    private val clients: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
    private val threadNumber = AtomicInteger()
    private val pool = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue()) { task ->
        Thread(task, "$name-${threadNumber.incrementAndGet()}").apply { isDaemon = true }
    }

    private val acceptor = Thread({ accept() }, "$name-accept").apply { isDaemon = true }

    val port: Int get() = socket.localPort

    init {
        acceptor.start()
    }

    override fun close() {
        socket.close()
        clients.forEach { it.closeQuietly() }
        pool.shutdown()
        // 접속을 기다리던 스레드가 빠져나와야 포트가 풀린다. 그 전에 같은 포트로 다시 켜면 "이미 사용 중"으로 실패한다.
        acceptor.join(CLOSE_TIMEOUT_MILLIS)
    }

    private fun accept() {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                if (socket.isClosed) return
                // 열린 파일이 너무 많을 때처럼 곧 풀릴 수 있는 오류에서 CPU를 태우지 않는다.
                Thread.sleep(100)
                continue
            }
            clients += client
            try {
                pool.execute {
                    try {
                        serve(client)
                    } catch (_: IOException) {
                        // 재생기가 탐색하면서 연결을 끊는 것은 흔한 일이다.
                    } catch (e: RuntimeException) {
                        // 여기서 놓치면 요청 하나 때문에 앱 전체가 죽는다.
                        log.error("$name 서버: 응답 중 오류", e)
                    } finally {
                        client.closeQuietly()
                        clients -= client
                    }
                }
            } catch (_: RejectedExecutionException) {
                client.closeQuietly()
                clients -= client
            }
        }
    }

    private fun serve(client: Socket) {
        client.soTimeout = READ_TIMEOUT_MILLIS
        client.tcpNoDelay = true
        val output = BufferedOutputStream(client.getOutputStream(), 16 * 1024)
        val request = try {
            read(client.getInputStream(), client.inetAddress) ?: return
        } catch (e: BadRequestException) {
            send(output, HttpResponse.text(e.status, e.message.orEmpty()), head = false)
            return
        }
        val response = try {
            handler(request)
        } catch (e: RuntimeException) {
            log.error("$name 서버: ${request.method} ${request.path.take(MAX_LOGGED_PATH)}", e)
            HttpResponse.text(500, "Internal error")
        }
        send(output, response, head = request.method == "HEAD")
    }

    private fun send(output: OutputStream, response: HttpResponse, head: Boolean) {
        val header = buildString {
            append("HTTP/1.1 ").append(response.status).append(' ').append(REASONS[response.status] ?: "Status").append("\r\n")
            for ((name, value) in response.headers) {
                append(name).append(": ").append(value.filter { it >= ' ' }).append("\r\n")
            }
            append("Content-Length: ").append(response.length).append("\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        if (!head && response.length > 0) response.write(output)
        output.flush()
    }

    private class BadRequestException(val status: Int, message: String) : IOException(message)

    private fun read(input: InputStream, remote: InetAddress): HttpRequest? {
        val head = readHead(input) ?: return null
        val lines = head.split("\r\n")
        val parts = lines[0].split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw BadRequestException(400, "Bad request")
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        if ("transfer-encoding" in headers) throw BadRequestException(411, "Length required")
        val length = headers["content-length"]?.let { it.toLongOrNull() ?: throw BadRequestException(400, "Bad length") } ?: 0
        if (length !in 0..MAX_BODY) throw BadRequestException(413, "Too large")
        val body = ByteArray(length.toInt())
        var filled = 0
        while (filled < body.size) {
            val count = input.read(body, filled, body.size - filled)
            if (count < 0) return null
            filled += count
        }
        val target = parts[1]
        return HttpRequest(
            method = parts[0],
            path = decode(target.substringBefore('?')) ?: throw BadRequestException(400, "Bad path"),
            query = parseForm(target.substringAfter('?', "")),
            headers = headers,
            body = body,
            remote = remote,
        )
    }

    /** 빈 줄이 나올 때까지 읽는다. 본문을 미리 삼키지 않도록 한 바이트씩 읽는다. */
    private fun readHead(input: InputStream): String? {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val value = input.read()
            if (value < 0) return null
            head.write(value)
            if (head.size() > MAX_HEAD) throw BadRequestException(431, "Header too large")
            matched = if (value == END_OF_HEAD[matched].code) matched + 1 else if (value == '\r'.code) 1 else 0
        }
        return head.toString("UTF-8").removeSuffix(END_OF_HEAD)
    }

    private fun Socket.closeQuietly() = try {
        close()
    } catch (_: IOException) {
    }

    companion object {
        private const val MAX_CONNECTIONS = 24
        private const val READ_TIMEOUT_MILLIS = 15_000
        private const val CLOSE_TIMEOUT_MILLIS = 1000L
        private const val MAX_HEAD = 16 * 1024
        private const val MAX_BODY = 1024L * 1024
        private const val MAX_LOGGED_PATH = 40
        private const val END_OF_HEAD = "\r\n\r\n"
        private val REASONS = mapOf(
            200 to "OK", 204 to "No Content", 206 to "Partial Content", 303 to "See Other",
            400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found",
            405 to "Method Not Allowed", 411 to "Length Required", 413 to "Payload Too Large",
            416 to "Range Not Satisfiable", 429 to "Too Many Requests", 431 to "Request Header Fields Too Large",
            500 to "Internal Server Error", 502 to "Bad Gateway", 503 to "Service Unavailable",
        )

        fun parseForm(text: String): Map<String, String> = text.split('&').filter { it.isNotEmpty() }.mapNotNull { pair ->
            val name = decode(pair.substringBefore('=').replace('+', ' ')) ?: return@mapNotNull null
            val value = decode(pair.substringAfter('=', "").replace('+', ' ')) ?: return@mapNotNull null
            name to value
        }.toMap()

        /** [URLDecoder]는 `+`를 공백으로 바꾸므로 경로를 풀 때는 막아 둔다. */
        private fun decode(text: String): String? = try {
            URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** `Range` 머리글 하나가 가리키는 구간. [end]는 포함하지 않는다. */
data class ByteRange(val start: Long, val end: Long) {
    companion object {
        /**
         * @return 범위 요청이 아니거나 알아볼 수 없으면 null
         * @throws IndexOutOfBoundsException 파일 밖을 가리킬 때
         */
        fun parse(header: String?, size: Long): ByteRange? {
            val match = PATTERN.matchEntire(header?.trim() ?: return null) ?: return null
            val (first, last) = match.destructured
            val range = when {
                first.isNotEmpty() -> {
                    val start = first.toLongOrNull() ?: throw IndexOutOfBoundsException()
                    val end = if (last.isEmpty()) size else minOf((last.toLongOrNull() ?: (size - 1)) + 1, size)
                    ByteRange(start, end)
                }
                last.isNotEmpty() -> ByteRange((size - (last.toLongOrNull() ?: size)).coerceAtLeast(0), size)
                else -> return null
            }
            if (range.start >= range.end) throw IndexOutOfBoundsException()
            return range
        }

        private val PATTERN = Regex("bytes=([0-9]*)-([0-9]*)")
    }
}
