package app.megadownloader.core.queue

/** 항목 여러 개를 합친 진행 상황. 크기를 아직 모르는 항목은 [size]와 [downloaded]에서 빠진다. */
data class Totals(
    val count: Int,
    val completed: Int,
    val failed: Int,
    val size: Long,
    val downloaded: Long,
    /** 바이트/초. */
    val speed: Long,
) {
    val fraction: Float? get() = if (size > 0) (downloaded.toDouble() / size).toFloat().coerceIn(0f, 1f) else null

    /** 지금 속도로 다 받을 때까지 남은 시간(초). */
    val secondsLeft: Long? get() = if (speed > 0 && downloaded < size) (size - downloaded) / speed else null

    companion object {
        fun of(items: Iterable<DownloadItem>, progress: QueueProgress): Totals {
            var count = 0
            var completed = 0
            var failed = 0
            var size = 0L
            var downloaded = 0L
            var speed = 0L
            for (item in items) {
                count++
                if (item.isFinished) completed++
                if (item.state == ItemState.ERROR) failed++
                val live = progress.items[item.id]
                speed += live?.speed ?: 0
                if (item.size < 0) continue
                size += item.size
                downloaded += (if (item.isFinished) item.size else live?.downloaded ?: item.downloaded).coerceAtMost(item.size)
            }
            return Totals(count, completed, failed, size, downloaded, speed)
        }
    }
}

/** 목록 전체가 지금 무엇을 하고 있는지. 여러 가지가 겹치면 사용자가 먼저 알아야 할 것 하나를 고른다. */
sealed interface QueueStatus {
    /** @param totals 지금 받고 있는 파일이 든 묶음들의 합계. */
    data class Downloading(val active: List<DownloadItem>, val waiting: Int, val totals: Totals, val secondsLeft: Long?) : QueueStatus

    data class Checking(val item: DownloadItem, val fraction: Float) : QueueStatus
    data class Extracting(val item: DownloadItem, val fraction: Float) : QueueStatus

    /** 이름과 크기를 확인하고 있거나 곧 받기 시작한다. */
    data object Preparing : QueueStatus
    data object WaitingForNetwork : QueueStatus
    data class QuotaExceeded(val until: Long) : QueueStatus
    data class WaitingToRetry(val at: Long) : QueueStatus

    /** 사용자가 멈춰 두었고, 받을 것이 [remaining]개 남았다. */
    data class Stopped(val remaining: Int) : QueueStatus
    data object Idle : QueueStatus

    companion object {
        fun of(state: QueueState, progress: QueueProgress): QueueStatus {
            val active = state.items.filter { it.state == ItemState.DOWNLOADING }.toList()
            if (active.isNotEmpty()) return downloading(state, progress, active)
            for (item in state.items) {
                val fraction = progress.items[item.id]?.fraction ?: 0f
                if (item.state == ItemState.CHECKING) return Checking(item, fraction)
                if (item.state == ItemState.EXTRACTING) return Extracting(item, fraction)
            }
            val retryAt = state.wakeAt
            return when {
                !state.hasPending -> state.items.count { it.isLeft }.let { if (it > 0) Stopped(it) else Idle }
                state.waitingForNetwork -> WaitingForNetwork
                state.quotaUntil != null -> QuotaExceeded(state.quotaUntil)
                state.items.none { it.state == ItemState.QUEUED && it.canRun(state) } && retryAt != null -> WaitingToRetry(retryAt)
                else -> Preparing
            }
        }

        private fun downloading(state: QueueState, progress: QueueProgress, active: List<DownloadItem>): Downloading {
            val ids = active.mapTo(HashSet()) { it.id }
            val waiting = state.items.filter { it.state == ItemState.QUEUED && it.canRun(state) }.toList()
            return Downloading(
                active = active,
                waiting = waiting.size,
                totals = Totals.of(state.packages.filter { pack -> pack.items.any { it.id in ids } }.flatMap { it.items }, progress),
                secondsLeft = Totals.of(active + waiting, progress).secondsLeft,
            )
        }

        private fun DownloadItem.canRun(state: QueueState) = state.running || forced
    }
}
