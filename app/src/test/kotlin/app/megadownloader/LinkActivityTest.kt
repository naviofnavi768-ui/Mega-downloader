package app.megadownloader

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.text.SpannableString
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import app.megadownloader.testing.FakeMega
import app.megadownloader.ui.LinkActivity
import app.megadownloader.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 다른 앱이 보낸 링크를 받는 곳. */
@RunWith(RobolectricTestRunner::class)
class LinkActivityTest {
    private val mega = FakeMega()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val link = "https://mega.nz/file/AbCdEfGh#" + "A".repeat(43)

    @Before
    fun setUp() {
        TestApp.mega = mega
    }

    @After
    fun tearDown() = mega.close()

    private fun handler(intent: Intent): String? =
        app.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name

    private fun view(address: String) = Intent(Intent.ACTION_VIEW, address.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)

    @Test
    fun `passes links from other apps to the main screen`() {
        val intents = listOf(
            // 웹 브라우저 등은 꾸민 글을 보내기도 한다.
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, SpannableString("받으세요 $link")),
            Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, link),
            view(link),
        )
        for (intent in intents) {
            assertEquals("$intent", LinkActivity::class.java.name, handler(intent))
            val activity = Robolectric.buildActivity(LinkActivity::class.java, intent).create().get()
            assertTrue("$intent", activity.isFinishing)
            val forwarded = shadowOf(app).nextStartedActivity
            assertEquals("$intent", MainActivity::class.java.name, forwarded.component?.className)
            assertTrue("$intent", link in forwarded.getStringExtra(Intent.EXTRA_TEXT)!!)
        }
    }

    @Test
    fun `opens only download pages of mega`() {
        val expected = LinkActivity::class.java.name
        for (address in listOf(
            "https://mega.nz/folder/AbCdEfGh#key", "https://mega.nz/#!AbCdEfGh!key", "https://mega.co.nz/#F!AbCdEfGh!key",
            "https://mega.nz/embed/AbCdEfGh#key", "mega://enc?abc",
        )) assertEquals(address, expected, handler(view(address)))
        for (address in listOf("https://mega.nz/login", "https://mega.nz/help/s/article", "https://example.com/file/a")) {
            assertEquals(address, null, handler(view(address)))
        }
    }
}
