package app.megadownloader.core.server

import app.megadownloader.core.link.LinkResolver
import app.megadownloader.core.queue.AddRequest
import app.megadownloader.core.queue.DownloadQueue
import app.megadownloader.core.settings.WebRemoteSettings
import app.megadownloader.core.util.EventLog
import java.io.Closeable
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 같은 네트워크의 웹 브라우저에서 다운로드 목록을 보고 조작하는 서버.
 *
 * 비밀번호로 로그인해야 하고, 다른 웹 사이트가 몰래 요청을 보내지 못하도록
 * SameSite 쿠키, 전용 머리글, Host 검사를 함께 쓴다.
 */
class WebRemote(
    private val queue: DownloadQueue,
    private val settings: WebRemoteSettings,
    private val log: EventLog,
    private val resolver: LinkResolver,
    address: InetAddress = InetAddress.getByName("0.0.0.0"),
    private val clock: () -> Long = System::currentTimeMillis,
) : Closeable {
    private val random = SecureRandom()
    private val password = digest(settings.password)

    /** 세션 토큰과 마지막으로 조작한 시각. */
    private val sessions = ConcurrentHashMap<String, Long>()
    private var failures = 0
    private var lockedUntil = 0L

    private val server = HttpServer(address, settings.port, "web", log, ::handle)
    val port: Int get() = server.port

    override fun close() = server.close()

    private fun handle(request: HttpRequest): HttpResponse {
        // 공격자의 도메인을 이 기기의 주소로 돌려 접근하는 수법(DNS rebinding)을 막는다.
        if (!DIRECT_HOST.matches(request.headers["host"].orEmpty())) return HttpResponse.text(403, "Open this page by IP address")

        val asset = ASSETS[request.path]
        return when {
            asset != null && request.method in listOf("GET", "HEAD") -> asset(asset)
            !request.path.startsWith("/api/") -> HttpResponse.text(404, "Not found")
            request.method == "GET" && request.path == "/api/status" ->
                if (isLoggedIn(request, active = false)) json(200, status()) else HttpResponse.text(401, "Login required")
            request.method != "POST" -> HttpResponse.text(405, "POST only")
            // 다른 사이트의 양식은 이 머리글을 붙일 수 없다.
            "x-megadownloader" !in request.headers -> HttpResponse.text(403, "Missing header")
            request.path == "/api/login" -> login(request)
            !isLoggedIn(request, active = true) -> HttpResponse.text(401, "Login required")
            else -> command(request)
        }
    }

    private fun asset(asset: Asset): HttpResponse {
        val body = requireNotNull(WebRemote::class.java.getResourceAsStream("/web/${asset.file}")) { asset.file }.use { it.readBytes() }
        return HttpResponse.of(
            200,
            asset.type,
            body,
            listOf(
                "Cache-Control" to "no-cache",
                "Content-Security-Policy" to "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; " +
                    "img-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'",
                "Referrer-Policy" to "no-referrer",
            ),
        )
    }

    @Synchronized
    private fun login(request: HttpRequest): HttpResponse {
        val now = clock()
        if (now < lockedUntil) return HttpResponse.text(429, "Try again later")
        val given = body(request)?.text("password").orEmpty()
        if (!MessageDigest.isEqual(digest(given), password)) {
            if (++failures >= MAX_FAILURES) {
                failures = 0
                lockedUntil = now + LOCK_MILLIS
                log.warn("웹 원격 제어: 로그인 실패가 이어져 잠시 잠금 (${request.remote.hostAddress})")
            }
            return HttpResponse.text(401, "Wrong password")
        }
        failures = 0
        sessions.entries.removeIf { !isFresh(it.value) }
        val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        sessions[token] = now
        log.info("웹 원격 제어: 로그인 (${request.remote.hostAddress})")
        return HttpResponse(204, listOf("Set-Cookie" to "$COOKIE=$token; Path=/; HttpOnly; SameSite=Strict"))
    }

    /** @param active 사용자가 직접 한 조작이면 만료 시각을 미룬다. 화면이 스스로 새로 고치는 것은 조작이 아니다. */
    private fun isLoggedIn(request: HttpRequest, active: Boolean): Boolean {
        val token = request.cookie(COOKIE) ?: return false
        val last = sessions[token] ?: return false
        if (!isFresh(last)) {
            sessions.remove(token)
            return false
        }
        if (active) sessions[token] = clock()
        return true
    }

    private fun isFresh(last: Long) = settings.sessionMinutes == 0 || clock() - last < settings.sessionMinutes * 60_000L

    private fun command(request: HttpRequest): HttpResponse {
        val body = body(request) ?: return HttpResponse.text(400, "Bad JSON")
        when (request.path) {
            "/api/logout" -> request.cookie(COOKIE)?.let(sessions::remove)
            "/api/start" -> queue.start()
            "/api/pause" -> queue.pause()
            "/api/clear" -> queue.clearCompleted()
            "/api/items" -> {
                val ids = (body["ids"] as? JsonArray)?.mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.longOrNull }.orEmpty()
                when (body.text("action")) {
                    "pause" -> queue.pause(ids)
                    "resume" -> queue.resume(ids)
                    "remove" -> queue.remove(ids, deleteFiles = false)
                    else -> return HttpResponse.text(400, "Unknown action")
                }
            }
            "/api/add" -> {
                val found = runBlocking { resolver.resolve(body.text("links").orEmpty()) }
                val request = AddRequest(
                    links = found.links,
                    name = body.text("name").orEmpty(),
                    subfolder = body.flag("subfolder"),
                )
                val result = if (found.links.isEmpty()) null else runBlocking { queue.add(request) }
                if (result?.packageId != null && body.flag("start")) queue.start()
                return json(
                    200,
                    buildJsonObject {
                        put("package", result?.packageId)
                        put("added", result?.added ?: 0)
                        put("duplicates", result?.duplicates ?: 0)
                        put("failed", found.locked.size + found.failures.size)
                    },
                )
            }
            else -> return HttpResponse.text(404, "Not found")
        }
        return HttpResponse(204)
    }

    private fun status(): JsonObject {
        val state = queue.state.value
        val progress = queue.progress.value
        return buildJsonObject {
            put("running", state.isWorking)
            put("startable", state.items.any { it.isLeft })
            put("speed", progress.speed)
            put("quotaUntil", state.quotaUntil)
            put("waitingForNetwork", state.waitingForNetwork)
            put(
                "packages",
                buildJsonArray {
                    for (pack in state.packages) add(
                        buildJsonObject {
                            put("id", pack.id)
                            put("name", pack.name)
                            put(
                                "items",
                                buildJsonArray {
                                    for (item in pack.items) add(
                                        buildJsonObject {
                                            val live = progress.items[item.id]?.takeIf { item.isActive }
                                            put("id", item.id)
                                            put("name", item.displayName)
                                            put("size", item.size)
                                            put("downloaded", live?.downloaded ?: item.downloaded)
                                            put("speed", live?.speed ?: 0)
                                            put("fraction", live?.fraction)
                                            put("state", item.state.name)
                                            put("error", item.error?.code?.name)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }
    }

    private fun json(status: Int, body: JsonObject) =
        HttpResponse.of(status, "application/json", body.toString().toByteArray(Charsets.UTF_8), listOf("Cache-Control" to "no-store"))

    private fun body(request: HttpRequest): JsonObject? = try {
        if (request.body.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(String(request.body, Charsets.UTF_8)) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.flag(name: String): Boolean = (this[name] as? JsonPrimitive)?.booleanOrNull ?: true

    private fun digest(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    private class Asset(val file: String, val type: String)

    private companion object {
        const val COOKIE = "session"
        const val MAX_FAILURES = 5
        const val LOCK_MILLIS = 30_000L
        val DIRECT_HOST = Regex("(?:localhost|[0-9.]+|\\[[0-9A-Fa-f:.]+])(?::[0-9]+)?", RegexOption.IGNORE_CASE)
        val ASSETS = mapOf(
            "/" to Asset("index.html", "text/html; charset=utf-8"),
            "/app.js" to Asset("app.js", "text/javascript; charset=utf-8"),
            "/style.css" to Asset("style.css", "text/css; charset=utf-8"),
        )
    }
}
