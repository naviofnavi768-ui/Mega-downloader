package app.megadownloader.core.api

import app.megadownloader.core.settings.ProxySettings
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

/** 프록시 설정이 바뀌면 다시 만들어지는 공용 HTTP 클라이언트. */
class HttpClients(proxy: ProxySettings = ProxySettings()) {
    private var proxy = proxy

    @Volatile
    var client: OkHttpClient = build(proxy)
        private set

    @Synchronized
    fun configure(newProxy: ProxySettings) {
        if (newProxy == proxy) return
        proxy = newProxy
        client = build(newProxy)
    }

    private fun build(proxy: ProxySettings): OkHttpClient = OkHttpClient.Builder()
        // HTTP/2로 묶이면 여러 구간을 나눠 받아도 TCP 연결은 하나뿐이라 다중 연결의 의미가 없다.
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(MAX_IDLE_CONNECTIONS, 1, TimeUnit.MINUTES))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .apply {
            if (proxy.isActive) {
                proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(proxy.host, proxy.port)))
                if (proxy.user.isNotEmpty()) {
                    proxyAuthenticator { _, response ->
                        // 같은 자격 증명이 이미 거절됐다면 포기한다.
                        if (response.request.header("Proxy-Authorization") != null) {
                            null
                        } else {
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic(proxy.user, proxy.password, Charsets.UTF_8))
                                .build()
                        }
                    }
                }
            }
        }
        .build()

    companion object {
        private const val MAX_IDLE_CONNECTIONS = 32
        const val USER_AGENT = "MegaDownloader-Android"

        private val threadNumber = AtomicInteger()

        /** 연결마다 스레드 하나가 오래 막혀 있으므로 공용 IO 풀과 분리한다. */
        val transferDispatcher: CoroutineDispatcher = Executors.newCachedThreadPool { task ->
            Thread(task, "transfer-${threadNumber.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
}

/**
 * 요청을 보내고 응답을 [block]에서 처리한다.
 *
 * 코루틴이 취소되면 소켓을 끊어 막혀 있던 읽기를 깨우고, 그 스레드가 완전히 멈춘 뒤에 돌아온다.
 * 덕분에 호출한 쪽은 취소 직후 파일을 닫거나 지워도 안전하다.
 */
suspend fun <T> OkHttpClient.execute(
    request: Request,
    dispatcher: CoroutineDispatcher,
    block: (call: Call, response: Response) -> T,
): T = coroutineScope {
    val call = newCall(request)
    val finished = AtomicBoolean()
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!finished.get()) call.cancel()
        }
    }
    try {
        withContext(dispatcher) {
            val response = call.execute()
            response.use { block(call, it) }
        }
    } finally {
        finished.set(true)
        watcher.cancel()
    }
}
