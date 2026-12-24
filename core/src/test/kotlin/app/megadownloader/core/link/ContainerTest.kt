package app.megadownloader.core.link

import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.link.MegaLink.Kind
import app.megadownloader.core.settings.ElcAccount
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val FILE_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
private const val FOLDER_KEY = "AAECAwQFBgcICQoLDA0ODw"

/** 원본의 `ServerEncoderLinkHelper`로 만든 값. 앞은 누구나 열 수 있고, 뒤는 서버에서 키를 받아야 한다. */
private const val ELC = "uWAAAAAmzcRkbsymebZBPQvjkDj95-deLnPsjoxsqH9G7DCG2SQhBCKgRPNl4d1KesKC_yyfrh5uJ-0k-wqc0i_Y2duN8-qMBrGmXQM7ODygv5Zf" +
    "Lj49A4TmxNfB9QrACQeDK8YHAFJFVkVSU0UgAG9HcW1UeVloK2RIY3BKMldVMWtSL2dUTXFNQ0hWNHdC"
private const val SERVER_ELC = "uWAAAAAmzcRkbsymebZBPQvjkDj95-deLnPsjoxsqH9G7DCG2SQhBCKgRPNl4d1KesKC_yyfrh5uJ-0k-wqc0i_Y2duN8-qMBrGmXQM7ODygv5Zf" +
    "Lj49A4TmxNfB9QrACQeDK8YXAGh0dHBzOi8vZXhhbXBsZS5jb20vZWxjIABCdzRWSENNcU1UZy9SazFVVzJKcGNIZCtoWXlUbXFHbw"
private const val SERVER_KEY = "Bw4VHCMqMTg/Rk1UW2JpcHd+hYyTmqGo"

class ContainerTest {
    private val file = MegaLink(Kind.FILE, "AbCd1234", FILE_KEY)
    private val folder = MegaLink(Kind.FOLDER, "FoLd9876", FOLDER_KEY)
    private val inOriginalSample = listOf(file.copy(hidden = true), folder.copy(hidden = true))

    private val server = MockWebServer()
    private val clients = HttpClients()
    private val containers by lazy {
        ContainerClient({ clients.client }, dlcService = server.url("/dlc").toString(), requireHttps = false)
    }

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun payload(url: String) = (LinkParser.extract(url).single() as ParsedLink.Elc).payload

    @Test
    fun `container made by the original program`() {
        val container = requireNotNull(ElcContainer.parse(ELC))
        assertFalse(container.needsServer)
        assertEquals(inOriginalSample, container.open())
    }

