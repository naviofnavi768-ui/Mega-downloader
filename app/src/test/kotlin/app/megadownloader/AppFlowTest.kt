package app.megadownloader

import android.Manifest
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.queue.AddRequest
import app.megadownloader.core.queue.ItemState
import app.megadownloader.testing.FakeMega
import app.megadownloader.testing.Noise
import app.megadownloader.ui.MainActivity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 사용자가 하는 순서대로 화면을 눌러 본다. */
@RunWith(RobolectricTestRunner::class)
class AppFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val mega = FakeMega()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        TestApp.mega = mega
        Device.prepare(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        scenario?.close()
        app.container.queue.pause()
        mega.close()
    }

    private fun launch(intent: Intent = MainActivity.intent(app)) {
        scenario = ActivityScenario.launch(intent)
    }

    /** 다른 앱에서 [text]를 공유하면 LinkActivity가 보내는 것. */
    private fun share(text: String) = MainActivity.intent(app, text)

    /** 앱이 이미 열려 있을 때 공유하면 같은 화면이 받는다. */
    private fun shareAgain(text: String) {
        scenario!!.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, share(text)) }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) = try {
        // Robolectric에서는 누가 시켜야만 메인 스레드의 일이 진행된다.
        compose.waitUntil(TIMEOUT) {
            compose.waitForIdle()
            condition()
        }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("기다려도 안 됨: $what\n상태: ${app.container.queue.state.value}\n기록: ${app.container.log.entries.value}\n화면: ${compose.onAllNodes(isRoot()).printToString(maxDepth = 40)}", e)
    }

    private fun waitFor(text: String): SemanticsNodeInteraction {
        waitUntil(text) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        return compose.onAllNodesWithText(text, substring = true)[0]
    }

    private fun waitForState(state: ItemState) = waitUntil("$state") {
        app.container.queue.state.value.items.let { items -> items.any() && items.all { it.state == state } }
    }

    @Test
    fun `adds a link and downloads the file`() {
        val content = Noise(300_000)
        launch()
        compose.onNodeWithTag("add").performClick()
        compose.onNodeWithTag("submit").assertIsNotEnabled()
        compose.onNodeWithTag("links").performTextInput("받아 보세요 ${mega.addFile("문서.bin", content)} 입니다")
        waitFor("파일 1개")
        compose.onNodeWithTag("submit").assertIsEnabled().performClick()

        waitFor("문서.bin")
        waitForState(ItemState.COMPLETED)
        waitFor("완료")
        val item = app.container.queue.state.value.items.single()
        val file = File(item.file!!)
        assertEquals("Download/MegaDownloader/문서", file.parent!!.substringAfter("external-files/").substringAfterLast("0/").let { it.substring(it.indexOf("Download")) })
        assertArrayEquals(content.open().readBytes(), file.readBytes())
    }

    @Test
    fun `a shared link opens the add screen`() {
        launch(share("https://mega.nz/file/AbCdEfGh#" + "A".repeat(43)))
        compose.onNodeWithTag("links").assertExists()
        waitFor("파일 1개")
    }

    @Test
    fun `a shared link joins only an add screen that is still open`() {
        launch(share("https://mega.nz/file/AAAAAAAA#${"k".repeat(43)}"))
        waitFor("파일 1개")
        shareAgain("https://mega.nz/file/BBBBBBBB#${"k".repeat(43)}")
        waitFor("파일 2개")

        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("받을 파일이 없습니다")
        shareAgain("https://mega.nz/file/CCCCCCCC#${"k".repeat(43)}")
        waitFor("파일 1개")
        compose.onNodeWithTag("links").assertTextContains("CCCCCCCC", substring = true)
    }

    @Test
    fun `says that a link is already in the list`() {
        val link = mega.addFile("문서.bin", Noise(1000))
        runBlocking { app.container.queue.add(AddRequest(listOf(LinkParser.parseOne(link)!!))) }
        launch(share(link))
        waitFor("파일 1개")
        compose.onNodeWithTag("submit").performClick()
        waitFor("이미 목록에 있는 링크 1개는 넣지 않았습니다")
        compose.onNodeWithTag("list").assertExists()
        assertEquals(1, app.container.queue.state.value.items.count())
    }

    @Test
    fun `scrolls to what was just added`() {
        val links = List(20) { LinkParser.parseOne(mega.addFile("파일 $it.bin", Noise(1000)))!! }
        runBlocking { app.container.queue.add(AddRequest(links)) }
        launch(share(mega.addFile("새 문서.bin", Noise(1000))))
        waitFor("파일 1개")
        compose.onNodeWithTag("submit").performClick()
        waitFor("새 문서.bin").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "ko-w360dp-h480dp")
    fun `the add screen always starts from the top`() {
        launch(share(mega.addFile("하나.bin", Noise(10))))
        waitFor("파일 1개")
        compose.onNodeWithText("다 받으면 압축 풀기").performScrollTo()
        compose.onNodeWithTag("links").assertIsNotDisplayed()
        compose.onNodeWithTag("submit").performClick()
        waitForState(ItemState.COMPLETED)

        compose.onNodeWithTag("add").performClick()
        compose.onNodeWithTag("links").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [28])
    fun `older versions ask for the storage permission`() {
        launch(share(mega.addFile("문서.bin", Noise(1000))))
        waitFor("파일 1개")
        waitFor("/Download/MegaDownloader")
        compose.onNodeWithTag("submit").performClick()
        scenario!!.onActivity { activity ->
            val request = shadowOf(activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), request.requestedPermissions.toList())
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        }

        waitFor("저장소 권한이 없어 앱 전용 폴더에 저장합니다")
        waitForState(ItemState.COMPLETED)
        val file = app.container.queue.state.value.items.single().file!!
        assertTrue(file, file.startsWith(app.getExternalFilesDir(null)!!.path))
    }

    @Test
    fun `text without a link is explained`() {
        launch(share("링크가 없는 글"))
        waitFor("MEGA 링크를 찾지 못했습니다")
        compose.onNodeWithTag("submit").assertIsNotEnabled()
    }

    @Test
    fun `shows why a download failed and offers to retry`() {
        launch(share("https://mega.nz/file/AbCdEfGh#" + "A".repeat(43)))
        waitFor("파일 1개")
        compose.onNodeWithTag("submit").performClick()
        waitForState(ItemState.ERROR)
        waitFor("파일을 찾을 수 없음")
        compose.onNodeWithText("AbCdEfGh").performClick()
        waitFor("올린 사람이 파일을 지웠거나 링크를 껐을 수 있습니다.")
    }

    @Test
    fun `selects several items and deletes them`() {
        launch(share(mega.addFolder("자료", mapOf("a.txt" to Noise(1000), "b.txt" to Noise(2000), "c.txt" to Noise(3000)))))
        waitFor("폴더 1개")
        compose.onNodeWithTag("submit").performClick()
        waitForState(ItemState.COMPLETED)
        waitFor("3개 중 3개 완료")

        waitFor("a.txt").performTouchInput { longClick() }
        waitFor("1개 선택됨")
        waitFor("c.txt").performClick()
        waitFor("2개 선택됨")
        compose.onNodeWithContentDescription("삭제").performClick()
        waitFor("항목 2개")
        compose.onNodeWithTag("confirm").performClick()
        waitUntil("지워짐") { app.container.queue.state.value.items.map { it.name }.toList() == listOf("b.txt") }
    }

    @Test
    fun `offers links found on the clipboard once`() {
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("", mega.addFile("복사.bin", Noise(10))))
        launch()
        scenario!!.onActivity { it.onWindowFocusChanged(true) }
        waitFor("클립보드에 MEGA 링크가 1개 있습니다")
        compose.onNodeWithText("추가").performClick()
        compose.onNodeWithTag("links").assertExists()
    }

    @Test
    fun `settings are kept`() {
        launch()
        compose.onNodeWithTag("menu").performClick()
        compose.onNodeWithText("설정").performClick()
        compose.onNode(hasText("Wi-Fi에서만 받기") and isToggleable()).performScrollTo().performClick()
        waitUntil("스위치가 켜짐") { compose.onAllNodes(hasText("Wi-Fi에서만 받기") and isOn()).fetchSemanticsNodes().isNotEmpty() }
        // 화면을 먼저 바꾸고 파일은 그다음에 쓴다.
        val saved = File(app.filesDir, "settings.json")
        waitUntil("설정 저장") { saved.exists() && "\"wifiOnly\":true" in saved.readText() }
    }

    private companion object {
        const val TIMEOUT = 20_000L
    }
}
