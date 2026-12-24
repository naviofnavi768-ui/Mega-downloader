package app.megadownloader.core.queue

import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.link.MegaLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueStatusTest {
    private fun item(id: Long, state: ItemState, size: Long = 1000, downloaded: Long = 0, retryAt: Long? = null, forced: Boolean = false) =
        DownloadItem(
            id = id,
            link = MegaLink(MegaLink.Kind.FILE, "file$id", "key"),
            name = "$id.bin",
            size = size,
            state = state,
            downloaded = downloaded,
            error = retryAt?.let { ItemError(ErrorCode.NETWORK, retryAt = it) },
            forced = forced,
        )

    private fun state(vararg items: DownloadItem, running: Boolean = true) =
        QueueState(listOf(DownloadPackage(100, "p", directory = "/", items = items.toList())), running = running)

    private fun status(state: QueueState, progress: Map<Long, ItemProgress> = emptyMap()) = QueueStatus.of(state, QueueProgress(progress))

    @Test
    fun `sums up a package including files of unknown size`() {
        val items = listOf(
            item(1, ItemState.COMPLETED, downloaded = 1000),
            item(2, ItemState.DOWNLOADING, downloaded = 100),
            item(3, ItemState.QUEUED, size = -1),
        )
        val totals = Totals.of(items, QueueProgress(mapOf(2L to ItemProgress(downloaded = 500, speed = 50))))
        assertEquals(Totals(count = 3, completed = 1, failed = 0, size = 2000, downloaded = 1500, speed = 50), totals)
        assertEquals(0.75f, totals.fraction)
        assertEquals(10L, totals.secondsLeft)
        assertNull(Totals.of(listOf(item(3, ItemState.QUEUED, size = -1)), QueueProgress()).fraction)
    }

    @Test
    fun `time left covers everything that will be downloaded`() {
        val state = state(
            item(1, ItemState.DOWNLOADING),
            item(2, ItemState.QUEUED),
            item(3, ItemState.PAUSED),
            item(4, ItemState.COMPLETED, downloaded = 1000),
        )
        val status = status(state, mapOf(1L to ItemProgress(downloaded = 500, speed = 100))) as QueueStatus.Downloading
        assertEquals(1, status.waiting)
        assertEquals("멈춘 파일은 세지 않는다", 15L, status.secondsLeft)
        assertEquals(1500L, status.totals.downloaded)
    }

    @Test
    fun `tells why nothing is happening`() {
        val queued = item(1, ItemState.QUEUED)
        assertEquals(QueueStatus.Idle, status(QueueState()))
        assertEquals(QueueStatus.Idle, status(state(item(1, ItemState.COMPLETED), item(2, ItemState.ERROR))))
        assertEquals(QueueStatus.Stopped(2), status(state(queued, item(2, ItemState.PAUSED), running = false)))
        assertEquals(QueueStatus.Stopped(1), status(state(item(2, ItemState.PAUSED))))
        assertEquals(QueueStatus.Preparing, status(state(queued)))
        assertEquals(QueueStatus.WaitingForNetwork, status(state(queued).copy(waitingForNetwork = true, quotaUntil = 5)))
        assertEquals(QueueStatus.QuotaExceeded(5), status(state(queued).copy(quotaUntil = 5, wakeAt = 5)))
        assertEquals(QueueStatus.WaitingToRetry(9), status(state(item(1, ItemState.ERROR, retryAt = 9)).copy(wakeAt = 9)))
        assertEquals(QueueStatus.Preparing, status(state(item(1, ItemState.ERROR, retryAt = 9), queued).copy(wakeAt = 9)))
        assertTrue(status(state(queued, item(2, ItemState.EXTRACTING))) is QueueStatus.Extracting)
        assertTrue(status(state(queued, item(2, ItemState.CHECKING))) is QueueStatus.Checking)
    }

    @Test
    fun `a forced item works even when everything else is stopped`() {
        assertEquals(QueueStatus.Preparing, status(state(item(1, ItemState.QUEUED, forced = true), item(2, ItemState.QUEUED), running = false)))
    }
}
