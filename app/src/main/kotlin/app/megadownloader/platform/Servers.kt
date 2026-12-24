package app.megadownloader.platform

import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.link.LinkResolver
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.queue.DownloadQueue
import app.megadownloader.core.server.StreamServer
import app.megadownloader.core.server.WebRemote
import app.megadownloader.core.settings.Settings
import app.megadownloader.core.settings.StreamingSettings
import app.megadownloader.core.settings.WebRemoteSettings
import app.megadownloader.core.util.EventLog
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** 앱 안에서 도는 두 HTTP 서버(재생, 웹 원격 제어)를 필요할 때 켜고 끈다. */
class Servers(
    scope: CoroutineScope,
    private val api: MegaApi,
    private val client: () -> OkHttpClient,
    private val settings: StateFlow<Settings>,
    private val queue: DownloadQueue,
    private val resolver: LinkResolver,
    private val log: EventLog,
) {
    sealed interface WebStatus {
        data object Off : WebStatus
        data class On(val port: Int) : WebStatus
        data object Failed : WebStatus
    }

    /** @param lan 같은 네트워크의 다른 기기에서 쓸 주소. 허용하지 않았거나 연결된 네트워크가 없으면 null. */
    data class StreamAddress(val local: String, val lan: String?)

    private val lock = Mutex()
    private var stream: StreamServer? = null
    private var streamSettings: StreamingSettings? = null
    private var remote: WebRemote? = null

    /** 앱 안의 재생 화면이 떠 있는 동안에는 오래 멈춰 두어도 서버를 끄지 않는다. */
    @Volatile
    private var viewers = 0

    /** 주소를 받아 간 다른 앱은 언제 끝나는지 알 수 없다. */
    @Volatile
    private var shared = false

    private val mutableStreaming = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = mutableStreaming.asStateFlow()

    private val mutableWeb = MutableStateFlow<WebStatus>(WebStatus.Off)
    val web: StateFlow<WebStatus> = mutableWeb.asStateFlow()

    init {
        scope.launch { settings.map { it.web }.distinctUntilChanged().collect(::applyWeb) }
        scope.launch {
            while (true) {
                delay(1.minutes)
                closeIdleStream()
            }
        }
    }

    /**
     * 링크를 재생할 주소를 만든다.
     *
     * @throws app.megadownloader.core.api.MegaException 링크를 열 수 없을 때
     * @throws IOException 서버를 켤 수 없을 때
     */
    suspend fun openStream(link: MegaLink): StreamAddress {
        val server = lock.withLock { streamServer() }
        val local = server.open(link)
        val address = if (streamSettings?.allowLan == true) lanAddress() else null
        return StreamAddress(local, address?.let { local.replaceFirst("127.0.0.1", it) })
    }

    fun viewerOpened() = synchronized(this) { viewers++ }

    fun viewerClosed() = synchronized(this) { viewers-- }

    suspend fun stopStreaming() = lock.withLock { closeStream() }

    /** 재생 화면을 닫았을 때. 다른 재생 화면이 남아 있으면 그대로 둔다. */
    suspend fun stopIfUnused() = lock.withLock { if (viewers <= 0 && !shared) closeStream() }

    /** 다른 앱이나 기기에 재생 주소를 넘겼다. 이제부터는 한참 쓰지 않을 때만 서버를 끈다. */
    fun addressShared() {
        shared = true
    }

    /** 같은 네트워크에서 웹 원격 제어에 접속할 주소. */
    fun webAddress(): String? = (web.value as? WebStatus.On)?.let { "http://${lanAddress() ?: return null}:${it.port}" }

    private suspend fun streamServer(): StreamServer = withContext(Dispatchers.IO) {
        val wanted = settings.value.streaming
        stream?.takeIf { streamSettings == wanted }?.let { return@withContext it }
        closeStream()
        val server = try {
            StreamServer(api, client, log, wanted.port, wanted.allowLan)
        } catch (e: IOException) {
            log.warn("${wanted.port} 포트를 쓸 수 없어 다른 포트로 재생 서버를 켬: ${e.message}")
            StreamServer(api, client, log, 0, wanted.allowLan)
        }
        stream = server
        streamSettings = wanted
        mutableStreaming.value = true
        server
    }

    private suspend fun closeIdleStream() = lock.withLock {
        val server = stream ?: return@withLock
        val idle = System.nanoTime() - server.lastUsed
        if (viewers <= 0 && idle > STREAM_IDLE.inWholeNanoseconds) closeStream()
    }

    private fun closeStream() {
        stream?.close()
        stream = null
        streamSettings = null
        shared = false
        mutableStreaming.value = false
    }

    private suspend fun applyWeb(wanted: WebRemoteSettings) = withContext(Dispatchers.IO) {
        remote?.close()
        remote = null
        mutableWeb.value = when {
            !wanted.enabled || wanted.password.length < Settings.MIN_PASSWORD -> WebStatus.Off
            else -> try {
                val server = WebRemote(queue, wanted, log, resolver)
                remote = server
                log.info("웹 원격 제어 켜짐: 포트 ${server.port}")
                WebStatus.On(server.port)
            } catch (e: IOException) {
                log.error("웹 원격 제어를 켤 수 없음: 포트 ${wanted.port}", e)
                WebStatus.Failed
            }
        }
    }

    companion object {
        /** 다른 앱의 재생기는 언제 닫혔는지 알 수 없어, 이만큼 요청이 없으면 끝난 것으로 본다. */
        private val STREAM_IDLE = 30.minutes

        /** 이 기기가 공유기나 핫스팟에서 쓰는 IPv4 주소. 모바일 데이터나 VPN의 주소는 다른 기기가 접속할 수 없어 뺀다. */
        fun lanAddress(): String? = try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                .sortedBy { network -> LAN_NAMES.indexOfFirst { network.name.startsWith(it) }.let { if (it < 0) LAN_NAMES.size else it } }
                .filterNot { network -> CELLULAR_NAMES.any { network.name.startsWith(it) } }
                .flatMap { it.inetAddresses.asSequence() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?.hostAddress
        } catch (_: IOException) {
            null
        }

        private val LAN_NAMES = listOf("wlan", "swlan", "ap", "eth", "rndis", "usb")
        private val CELLULAR_NAMES = listOf("rmnet", "ccmni", "pdp", "dummy", "tun", "ppp")
    }
}