    @Test
    fun `gzipped container`() {
        val raw = Base64Url.decode(ELC).drop(1).toByteArray()
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(raw) } }.toByteArray()
        val container = requireNotNull(ElcContainer.parse(Base64Url.encode(byteArrayOf(112) + zipped)))
        assertEquals(inOriginalSample, container.open())
    }

    @Test
    fun `container of the original program that needs a server`() {
        val container = requireNotNull(ElcContainer.parse(SERVER_ELC))
        assertTrue(container.needsServer)
        assertEquals("https://example.com/elc", container.server)
        assertNull(container.open())
        assertNull(container.open("AAAA"))
        assertNull(container.open("not base64 !!"))
        assertEquals(inOriginalSample, container.open(SERVER_KEY))
    }

    @Test
    fun `every kind of link survives a round trip`() {
        val links = listOf(
            file,
            folder,
            folder.copy(id = "Other123", node = "SubFoldr"),
            MegaLink(Kind.FOLDER_FILE, "FoLd9876", key = FILE_KEY, node = "NoDe5678"),
            MegaLink(Kind.FOLDER_FILE, "FoLd9876", folderKey = FOLDER_KEY, node = "NoDe0000"),
        )
        val url = ElcContainer.create(links)
        assertNotEquals(url, ElcContainer.create(links))
        assertEquals(links.map { it.copy(hidden = true) }, ElcContainer.parse(payload(url))?.open())
    }

    @Test
    fun `garbage is rejected`() {
        for (text in listOf("", "AAAA", "uf____9_AAAAAAAAAAAAAAAA", "cAAAAAAAAAAAAAAAAAAAAAAA", ELC.dropLast(40), ELC.take(60))) {
            assertNull(text, ElcContainer.parse(text)?.open())
        }
    }

    @Test
    fun `server locks and unlocks the key`() = runBlocking {
        val account = ElcAccount("내 서버", server.url("/elc").toString(), "me", "k&y=1")
        // 서버는 받은 키를 자기만 아는 방식으로 잠근다. 여기서는 뒤집는 것으로 대신한다.
        server.enqueue(MockResponse(body = "{}"))
        assertThrows(ContainerException::class.java) { runBlocking { containers.createElc(listOf(file), account) } }
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        val form = request.body?.utf8().orEmpty()
        assertTrue(form, form.startsWith("OPERATION_TYPE=E&DATA=") && form.endsWith("&USER=me&APIKEY=k%26y%3D1"))

        server.enqueue(MockResponse(body = """{"d":"LOCKED"}"""))
        val url = containers.createElc(listOf(file), account)
        val container = requireNotNull(ElcContainer.parse(payload(url)))
        assertEquals("LOCKED", container.lockedKey)
        assertEquals(account.url, container.server)

        server.enqueue(MockResponse(body = """{"e":"Bad API key"}"""))
        val refused = assertThrows(ContainerException::class.java) {
            runBlocking { containers.openElc(payload(url), listOf(account)) }
        }
        assertEquals(ContainerException.Reason.REFUSED to "Bad API key", refused.reason to refused.message)

        val missing = assertThrows(ContainerException::class.java) { runBlocking { containers.openElc(payload(url), emptyList()) } }
        assertEquals(ContainerException.Reason.ACCOUNT_REQUIRED to account.url, missing.reason to missing.message)
    }

    @Test
    fun `server gives the key back`() = runBlocking {
        val account = ElcAccount("예", "HTTPS://example.com/elc ", "me", "key")
        val here = object : okhttp3.Interceptor {
            override fun intercept(chain: okhttp3.Interceptor.Chain) = chain.proceed(
                chain.request().newBuilder().url(server.url("/elc")).build(),
            )
        }
        val rerouted = ContainerClient({ clients.client.newBuilder().addInterceptor(here).build() })
        server.enqueue(MockResponse(body = """{"d":"$SERVER_KEY"}"""))
        assertEquals(inOriginalSample, rerouted.openElc(SERVER_ELC, listOf(account)))
        assertTrue(server.takeRequest().body?.utf8().orEmpty().startsWith("OPERATION_TYPE=D&DATA=Bw4VHCMq"))
    }

    @Test
    fun `account link`() {
        assertEquals(
            ElcAccount("별칭", "https://example.com:8443/elc", "me", "a:b"),
            ElcContainer.parseAccount("등록: mega://configelc?https\\:%2F%2Fexample.com\\:8443%2Felc:me:a\\:b:%EB%B3%84%EC%B9%AD"),
        )
        assertEquals("https://e.com/elc", ElcContainer.parseAccount("mega://configelc/?https\\://e.com/elc:me:key")?.alias)
        assertNull(ElcContainer.parseAccount("mega://configelc?https\\://e.com/elc:me"))
        assertNull(ElcContainer.parseAccount("mega://elc?abc"))
    }

    @Test
    fun `dlc is decoded by the outside service`() = runBlocking {
        val content = "A".repeat(300)
        server.enqueue(MockResponse(body = """{"success":{"message":"","links":["https:\/\/mega.nz\/file\/AbCd1234#$FILE_KEY","https:\/\/example.com\/x"]}}"""))
        assertEquals(listOf(ParsedLink.Mega(file)), containers.openDlc("$content\n"))
        assertEquals("content=$content", server.takeRequest().body?.utf8())

        server.enqueue(MockResponse(body = """{"form_errors":{"content":["The container is corrupted"]}}"""))
        val refused = assertThrows(ContainerException::class.java) { runBlocking { containers.openDlc(content) } }
        assertEquals(ContainerException.Reason.REFUSED, refused.reason)

        server.enqueue(MockResponse(code = 503))
        val broken = assertThrows(ContainerException::class.java) { runBlocking { containers.openDlc(content) } }
        assertEquals(ContainerException.Reason.NETWORK, broken.reason)

        // DLC가 아닌 파일은 밖으로 내보내지 않는다.
        val sent = server.requestCount
        val wrong = assertThrows(ContainerException::class.java) { runBlocking { containers.openDlc("비밀 메모\n".repeat(50)) } }
        assertEquals(ContainerException.Reason.MALFORMED to sent, wrong.reason to server.requestCount)
    }

    @Test
    fun `resolver opens containers and sets protected links aside`() = runBlocking {
        val resolver = LinkResolver(containers) { emptyList() }
        val result = resolver.resolve("${file.toUrl()} mega://elc?$ELC mega://elc?$SERVER_ELC mega.nz/#P!AAAA")
        assertEquals(listOf(file, folder.copy(hidden = true)), result.links)
        assertEquals(listOf(ParsedLink.Protected("AAAA")), result.locked)
        assertEquals(listOf(ContainerException.Reason.ACCOUNT_REQUIRED), result.failures.map { it.reason })
        assertTrue(resolver.resolve("안녕하세요").isEmpty)
    }
}
