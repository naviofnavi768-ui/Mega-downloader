package app.megadownloader.ui.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.megadownloader.R
import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.extract.ArchiveName
import app.megadownloader.core.queue.DownloadItem
import app.megadownloader.core.queue.DownloadPackage
import app.megadownloader.core.queue.ExtractResult
import app.megadownloader.core.queue.ItemError
import app.megadownloader.core.queue.ItemState
import app.megadownloader.core.queue.MoveTo
import app.megadownloader.core.queue.QueueProgress
import app.megadownloader.core.queue.QueueState
import app.megadownloader.core.queue.Totals
import app.megadownloader.core.server.MimeTypes
import app.megadownloader.ui.ActionIcon
import app.megadownloader.ui.AppIcon
import app.megadownloader.ui.ClickRow
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.SEPARATOR
import app.megadownloader.ui.describe
import app.megadownloader.ui.formatSize
import app.megadownloader.ui.moment
import app.megadownloader.ui.pace
import java.io.File
import kotlinx.coroutines.launch

/** 아래에서 올라오는 상세 화면의 틀. [content]에 넘기는 함수로 닫으면 내려가는 움직임을 마친 뒤 할 일을 한다. */
@Composable
private fun DetailsSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit) {
    val sheet = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismiss, sheetState = sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp).testTag("details")) {
            content { then ->
                scope.launch { sheet.hide() }.invokeOnCompletion {
                    onDismiss()
                    then()
                }
            }
        }
    }
}

@Composable
fun ItemDetails(
    model: MainViewModel,
    state: QueueState,
    pack: DownloadPackage,
    item: DownloadItem,
    progress: State<QueueProgress>,
    onDismiss: () -> Unit,
) = DetailsSheet(onDismiss) { close ->
    val context = LocalContext.current
    val queue = model.container.queue
    val home = model.home
    val ids = setOf(item.id)
    val live by remember(item.id) { derivedStateOf { progress.value.items[item.id] } }
    val file = item.file?.let(::File)

    Heading(iconOf(item), item.displayName)
    Column(Modifier.padding(horizontal = 24.dp)) {
        ProgressBar(item, live)
        val connections = live?.connections?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.connections, it, it) }
        if (item.state != ItemState.ERROR) {
            Text(listOfNotNull(context.describe(item, live), connections).joinToString(SEPARATOR), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item.error?.let { ErrorCard(it) }
    }

    FlowRow(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (item.state) {
            ItemState.QUEUED, ItemState.DOWNLOADING, ItemState.CHECKING ->
                Button({ queue.pause(ids) }) { ButtonLabel(R.drawable.ic_pause, R.string.action_pause) }
            ItemState.PAUSED -> Button({ queue.resume(ids) }) { ButtonLabel(R.drawable.ic_play_arrow, R.string.action_resume) }
            ItemState.ERROR -> {
                val damaged = item.error?.code == ErrorCode.INTEGRITY
                Button({ queue.resume(ids) }) {
                    ButtonLabel(R.drawable.ic_refresh, if (damaged) R.string.action_download_again else R.string.action_retry)
                }
                if (damaged) FilledTonalButton({ queue.accept(item.id) }) { ButtonLabel(R.drawable.ic_check, R.string.action_use_anyway) }
            }
            ItemState.EXTRACTING -> Button({ queue.pause(ids) }) { ButtonLabel(R.drawable.ic_close, R.string.action_stop) }
            ItemState.COMPLETED -> if (file != null) {
                Button({ model.openFile(file) }) { ButtonLabel(R.drawable.ic_open_in_new, R.string.action_open) }
                FilledTonalButton({ model.shareFile(file) }) { ButtonLabel(R.drawable.ic_share, R.string.action_share) }
            }
        }
        if (!item.isFinished && item.name != null && MimeTypes.isPlayable(item.displayName)) {
            FilledTonalButton({ close { model.play(item.link) } }) { ButtonLabel(R.drawable.ic_play_circle, R.string.action_play_online) }
        }
    }

    HorizontalDivider()
    if (item.state == ItemState.PAUSED || item.state == ItemState.QUEUED && !item.forced) {
        ClickRow(stringResource(R.string.action_force), stringResource(R.string.action_force_help), R.drawable.ic_bolt) { close { queue.force(ids) } }
    }
    if (item.state == ItemState.COMPLETED && item.name?.let(ArchiveName::of) != null) {
        val failed = item.extraction == ExtractResult.WRONG_PASSWORD
        ClickRow(stringResource(R.string.action_extract), context.extractHint(item), R.drawable.ic_unarchive) {
            close { if (failed || pack.password.isEmpty()) home.overlay = Overlay.ArchivePassword(item.id) else queue.extract(item.id) }
        }
    }
    if (item.state != ItemState.EXTRACTING && !item.needsInfo) {
        val title = if (item.isFinished) R.string.action_download_again else R.string.action_restart
        val help = if (item.isFinished) R.string.action_download_again_help else R.string.action_restart_help
        ClickRow(stringResource(title), stringResource(help), R.drawable.ic_restart_alt) { close { queue.restart(ids) } }
    }
    if (!item.isFinished) {
        val limit = if (item.speedLimitKb > 0) stringResource(R.string.per_second, formatSize(item.speedLimitKb * 1024L)) else null
        ClickRow(stringResource(R.string.action_speed_limit), limit ?: stringResource(R.string.unlimited), R.drawable.ic_speed) {
            close { home.overlay = Overlay.SpeedLimit(ids, item.speedLimitKb) }
        }
    }
    if (!item.link.hidden) {
        ClickRow(stringResource(R.string.action_copy_link), icon = R.drawable.ic_link) { close { model.copyLinks(listOf(item)) } }
    }
    ClickRow(stringResource(R.string.action_add_to_library), icon = R.drawable.ic_bookmarks) { close { model.addToLibrary(listOf(item)) } }
    ClickRow(stringResource(R.string.package_settings), pack.name, R.drawable.ic_tune) { close { home.overlay = Overlay.EditPackage(pack.id) } }
    val directory = file?.parentFile ?: File(pack.directory)
    ClickRow(stringResource(R.string.action_open_folder), model.container.storage.describe(directory.path), R.drawable.ic_folder) {
        close { model.openDirectory(directory) }
    }
    val single = pack.items.size == 1
    if (if (single) state.packages.size > 1 else true) {
        OrderRow { to -> if (single) queue.movePackage(pack.id, to) else queue.moveItem(item.id, to) }
    }
    ClickRow(stringResource(R.string.action_delete), icon = R.drawable.ic_delete) { close { home.overlay = Overlay.Delete(ids) } }

    HorizontalDivider()
    Facts(
        listOfNotNull(
            item.size.takeIf { it >= 0 }?.let { stringResource(R.string.fact_size) to formatSize(it) },
            file?.let { stringResource(R.string.fact_file) to model.container.storage.describe(it.path) },
            item.completedAt?.let { stringResource(R.string.fact_completed) to context.moment(it) },
        ),
    )
}

