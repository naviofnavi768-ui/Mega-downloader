package app.megadownloader.core.settings

import kotlinx.serialization.Serializable

@Serializable
data class ProxySettings(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 8080,
    val user: String = "",
    val password: String = "",
) {
    val isActive: Boolean get() = enabled && host.isNotBlank() && port in 1..65535
}

/** ELC 컨테이너를 만들거나 푸는 커뮤니티 서버 계정. */
@Serializable
data class ElcAccount(
    val alias: String,
    val url: String,
    val user: String,
    val apiKey: String,
)

@Serializable
data class StreamingSettings(
    val port: Int = 54321,
    /** 같은 네트워크의 다른 기기에서도 재생할 수 있게 한다. 재생 주소를 모르면 접근할 수 없다. */
    val allowLan: Boolean = false,
)

@Serializable
data class WebRemoteSettings(
    val enabled: Boolean = false,
    val port: Int = 54322,
    val password: String = "",
    /** 이 시간 동안 조작이 없으면 다시 로그인해야 한다. 0이면 만료되지 않는다. */
    val sessionMinutes: Int = 30,
)

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
data class Settings(
    /** 비어 있으면 앱의 기본 폴더(Download/MegaDownloader)를 쓴다. */
    val downloadDirectory: String = "",
    val folderPerPackage: Boolean = true,
    val maxDownloads: Int = 3,
    val connectionsPerFile: Int = 3,
    /** 전체 속도 제한(KB/s). 0이면 제한하지 않는다. */
    val speedLimitKb: Int = 0,
    /** 앱을 열었을 때 지난번에 받던 것을 이어서 받는다. */
    val startOnLaunch: Boolean = true,
    /** 받던 중에 기기가 재시작되면 켜진 뒤 이어서 받는다. */
    val resumeAfterBoot: Boolean = true,
    val wifiOnly: Boolean = false,
    val verifyIntegrity: Boolean = true,
    val retryErrors: Boolean = true,
    /** 재시도 간격은 1분에서 시작해 두 배씩 늘어나며, 이 값을 넘지 않는다. */
    val retryMinutes: Int = 15,
    val watchClipboard: Boolean = true,
    val extractByDefault: Boolean = false,
    val deleteArchives: Boolean = false,
    val notifyOnComplete: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val proxy: ProxySettings = ProxySettings(),
    val streaming: StreamingSettings = StreamingSettings(),
    val web: WebRemoteSettings = WebRemoteSettings(),
    val elcAccounts: List<ElcAccount> = emptyList(),
) {
    /** 저장 파일을 손으로 고쳤거나 이전 버전에서 넘어온 값도 안전한 범위로 맞춘다. */
    fun normalized(): Settings = copy(
        maxDownloads = maxDownloads.coerceIn(1, MAX_DOWNLOADS),
        connectionsPerFile = connectionsPerFile.coerceIn(1, MAX_CONNECTIONS),
        speedLimitKb = speedLimitKb.coerceAtLeast(0),
        retryMinutes = retryMinutes.coerceIn(1, 999),
        streaming = streaming.copy(port = streaming.port.takeIf { it in PORTS } ?: 54321),
        web = web.copy(
            port = web.port.takeIf { it in PORTS } ?: 54322,
            sessionMinutes = web.sessionMinutes.coerceIn(0, 999),
        ),
    )

    /** 저장하기 전에 사용자에게 알려야 하는 문제. */
    fun problems(): List<Problem> = buildList {
        if (proxy.enabled && (proxy.host.isBlank() || proxy.port !in 1..65535)) add(Problem.PROXY)
        if (streaming.port !in PORTS || web.port !in PORTS) add(Problem.PORT_RANGE)
        if (streaming.port == web.port) add(Problem.PORT_CONFLICT)
        if (web.enabled && web.password.length < MIN_PASSWORD) add(Problem.WEB_PASSWORD)
    }

    enum class Problem { PROXY, PORT_RANGE, PORT_CONFLICT, WEB_PASSWORD }

    companion object {
        const val MAX_DOWNLOADS = 10
        const val MAX_CONNECTIONS = 10
        const val MIN_PASSWORD = 8
        val PORTS = 1024..65535
    }
}
