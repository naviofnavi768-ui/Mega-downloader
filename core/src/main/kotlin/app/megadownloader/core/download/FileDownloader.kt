package app.megadownloader.core.download

import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.api.execute
import app.megadownloader.core.crypto.CtrCipher
import app.megadownloader.core.crypto.FileKey
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** 파일 하나를 받는 동안의 상태. 화면 갱신과 저장은 다른 스레드에서 이 값을 읽어 간다. */
class Transfer(
    val key: FileKey,
    val segments: Segments,
    val partFile: File,
    val connections: Int,
    val limiter: RateLimiter = RateLimiter(),
) {
    /** 디스크에 쓰기 전이라도 네트워크에서 받은 양. 속도 계산용이라 재시도분까지 포함한다. */
    val received = AtomicLong()
    val openConnections = AtomicInteger()

    @Volatile
    internal var channel: FileChannel? = null

    /**
     * 이어받을 때 쓸 상태를 돌려준다. 그 전에 해당 내용을 디스크까지 내려보내므로,
     * 전원이 갑자기 꺼져도 "받았다고 적혀 있지만 비어 있는" 구간이 생기지 않는다.
     */
    fun checkpoint(): List<SegmentState> {
        val snapshot = segments.snapshot()
        try {
            channel?.force(false)
        } catch (_: IOException) {
            // 그 사이 다운로드가 끝나 파일이 닫혔다. 닫을 때 이미 디스크에 썼다.
        }
        return snapshot
    }
}

/** 만료되면 다시 발급받을 수 있는 다운로드 주소. 여러 연결이 동시에 만료를 알아채도 한 번만 갱신한다. */
class RenewableUrl(initial: String, private val renew: suspend () -> String) {
    private val mutex = Mutex()

    @Volatile
    var current: String = initial
        private set

    suspend fun renewFrom(expired: String) = mutex.withLock {
        if (current == expired) current = renew()
    }
}

