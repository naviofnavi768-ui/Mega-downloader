package app.megadownloader.ui

import android.content.Context
import android.text.format.DateUtils
import app.megadownloader.R
import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.link.ContainerException
import app.megadownloader.core.queue.DownloadItem
import app.megadownloader.core.queue.ExtractResult
import app.megadownloader.core.queue.ItemError
import app.megadownloader.core.queue.ItemProgress
import app.megadownloader.core.queue.ItemState
import app.megadownloader.core.queue.Totals
import java.util.Locale

// 코어의 값들을 화면과 알림에 쓸 글로 바꾼다.

private val UNITS = arrayOf("KB", "MB", "GB", "TB")

/** MEGA와 같이 1024 단위로 나타낸다. */
fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var value = bytes.toDouble()
    var unit = -1
    do {
        value /= 1024
        unit++
    } while (value >= 1000 && unit < UNITS.lastIndex)
    val digits = if (value < 10) 2 else if (value < 100) 1 else 0
    return String.format(Locale.getDefault(), "%.${digits}f %s", value, UNITS[unit])
}

fun formatPercent(fraction: Float): String = "${(fraction * 100).toInt()}%"

fun Context.speed(bytesPerSecond: Long): String = getString(R.string.per_second, formatSize(bytesPerSecond))

fun Context.duration(seconds: Long): String {
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24
    return when {
        days >= 100 -> getString(R.string.duration_long)
        days > 0 -> getString(R.string.duration_days, days, hours % 24)
        hours > 0 -> getString(R.string.duration_hours, hours, minutes % 60)
        minutes > 0 -> getString(R.string.duration_minutes, minutes, seconds % 60)
        else -> getString(R.string.duration_seconds, seconds)
    }
}

/** 오늘이면 시각만, 아니면 날짜도 함께. */
fun Context.moment(millis: Long): String {
    val date = if (DateUtils.isToday(millis)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
    return DateUtils.formatDateTime(this, millis, DateUtils.FORMAT_SHOW_TIME or date)
}

/** "45% · 5.3 MB/s · 3분 남음" */
fun Context.pace(totals: Totals, secondsLeft: Long? = totals.secondsLeft): String = listOfNotNull(
    totals.fraction?.let(::formatPercent),
    totals.speed.takeIf { it > 0 }?.let(::speed),
    secondsLeft?.let { getString(R.string.time_left, duration(it)) },
).joinToString(SEPARATOR)

/** 항목의 이름 아래에 보여 줄 한 줄. */
fun Context.describe(item: DownloadItem, progress: ItemProgress?): String {
    val total = item.size.takeIf { it >= 0 }?.let(::formatSize)
    val received = formatSize(progress?.downloaded ?: item.downloaded)
    val amount = if (total == null) null else if ((progress?.downloaded ?: item.downloaded) > 0) getString(R.string.amount_of, received, total) else total
    val parts = when (item.state) {
        ItemState.QUEUED -> listOf(getString(if (item.needsInfo) R.string.state_reading else R.string.state_queued), amount)
        ItemState.DOWNLOADING -> {
            val speed = progress?.speed ?: 0
            val left = if (speed > 0 && item.size > 0) (item.size - progress!!.downloaded).coerceAtLeast(0) / speed else null
            listOf(
                amount,
                if (speed > 0) speed(speed) else getString(R.string.state_connecting),
                left?.let { getString(R.string.time_left, duration(it)) },
            )
        }
        ItemState.PAUSED -> listOf(getString(R.string.state_paused), amount)
        ItemState.CHECKING -> listOf(getString(R.string.state_checking), progress?.fraction?.let(::formatPercent), total)
        ItemState.EXTRACTING -> listOf(getString(R.string.state_extracting), progress?.fraction?.let(::formatPercent), total)
        ItemState.COMPLETED -> listOf(getString(R.string.state_completed), extraction(item.extraction), total)
        ItemState.ERROR -> listOf(item.error?.let(::describe), item.error?.retryAt?.let { getString(R.string.retry_at, moment(it)) })
    }
    return parts.filterNotNull().joinToString(SEPARATOR)
}

fun Context.extraction(result: ExtractResult): String? = when (result) {
    ExtractResult.NONE -> null
    ExtractResult.DONE -> getString(R.string.extract_done)
    ExtractResult.WRONG_PASSWORD -> getString(R.string.extract_wrong_password)
    ExtractResult.UNSUPPORTED -> getString(R.string.extract_unsupported)
    ExtractResult.FAILED -> getString(R.string.extract_failed)
}

fun Context.describe(error: ItemError): String = describe(error.code)

fun Context.describe(code: ErrorCode): String = getString(
    when (code) {
        ErrorCode.NETWORK -> R.string.error_network
        ErrorCode.QUOTA_EXCEEDED -> R.string.error_quota
        ErrorCode.RATE_LIMITED -> R.string.error_rate_limited
        ErrorCode.TEMPORARILY_UNAVAILABLE -> R.string.error_unavailable
        ErrorCode.SERVER -> R.string.error_server
        ErrorCode.LINK_NOT_FOUND -> R.string.error_not_found
        ErrorCode.LINK_BLOCKED -> R.string.error_blocked
        ErrorCode.FOLDER_EMPTY -> R.string.error_folder_empty
        ErrorCode.ACCESS_DENIED -> R.string.error_access
        ErrorCode.KEY_MISSING -> R.string.error_key_missing
        ErrorCode.KEY_INVALID -> R.string.error_key_invalid
        ErrorCode.STORAGE_FULL -> R.string.error_storage_full
        ErrorCode.STORAGE_ERROR -> R.string.error_storage
        ErrorCode.INTEGRITY -> R.string.error_integrity
        ErrorCode.UNSUPPORTED -> R.string.error_unsupported
        ErrorCode.UNKNOWN -> R.string.error_unknown
    },
)

fun Context.describe(error: ContainerException): String = when (error.reason) {
    ContainerException.Reason.MALFORMED -> getString(R.string.container_malformed)
    ContainerException.Reason.ACCOUNT_REQUIRED -> getString(R.string.container_account_required, error.message.orEmpty())
    ContainerException.Reason.REFUSED -> getString(R.string.container_refused)
    ContainerException.Reason.NETWORK -> getString(R.string.container_network)
}

const val SEPARATOR = " · "