@Composable
fun PackageDetails(
    model: MainViewModel,
    state: QueueState,
    pack: DownloadPackage,
    progress: State<QueueProgress>,
    onDismiss: () -> Unit,
) = DetailsSheet(onDismiss) { close ->
    val queue = model.container.queue
    val home = model.home
    val ids = remember(pack.items) { pack.items.mapTo(HashSet()) { it.id } }
    val totals by remember(pack.items) { derivedStateOf { Totals.of(pack.items, progress.value) } }

    Heading(R.drawable.ic_folder, pack.name)
    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val fraction = totals.fraction ?: 0f
        if (totals.completed < totals.count) LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth(), drawStopIndicator = {})
        Text(
            listOf(
                pluralStringResource(R.plurals.completed_of, totals.count, totals.completed, totals.count),
                if (totals.failed > 0) pluralStringResource(R.plurals.failed_count, totals.failed, totals.failed) else "",
                formatSize(totals.size),
                if (totals.completed < totals.count) LocalContext.current.pace(totals) else "",
            ).filter { it.isNotEmpty() }.joinToString(SEPARATOR),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    FlowRow(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pack.items.any { it.state == ItemState.PAUSED || it.state == ItemState.ERROR || it.state == ItemState.QUEUED && !state.running }) {
            Button({ resume(queue, pack.items, state.running) }) { ButtonLabel(R.drawable.ic_play_arrow, R.string.action_resume) }
        }
        if (pack.items.any { it.state == ItemState.DOWNLOADING || it.state == ItemState.CHECKING || it.state == ItemState.QUEUED && state.running }) {
            FilledTonalButton({ queue.pause(ids) }) { ButtonLabel(R.drawable.ic_pause, R.string.action_pause) }
        }
    }

    HorizontalDivider()
    ClickRow(stringResource(R.string.package_settings), stringResource(R.string.package_settings_help), R.drawable.ic_tune) {
        close { home.overlay = Overlay.EditPackage(pack.id) }
    }
    if (pack.items.any { !it.isFinished }) {
        ClickRow(stringResource(R.string.action_speed_limit), stringResource(R.string.speed_limit_each), R.drawable.ic_speed) {
            close { home.overlay = Overlay.SpeedLimit(ids, pack.items.map { it.speedLimitKb }.distinct().singleOrNull() ?: 0) }
        }
    }
    if (pack.items.any { !it.link.hidden }) {
        ClickRow(stringResource(R.string.action_copy_links), icon = R.drawable.ic_link) { close { model.copyLinks(pack.items) } }
    }
    ClickRow(stringResource(R.string.action_add_to_library), icon = R.drawable.ic_bookmarks) { close { model.addToLibrary(pack.items) } }
    val directory = pack.items.firstNotNullOfOrNull { it.file }?.let { File(it).parentFile } ?: File(pack.directory)
    ClickRow(stringResource(R.string.action_open_folder), model.container.storage.describe(directory.path), R.drawable.ic_folder) {
        close { model.openDirectory(directory) }
    }
    if (state.packages.size > 1) OrderRow { queue.movePackage(pack.id, it) }
    ClickRow(stringResource(R.string.action_delete), icon = R.drawable.ic_delete) { close { home.overlay = Overlay.Delete(ids) } }
}