class FileDownloader(
    private val client: () -> OkHttpClient,
    /** 모든 다운로드의 속도 합을 제한한다. */
    val limiter: RateLimiter = RateLimiter(),
    private val dispatcher: CoroutineDispatcher = HttpClients.transferDispatcher,
    private val retryDelay: Duration = 1.seconds,
) {
    /**
     * 남은 구간을 모두 받는다. 취소되면 그때까지 받은 위치가 [Transfer.segments]에 남는다.
     *
     * @throws MegaException 더 진행할 수 없을 때
     */
    suspend fun download(transfer: Transfer, url: RenewableUrl) {
        try {
            val file = withContext(Dispatchers.IO) { openPart(transfer) }
            transfer.channel = file.channel
            try {
                // 한 연결이 구간을 내려놓는 순간 다른 연결이 "할 일 없음"으로 끝나면 구간이 남을 수 있다.
                while (!transfer.segments.isComplete) {
                    val workers = Workers(transfer.connections)
                    coroutineScope {
                        repeat(transfer.connections) {
                            launch { work(transfer, url, file.channel, workers) }
                        }
                    }
                }
                withContext(Dispatchers.IO) { storing { file.fd.sync() } }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { file.fd.sync() }
                    runCatching { file.close() }
                }
            }
        } catch (e: StorageException) {
            throw storageError(e.cause as IOException, transfer.partFile)
        }
    }

    private fun openPart(transfer: Transfer): RandomAccessFile = storing {
        transfer.partFile.parentFile?.mkdirs()
        val file = RandomAccessFile(transfer.partFile, "rw")
        try {
            if (file.length() != transfer.segments.size) file.setLength(transfer.segments.size)
        } catch (e: IOException) {
            file.close()
            throw e
        }
        file
    }

    /** 살아 있는 연결 수. 마지막 하나가 아니면 말썽인 연결은 조용히 물러나 나머지에 맡긴다. */
    private class Workers(private var active: Int) {
        /** 물러나도 되면 true. */
        @Synchronized
        fun giveUp(): Boolean = active > 1 && run { active--; true }

        @Synchronized
        fun finish() {
            active--
        }
    }

    private suspend fun work(transfer: Transfer, url: RenewableUrl, channel: FileChannel, workers: Workers) {
        while (true) {
            val segment = transfer.segments.claim() ?: return workers.finish()
            try {
                if (!receive(transfer, url, channel, segment, workers)) return
            } finally {
                transfer.segments.release(segment)
            }
        }
    }

    /** 구간 하나를 끝까지 받는다. 이 연결을 접기로 했으면 false. */
    private suspend fun receive(
        transfer: Transfer,
        url: RenewableUrl,
        channel: FileChannel,
        segment: Segments.Segment,
        workers: Workers,
    ): Boolean {
        val segments = transfer.segments
        var failures = 0
        while (true) {
            val from = segments.position(segment)
            val to = segments.end(segment)
            if (from >= to) return true

            val address = url.current
            val request = Request.Builder().url("$address/$from-${to - 1}")
                .header("User-Agent", HttpClients.USER_AGENT)
                // 압축이 끼어들면 범위와 길이가 어긋난다.
                .header("Accept-Encoding", "identity")
                .build()
            val failure: MegaException = try {
                client().execute(request, dispatcher) { call, response ->
                    transfer.openConnections.incrementAndGet()
                    try {
                        checkStatus(response, to - from)
                        copy(transfer, channel, segment, from, call, response.body.byteStream())
                    } finally {
                        transfer.openConnections.decrementAndGet()
                    }
                }
                continue
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                MegaException(ErrorCode.NETWORK, e.toString(), cause = e)
            } catch (e: MegaException) {
                e
            }

            if (failure.code == ErrorCode.QUOTA_EXCEEDED) throw failure
            // 조금이라도 받았다면 연결이 끊긴 것뿐이므로 처음부터 다시 센다.
            if (segments.position(segment) > from) failures = 0
            failures++
            if (failures >= LEAVE_AFTER && workers.giveUp()) return false
            if (failures >= FAIL_AFTER) throw failure
            if (failure is ExpiredUrlException) url.renewFrom(address)
            delay(retryDelay * (1 shl (failures - 1).coerceAtMost(5)) * Random.nextDouble(0.75, 1.25))
        }
    }

    private fun checkStatus(response: Response, expected: Long) {
        when (response.code) {
            200, 206 -> {
                // 범위를 무시하고 파일 전체를 보내면 엉뚱한 위치에 쓰게 된다.
                val length = response.body.contentLength()
                if (length >= 0 && length != expected) {
                    throw MegaException(ErrorCode.SERVER, "길이 불일치: $expected 요청, $length 응답")
                }
            }
            // 주소가 만료됐거나 다른 서버로 옮겨 갔다. 새 주소를 받으면 이어진다.
            403, 404, 410 -> throw ExpiredUrlException(response.code)
            509 -> throw MegaException(
                ErrorCode.QUOTA_EXCEEDED,
                "HTTP 509",
                retryAfterSeconds = response.header("X-MEGA-Time-Left")?.toLongOrNull(),
            )
            429 -> throw MegaException(ErrorCode.RATE_LIMITED, "HTTP 429")
            else -> throw MegaException(ErrorCode.SERVER, "HTTP ${response.code}")
        }
    }

    /** 응답을 복호화해 제자리에 쓴다. 구간이 도중에 줄어들면 거기까지만 받고 연결을 끊는다. */
    private fun copy(
        transfer: Transfer,
        channel: FileChannel,
        segment: Segments.Segment,
        from: Long,
        call: Call,
        input: InputStream,
    ) {
        val segments = transfer.segments
        val cipher = CtrCipher(transfer.key, from)
        val buffer = ByteArray(BUFFER_SIZE)
        var filled = 0
        var position = from
        var lastFlush = System.nanoTime()

        fun flush(length: Int, last: Boolean) {
            if (length == 0) return
            cipher.process(buffer, 0, length, last)
            write(channel, buffer, length, position)
            position += length
            segments.advance(segment, position)
            buffer.copyInto(buffer, 0, length, filled)
            filled -= length
            lastFlush = System.nanoTime()
        }

        try {
            while (true) {
                val end = segments.end(segment)
                val room = end - position - filled
                if (room <= 0) {
                    flush((end - position).coerceAtLeast(0).toInt(), last = true)
                    // 뒤쪽을 다른 연결에 넘겼다면 남은 응답은 버린다.
                    call.cancel()
                    return
                }
                val read = input.read(buffer, filled, minOf(room, (buffer.size - filled).toLong()).toInt())
                if (read < 0) throw IOException("응답이 일찍 끝남")
                filled += read
                transfer.received.addAndGet(read.toLong())
                transfer.limiter.acquire(read, call::isCanceled)
                limiter.acquire(read, call::isCanceled)

                if (position + filled == end) {
                    flush(filled, last = true)
                    if (segments.end(segment) == end) return
                } else if (filled >= FLUSH_SIZE || System.nanoTime() - lastFlush > FLUSH_INTERVAL_NANOS) {
                    flush(filled - filled % CtrCipher.BLOCK, last = false)
                }
            }
        } catch (e: IOException) {
            // 끊기기 직전까지 받은 온전한 블록은 살려 둔다.
            val usable = minOf(filled.toLong(), segments.end(segment) - position).coerceAtLeast(0).toInt()
            flush(usable - usable % CtrCipher.BLOCK, last = false)
            throw e
        }
    }

    private fun write(channel: FileChannel, buffer: ByteArray, length: Int, position: Long) = storing {
        val data = ByteBuffer.wrap(buffer, 0, length)
        var target = position
        while (data.hasRemaining()) target += channel.write(data, target)
    }

    private class ExpiredUrlException(status: Int) :
        MegaException(ErrorCode.TEMPORARILY_UNAVAILABLE, "HTTP $status")

    /** 네트워크 오류와 구분할 수 있도록 디스크 오류를 감싼다. */
    private class StorageException(cause: IOException) : RuntimeException(cause)

    private inline fun <T> storing(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw StorageException(e)
    }

    companion object {
        private const val BUFFER_SIZE = 128 * 1024
        private const val FLUSH_SIZE = 64 * 1024
        private const val FLUSH_INTERVAL_NANOS = 250_000_000L
        private const val LEAVE_AFTER = 4
        private const val FAIL_AFTER = 7

        fun storageError(cause: IOException, file: File): MegaException {
            val message = cause.message.orEmpty()
            val full = "ENOSPC" in message || "No space left" in message ||
                (file.parentFile?.usableSpace ?: Long.MAX_VALUE) < BUFFER_SIZE
            return MegaException(if (full) ErrorCode.STORAGE_FULL else ErrorCode.STORAGE_ERROR, message, cause = cause)
        }
    }
}
