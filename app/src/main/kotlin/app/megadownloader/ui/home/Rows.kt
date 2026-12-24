package app.megadownloader.ui.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.megadownloader.R
import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.extract.ArchiveName
import app.megadownloader.core.queue.DownloadItem
import app.megadownloader.core.queue.DownloadQueue
import app.megadownloader.core.queue.ExtractResult
import app.megadownloader.core.queue.ItemProgress
import app.megadownloader.core.queue.ItemState
import app.megadownloader.core.queue.QueueProgress
import app.megadownloader.core.queue.Totals
import app.megadownloader.platform.Storage
import app.megadownloader.ui.ActionIcon
import app.megadownloader.ui.AppIcon
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.SEPARATOR
import app.megadownloader.ui.describe
import app.megadownloader.ui.pace
import java.io.File

@Composable
fun ItemRow(
    model: MainViewModel,
    row: ListRow,
    item: DownloadItem,
    running: Boolean,
    progress: State<QueueProgress>,
    modifier: Modifier = Modifier,
) {
    val home = model.home
    val live by remember(item.id) { derivedStateOf { progress.value.items[item.id] } }
    val selecting = home.selection.isNotEmpty()
    val selected = item.id in home.selection
    RowSurface(row, selected, modifier) {
        Row(
            modifier = Modifier
                .combinedClickable(
                    onLongClickLabel = stringResource(R.string.action_select),
                    onLongClick = { home.toggle(setOf(item.id)) },
                    onClick = { if (selecting) home.toggle(setOf(item.id)) else home.overlay = Overlay.ItemDetails(item.id) },
                )
                .semantics { if (selecting) this.selected = selected }
                .heightIn(min = 64.dp)
                .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AppIcon(if (selected) R.drawable.ic_check_circle else iconOf(item), null, tint = tintOf(item, selected))
            Column(Modifier.weight(1f)) {
                Text(item.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                ProgressBar(item, live)
                Text(
                    LocalContext.current.describe(item, live),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.hasProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            QuickAction(model, item, running, enabled = !selecting)
        }
    }
}

@Composable
fun PackageRow(model: MainViewModel, row: ListRow, progress: State<QueueProgress>, modifier: Modifier = Modifier) {
    val home = model.home
    val pack = row.pack
    val ids = remember(pack.items) { pack.items.mapTo(HashSet()) { it.id } }
    val expanded = home.isExpanded(pack)
    val selecting = home.selection.isNotEmpty()
    val totals by remember(pack.items) { derivedStateOf { Totals.of(pack.items, progress.value) } }
    val foldState = stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)
    RowSurface(row, selected = selecting && home.selection.containsAll(ids), modifier) {
        Row(
            modifier = Modifier
                .combinedClickable(
                    onLongClickLabel = stringResource(R.string.action_select),
                    onLongClick = { home.toggle(ids) },
                    onClick = { if (selecting) home.toggle(ids) else home.toggleExpanded(pack) },
                )
                .semantics { stateDescription = foldState }
                .heightIn(min = 64.dp)
                .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AppIcon(
                R.drawable.ic_expand_more,
                null,
                Modifier.rotate(if (expanded) 180f else 0f),
                MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f)) {
                Text(pack.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val done = totals.completed == totals.count
                val fraction = totals.fraction
                if (!done && fraction != null && fraction > 0) {
                    LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth().padding(vertical = 6.dp), drawStopIndicator = {})
                }
                Text(
                    listOf(
                        pluralStringResource(R.plurals.completed_of, totals.count, totals.completed, totals.count),
                        // 접어 두어도 문제가 생긴 것을 알 수 있게 한다.
                        if (totals.failed > 0) pluralStringResource(R.plurals.failed_count, totals.failed, totals.failed) else "",
                        if (done) "" else LocalContext.current.pace(totals),
                    ).filter { it.isNotEmpty() }.joinToString(SEPARATOR),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ActionIcon(R.drawable.ic_more_vert, stringResource(R.string.action_more), enabled = !selecting) {
                home.overlay = Overlay.PackageDetails(pack.id)
            }
        }
    }
}

/** 같은 묶음의 줄들이 하나로 이어져 보이도록 모서리와 간격을 맞춘다. */
@Composable
private fun RowSurface(row: ListRow, selected: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val top = if (row.first) 16.dp else 4.dp
    val bottom = if (row.last) 16.dp else 4.dp
    Surface(
        modifier = modifier.padding(top = if (row.first) 8.dp else 2.dp),
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

/** 받는 중이면 움직이는 막대, 받다 멈췄으면 흐린 막대, 그 밖에는 아무것도 그리지 않는다. */
@Composable
fun ProgressBar(item: DownloadItem, live: ItemProgress?, modifier: Modifier = Modifier) {
    val bar = modifier.fillMaxWidth().padding(vertical = 6.dp)
    val received = live?.downloaded ?: item.downloaded
    val fraction = live?.fraction ?: if (item.size > 0) (received.toDouble() / item.size).toFloat() else null
    when {
        item.state == ItemState.COMPLETED -> Unit
        item.isActive && fraction == null -> LinearProgressIndicator(bar)
        item.isActive -> LinearProgressIndicator({ fraction ?: 0f }, bar, drawStopIndicator = {})
        received > 0 && fraction != null ->
            LinearProgressIndicator({ fraction }, bar, color = MaterialTheme.colorScheme.outline, drawStopIndicator = {})
    }
}

/** 상태마다 가장 자주 할 일 하나. 나머지는 줄을 눌러 여는 상세 화면에 있다. */
@Composable
private fun QuickAction(model: MainViewModel, item: DownloadItem, running: Boolean, enabled: Boolean) {
    val queue = model.container.queue
    val ids = setOf(item.id)
    when (item.state) {
        ItemState.DOWNLOADING, ItemState.CHECKING ->
            ActionIcon(R.drawable.ic_pause, stringResource(R.string.action_pause), enabled = enabled) { queue.pause(ids) }
        ItemState.QUEUED -> if (running || item.forced) {
            ActionIcon(R.drawable.ic_pause, stringResource(R.string.action_pause), enabled = enabled) { queue.pause(ids) }
        } else {
            ActionIcon(R.drawable.ic_play_arrow, stringResource(R.string.action_start), enabled = enabled) { queue.force(ids) }
        }
        ItemState.PAUSED ->
            ActionIcon(R.drawable.ic_play_arrow, stringResource(R.string.action_resume), enabled = enabled) { queue.resume(ids) }
        ItemState.ERROR -> ActionIcon(R.drawable.ic_refresh, stringResource(R.string.action_retry), enabled = enabled) {
            // 손상된 파일은 다시 받을지 그대로 쓸지 먼저 고르게 한다.
            if (item.error?.code == ErrorCode.INTEGRITY) model.home.overlay = Overlay.ItemDetails(item.id) else queue.resume(ids)
        }
        ItemState.COMPLETED -> ActionIcon(R.drawable.ic_open_in_new, stringResource(R.string.action_open), enabled = enabled) {
            item.file?.let { model.openFile(File(it)) }
        }
        ItemState.EXTRACTING -> ActionIcon(R.drawable.ic_close, stringResource(R.string.action_stop), enabled = enabled) { queue.pause(ids) }
    }
}

/** 받지 못했거나, 받았지만 압축을 풀지 못했다. */
private val DownloadItem.hasProblem: Boolean
    get() = state == ItemState.ERROR ||
        state == ItemState.COMPLETED && extraction != ExtractResult.NONE && extraction != ExtractResult.DONE

@Composable
private fun tintOf(item: DownloadItem, selected: Boolean): Color = when {
    selected -> MaterialTheme.colorScheme.onSecondaryContainer
    item.state == ItemState.ERROR -> MaterialTheme.colorScheme.error
    item.isActive || item.state == ItemState.COMPLETED -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@DrawableRes
fun iconOf(item: DownloadItem): Int = when {
    item.isUnresolvedFolder -> R.drawable.ic_folder
    item.name == null -> R.drawable.ic_link
    else -> iconOf(item.name.orEmpty())
}

@DrawableRes
fun iconOf(name: String): Int {
    val type = Storage.mimeType(name)
    return when {
        ArchiveName.of(name) != null -> R.drawable.ic_folder_zip
        name.endsWith(".apk", ignoreCase = true) -> R.drawable.ic_android
        type.startsWith("video/") -> R.drawable.ic_movie
        type.startsWith("audio/") -> R.drawable.ic_audiotrack
        type.startsWith("image/") -> R.drawable.ic_image
        type.startsWith("text/") || name.substringAfterLast('.', "").lowercase() in DOCUMENTS -> R.drawable.ic_description
        else -> R.drawable.ic_insert_drive_file
    }
}

private val DOCUMENTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "hwp", "hwpx", "odt", "rtf", "epub")

/** 고른 항목들을 이어받는다. 목록 전체가 멈춰 있으면 대기 중인 것도 바로 시작한다. */
fun resume(queue: DownloadQueue, items: List<DownloadItem>, running: Boolean) {
    queue.resume(items.mapTo(HashSet()) { it.id })
    if (!running) queue.force(items.filter { it.state == ItemState.QUEUED }.mapTo(HashSet()) { it.id })
}