@Composable
private fun Heading(@DrawableRes icon: Int, title: String) = Row(
    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    AppIcon(icon, null, Modifier.padding(top = 2.dp), MaterialTheme.colorScheme.primary)
    SelectionContainer { Text(title, style = MaterialTheme.typography.titleLarge) }
}

@Composable
private fun ErrorCard(error: ItemError) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(context.describe(error), style = MaterialTheme.typography.titleSmall)
            adviceFor(error.code)?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            error.retryAt?.let { Text(stringResource(R.string.retry_at, context.moment(it)), style = MaterialTheme.typography.bodyMedium) }
            // 기록에 남는 것과 같은 글이라 한국어로만 되어 있을 수 있다.
            val korean = LocalConfiguration.current.locales[0].language == "ko"
            error.detail?.takeIf { korean || it.none { letter -> letter in '가'..'힣' } }?.let {
                SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** 사용자가 직접 풀 수 있는 문제에만 방법을 알려 준다. */
private fun adviceFor(code: ErrorCode): Int? = when (code) {
    ErrorCode.QUOTA_EXCEEDED -> R.string.advice_quota
    ErrorCode.LINK_NOT_FOUND -> R.string.advice_not_found
    ErrorCode.KEY_MISSING, ErrorCode.KEY_INVALID -> R.string.advice_key
    ErrorCode.STORAGE_FULL -> R.string.advice_storage_full
    ErrorCode.STORAGE_ERROR -> R.string.advice_storage
    ErrorCode.INTEGRITY -> R.string.advice_integrity
    else -> null
}

private fun android.content.Context.extractHint(item: DownloadItem): String? = when (item.extraction) {
    ExtractResult.DONE -> getString(R.string.extract_again)
    ExtractResult.WRONG_PASSWORD -> getString(R.string.extract_wrong_password)
    ExtractResult.UNSUPPORTED -> getString(R.string.extract_unsupported)
    ExtractResult.FAILED -> getString(R.string.extract_failed)
    ExtractResult.NONE -> null
}

@Composable
private fun ButtonLabel(@DrawableRes icon: Int, label: Int) = Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    AppIcon(icon, null, Modifier.size(18.dp))
    Text(stringResource(label))
}

/** 받는 순서를 바꾼다. 여러 번 누를 수 있도록 누른 뒤에도 닫지 않는다. */
@Composable
private fun OrderRow(onMove: (MoveTo) -> Unit) = Row(
    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    AppIcon(R.drawable.ic_swap_vert, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.order), Modifier.weight(1f).padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
    ActionIcon(R.drawable.ic_vertical_align_top, stringResource(R.string.move_top)) { onMove(MoveTo.TOP) }
    ActionIcon(R.drawable.ic_arrow_upward, stringResource(R.string.move_up)) { onMove(MoveTo.UP) }
    ActionIcon(R.drawable.ic_arrow_downward, stringResource(R.string.move_down)) { onMove(MoveTo.DOWN) }
    ActionIcon(R.drawable.ic_vertical_align_bottom, stringResource(R.string.move_bottom)) { onMove(MoveTo.BOTTOM) }
}

@Composable
private fun Facts(facts: List<Pair<String, String>>) = Column(
    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    for ((label, value) in facts) {
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
