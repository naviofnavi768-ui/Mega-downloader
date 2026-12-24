package app.megadownloader.core.server

import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.download.FileDownloader
import app.megadownloader.core.link.ContainerClient
import app.megadownloader.core.link.LinkResolver
import app.megadownloader.core.queue.Connectivity
import app.megadownloader.core.queue.DownloadQueue
import app.megadownloader.core.queue.ItemState
import app.megadownloader.core.settings.Settings
import app.megadownloader.core.settings.WebRemoteSettings
import app.megadownloader.core.util.EventLog
import app.megadownloader.testing.FakeMega
import app.megadownloader.testing.Noise
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

class WebRemoteTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @get:Rule
    val limit: Timeout = Timeout.seconds(40)

    private val mega = FakeMega()
    private val clients = HttpClients()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = AtomicLong(1_800_000_000_000)
    private val browser = OkHttpClient()
    private lateinit var queue: DownloadQueue
    private lateinit var web: WebRemote
    private var cookie: String? = null

    @Before
    fun setUp() {
        val log = EventLog()
        queue = DownloadQueue(
            parentScope = scope,
            api = MegaApi({ clients.client }, mega.endpoint, requireHttps = false, retryDelay = 1.milliseconds),
            downloader = FileDownloader({ clients.client }, retryDelay = 1.milliseconds),
            settings = MutableStateFlow(Settings()),
            connectivity = MutableStateFlow(Connectivity.UNMETERED),
            stateDirectory = temporary.newFolder("state"),
            defaultDirectory = { temporary.root },
            log = log,
        ).apply { open(autoStart = false) }
        web = WebRemote(
            queue,
            WebRemoteSettings(enabled = true, port = 0, password = "correct horse", sessionMinutes = 5),
            log,
            LinkResolver(ContainerClient({ clients.client })) { emptyList() },
            address = InetAddress.getByName("127.0.0.1"),
            clock = clock::get,
        )
    }

    @After
    fun tearDown() {
        web.close()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        mega.close()
    }

    private fun call(path: String, body: String? = null, vararg headers: Pair<String, String?>): Response {
        val request = Request.Builder().url("http://127.0.0.1:${web.port}$path")
        cookie?.let { request.header("Cookie", it) }
        if (body != null) request.post(body.toRequestBody()).header("X-MegaDownloader", "1")
        for ((name, value) in headers) if (value == null) request.removeHeader(name) else request.header(name, value)
        return browser.newCall(request.build()).execute()
    }

    private fun code(path: String, body: String? = null, vararg headers: Pair<String, String?>) =
        call(path, body, *headers).use { it.code }

    private fun json(path: String, body: String? = null): JsonObject =
        call(path, body).use { Json.parseToJsonElement(it.body.string()).jsonObject }

    private fun login(password: String = "correct horse"): Int = call("/api/login", """{"password":"$password"}""").use { response ->
        response.header("Set-Cookie")?.let { cookie = it.substringBefore(';') }
        response.code
    }

    @Test
    fun `everything but the page itself needs a login`() {
        for (path in listOf("/", "/app.js", "/style.css")) {
            call(path).use { response ->
                assertEquals(path, 200, response.code)
                assertTrue(response.header("Content-Security-Policy").orEmpty().startsWith("default-src 'none'"))
            }
        }
        assertEquals(401, code("/api/status"))
        for (path in listOf("start", "pause", "clear", "items", "add", "logout", "nothing")) assertEquals(path, 401, code("/api/$path", "{}"))
        assertEquals(401, code("/api/status", null, "Cookie" to "session=0000"))
        assertEquals(404, code("/etc/passwd"))
        assertEquals(404, code("/web/index.html"))
    }

    @Test
    fun `login, idle time and logout`() {
        assertEquals(401, login("wrong"))
        assertEquals(204, login())
        assertTrue(call("/api/login", """{"password":"correct horse"}""").use { it.header("Set-Cookie") }.orEmpty().endsWith("; Path=/; HttpOnly; SameSite=Strict"))
        clock.addAndGet(4 * 60_000)
        assertEquals(204, code("/api/start", "{}"))
        // 화면이 스스로 새로 고치는 것은 사용으로 치지 않는다.
        clock.addAndGet(4 * 60_000)
        assertEquals(200, code("/api/status"))
        clock.addAndGet(60_000)
        assertEquals(401, code("/api/status"))
        assertEquals(204, login())
        assertEquals(204, code("/api/logout", "{}"))
        assertEquals(401, code("/api/status"))
    }

    @Test
    fun `guessing passwords is slowed down`() {
        repeat(5) { assertEquals(401, login("guess$it")) }
        assertEquals(429, login())
        clock.addAndGet(30_000)
        assertEquals(204, login())
    }

    @Test
    fun `requests from other sites are refused`() {
        login()
        assertEquals(403, code("/api/start", "{}", "X-MegaDownloader" to null))
        assertEquals(405, code("/api/start"))
        assertEquals(403, code("/api/status", null, "Host" to "evil.example.com"))
        assertEquals(403, code("/", null, "Host" to "192.168.0.1.evil.example.com:80"))
        for (host in listOf("192.168.0.10:54322", "192.168.0.10", "localhost:1", "[fe80::1]:54322", "[::1]")) {
            assertEquals(host, 200, code("/", null, "Host" to host))
        }
        assertFalse(queue.state.value.running)
    }

    /** 화면에 "일시정지"가 보이는지, 아니라면 "시작"이 보이는지. */
    private fun buttons() = json("/api/status").let { status ->
        status.getValue("running").jsonPrimitive.boolean to status.getValue("startable").jsonPrimitive.boolean
    }

    @Test
    fun `list can be controlled`() = runBlocking {
        login()
        val link = mega.addFile("영화 <b>.mkv", Noise(400_000))
        mega.bytesPerSecond = 40_000
        val added = json("/api/add", """{"links":"$link $link https://mega.nz/#P!AAAA","name":"묶음","subfolder":false,"start":false}""")
        assertEquals(listOf(1L, 0L, 1L), listOf("added", "duplicates", "failed").map { added.getValue(it).jsonPrimitive.long })
        assertEquals(0L, json("/api/add", """{"links":"링크 없음"}""").getValue("added").jsonPrimitive.long)
        assertFalse(queue.state.value.running)
        assertEquals(false to true, buttons())
        assertEquals(204, code("/api/start", "{}"))

        queue.state.first { state -> state.items.single().state == ItemState.DOWNLOADING }
        assertEquals(true to false, buttons())
        val pack = json("/api/status").getValue("packages").jsonArray.single().jsonObject
        assertEquals("묶음", pack.getValue("name").jsonPrimitive.content)
        assertEquals(pack.getValue("id"), added.getValue("package"))
        val item = pack.getValue("items").jsonArray.single().jsonObject
        assertEquals("영화 <b>.mkv", item.getValue("name").jsonPrimitive.content)
        assertEquals("DOWNLOADING", item.getValue("state").jsonPrimitive.content)
        val id = item.getValue("id").jsonPrimitive.long

        assertEquals(204, code("/api/items", """{"ids":[$id],"action":"pause"}"""))
        queue.state.first { it.items.single().state == ItemState.PAUSED }
        mega.bytesPerSecond = 0
        assertEquals(204, code("/api/items", """{"ids":[$id],"action":"resume"}"""))
        queue.state.first { it.items.single().state == ItemState.COMPLETED }
        assertEquals(false to false, buttons())
        assertEquals(400, code("/api/items", """{"ids":[$id],"action":"format"}"""))
        assertEquals(400, code("/api/items", "not json"))
        assertEquals(204, code("/api/clear", "{}"))
        queue.state.first { it.packages.isEmpty() }
        Unit
    }
}
