package app.megadownloader

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.queue.DownloadItem
import app.megadownloader.core.queue.DownloadPackage
import app.megadownloader.core.queue.ItemProgress
import app.megadownloader.core.queue.ItemState
import app.megadownloader.core.queue.QueueProgress
import app.megadownloader.core.queue.QueueState
import app.megadownloader.platform.Servers
import app.megadownloader.service.CommandReceiver
import app.megadownloader.service.Notifications
import app.megadownloader.ui.duration
import app.megadownloader.ui.formatSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class NotificationsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun item(id: Long, state: ItemState, downloaded: Long = 0) = DownloadItem(
        id = id,
        link = MegaLink(MegaLink.Kind.FILE, "file$id", "key"),
        name = "$id.bin",
        size = 100 * MB,
        state = state,
        downloaded = downloaded,
    )

    private fun content(
        vararg items: DownloadItem,
        progress: Map<Long, ItemProgress> = emptyMap(),
        streaming: Boolean = false,
        web: Servers.WebStatus = Servers.WebStatus.Off,
    ) = Notifications.progress(
        app,
        QueueState(listOf(DownloadPackage(9, "묶음", directory = "/", items = items.toList())), running = true),
        QueueProgress(progress),
        streaming,
        web,
    ) { "http://192.168.0.5:54322" }

    @Test
    fun `one file shows its name and pace`() {
        val shown = content(
            item(1, ItemState.DOWNLOADING),
            progress = mapOf(1L to ItemProgress(downloaded = 40 * MB, speed = 2 * MB)),
        )
        assertEquals(Notifications.Progress("1.bin", "40% · 2.00 MB/s · 30초 남음", 40, CommandReceiver.PAUSE), shown)
    }

    @Test
    fun `several files are counted`() {
        val shown = content(item(1, ItemState.DOWNLOADING), item(2, ItemState.DOWNLOADING, 100 * MB), item(3, ItemState.QUEUED))
        assertEquals("파일 2개 받는 중", shown.title)
        assertEquals("33% · 1개 대기", shown.text)
    }

    @Test
    @Config(qualifiers = "en")
    fun `speaks english too`() {
        assertEquals("Downloading 2 files", content(item(1, ItemState.DOWNLOADING), item(2, ItemState.DOWNLOADING)).title)
        assertEquals("1h 1m", app.duration(3661))
    }

    @Test
    fun `explains why it stays when nothing is downloading`() {
        val done = item(1, ItemState.COMPLETED)
        assertEquals(CommandReceiver.STOP_STREAM, content(done, streaming = true).action)
        val web = content(done, web = Servers.WebStatus.On(54322))
        assertEquals("http://192.168.0.5:54322", web.text)
        assertEquals(CommandReceiver.STOP_WEB, web.action)
        assertNull("압축 해제는 알림에서 멈추지 않는다", content(item(1, ItemState.EXTRACTING)).action)
    }

    @Test
    fun `formats sizes like MEGA does`() {
        assertEquals("0 B", formatSize(0))
        assertEquals("1023 B", formatSize(1023))
        assertEquals("1.00 KB", formatSize(1024))
        assertEquals("0.98 MB", formatSize(1000 * 1024))
        assertEquals("15.5 MB", formatSize(15 * MB + MB / 2))
        assertEquals("1.50 GB", formatSize(1536 * MB))
    }

    private companion object {
        const val MB = 1024L * 1024
    }
}
