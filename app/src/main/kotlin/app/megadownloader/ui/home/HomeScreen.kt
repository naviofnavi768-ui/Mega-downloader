package app.megadownloader.ui.home

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.R
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.queue.DownloadItem
import app.megadownloader.core.queue.DownloadPackage
import app.megadownloader.core.queue.ItemState
import app.megadownloader.core.queue.QueueProgress
import app.megadownloader.core.queue.QueueState
import app.megadownloader.core.queue.QueueStatus
import app.megadownloader.ui.ActionIcon
import app.megadownloader.ui.AppIcon
import app.megadownloader.ui.EmptyState
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.SEPARATOR
import app.megadownloader.ui.Screen
import app.megadownloader.ui.duration
import app.megadownloader.ui.formatPercent
import app.megadownloader.ui.moment
import app.megadownloader.ui.speed

@Composable
fun HomeScreen(model: MainViewModel, snackbar: SnackbarHostState) {
    val queue = model.container.queue
    val home = model.home
    val state by queue.state.collectAsStateWithLifecycle()
    // 1초마다 바뀌므로 값을 여기서 읽지 않고, 실제로 쓰는 줄에서만 읽는다.
    val progress = queue.progress.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    LaunchedEffect(state.packages) { home.retain(state.items.mapTo(HashSet()) { it.id }) }
    BackHandler(home.selection.isNotEmpty(), home::clearSelection)

    Scaffold(
        topBar = {
            Column {
                if (home.selection.isEmpty()) MainBar(model, state) else SelectionBar(model, state)
                StatusStrip(model, state, progress)
            }
        },
        floatingActionButton = {
            if (home.selection.isEmpty()) {
                ExtendedFloatingActionButton(
                    text = { Text(stringResource(R.string.add_title)) },
                    // 글은 화면 낭독기가 읽지 않게 되어 있어 아이콘에 이름을 붙인다.
                    icon = { AppIcon(R.drawable.ic_add, stringResource(R.string.add_title)) },
                    onClick = { model.open(Screen.ADD) },
                    modifier = Modifier.testTag("add"),
                    expanded = !list.canScrollBackward,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (state.packages.isEmpty()) {
            Welcome(model, Modifier.fillMaxSize().padding(padding))
        } else {
            val direction = LocalLayoutDirection.current
            val rows = rows(state.packages, home)
            // 목록이 길어도 방금 추가한 것이 보이게 한다.
            LaunchedEffect(home.reveal, rows) {
                val index = rows.indexOfFirst { it.pack.id == home.reveal }
                if (index < 0) return@LaunchedEffect
                list.scrollToItem(index)
                home.reveal = null
            }
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().testTag("list"),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(
                    start = padding.calculateStartPadding(direction) + 12.dp,
                    end = padding.calculateEndPadding(direction) + 12.dp,
                    top = padding.calculateTopPadding() + 4.dp,
                    // 마지막 줄이 추가 단추에 가리지 않게 한다.
                    bottom = padding.calculateBottomPadding() + 96.dp,
                ),
            ) {
                items(rows, key = { it.key }, contentType = { it.item == null }) { row ->
                    val modifier = Modifier.animateItem().widthIn(max = MAX_WIDTH).fillMaxWidth()
                    if (row.item == null) {
                        PackageRow(model, row, progress, modifier)
                    } else {
                        ItemRow(model, row, row.item, state.running, progress, modifier)
                    }
                }
            }
        }
    }
    Overlays(model, state, progress)
}

/** 목록의 한 줄. [item]이 null이면 묶음의 머리줄이다. */
class ListRow(val pack: DownloadPackage, val item: DownloadItem?, val first: Boolean, val last: Boolean) {
    val key: String get() = if (item == null) "package ${pack.id}" else "item ${item.id}"
}

/** 파일이 하나뿐인 묶음은 머리줄 없이 파일만 보여 준다. */
@Composable
private fun rows(packages: List<DownloadPackage>, home: HomeState): List<ListRow> {
    val current by remember(packages) {
        derivedStateOf {
            buildList {
                for (pack in packages) {
                    val single = pack.items.size == 1
                    val expanded = single || home.isExpanded(pack)
                    if (!single) add(ListRow(pack, null, first = true, last = !expanded))
                    if (expanded) {
                        pack.items.forEachIndexed { index, item ->
                            add(ListRow(pack, item, first = single, last = index == pack.items.lastIndex))
                        }
                    }
                }
            }
        }
    }
    return current
}

@Composable
private fun MainBar(model: MainViewModel, state: QueueState) {
    val queue = model.container.queue
    var menu by remember { mutableStateOf(false) }
    val working = state.hasPending || state.items.any { it.state == ItemState.DOWNLOADING || it.state == ItemState.CHECKING }
    TopAppBar(
        title = { Text(stringResource(R.string.app_name)) },
        actions = {
            if (working) {
                ActionIcon(R.drawable.ic_pause, stringResource(R.string.action_pause_all), Modifier.testTag("pauseAll")) { queue.pause() }
            } else if (state.items.any { it.isLeft }) {
                ActionIcon(R.drawable.ic_play_arrow, stringResource(R.string.action_start_all), Modifier.testTag("startAll")) { queue.start() }
            }
            Box {
                ActionIcon(R.drawable.ic_more_vert, stringResource(R.string.action_more), Modifier.testTag("menu")) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    if (state.items.any { it.state == ItemState.COMPLETED }) {
                        MenuItem(R.drawable.ic_done_all, R.string.action_clear_completed) {
                            menu = false
                            queue.clearCompleted()
                        }
                    }
                    for ((screen, icon, label) in DESTINATIONS) {
                        MenuItem(icon, label) {
                            menu = false
                            model.open(screen)
                        }
                    }
                }
            }
        },
    )
}

private val DESTINATIONS = listOf(
    Triple(Screen.LIBRARY, R.drawable.ic_bookmarks, R.string.library_title),
    Triple(Screen.TOOLS, R.drawable.ic_handyman, R.string.tools_title),
    Triple(Screen.LOG, R.drawable.ic_history, R.string.log_title),
    Triple(Screen.SETTINGS, R.drawable.ic_settings, R.string.settings_title),
    Triple(Screen.ABOUT, R.drawable.ic_info, R.string.about_title),
)

@Composable
private fun MenuItem(@DrawableRes icon: Int, label: Int, onClick: () -> Unit) =
    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = onClick, leadingIcon = { AppIcon(icon, null) })

@Composable
private fun SelectionBar(model: MainViewModel, state: QueueState) {
    val queue = model.container.queue
    val home = model.home
    val ids = home.selection
    val items = remember(state.packages, ids) { state.items.filter { it.id in ids }.toList() }
    var menu by remember { mutableStateOf(false) }

    fun finish(action: () -> Unit) {
        menu = false
        action()
        home.clearSelection()
    }

    TopAppBar(
        title = { Text(pluralStringResource(R.plurals.selected_count, ids.size, ids.size)) },
        navigationIcon = { ActionIcon(R.drawable.ic_close, stringResource(R.string.action_clear_selection), onClick = home::clearSelection) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        actions = {
            ActionIcon(R.drawable.ic_play_arrow, stringResource(R.string.action_resume)) { finish { resume(queue, items, state.running) } }
            ActionIcon(R.drawable.ic_pause, stringResource(R.string.action_pause)) { finish { queue.pause(ids) } }
            ActionIcon(R.drawable.ic_delete, stringResource(R.string.action_delete)) { home.overlay = Overlay.Delete(ids) }
            Box {
                ActionIcon(R.drawable.ic_more_vert, stringResource(R.string.action_more)) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    MenuItem(R.drawable.ic_select_all, R.string.action_select_all) {
                        menu = false
                        home.select(state.items.mapTo(HashSet()) { it.id })
                    }
                    MenuItem(R.drawable.ic_bolt, R.string.action_force) { finish { queue.force(ids) } }
                    MenuItem(R.drawable.ic_speed, R.string.action_speed_limit) {
                        menu = false
                        home.overlay = Overlay.SpeedLimit(ids, items.map { it.speedLimitKb }.distinct().singleOrNull() ?: 0)
                    }
                    MenuItem(R.drawable.ic_link, R.string.action_copy_links) { finish { model.copyLinks(items) } }
                    MenuItem(R.drawable.ic_bookmarks, R.string.action_add_to_library) { finish { model.addToLibrary(items) } }
                }
            }
        },
    )
}

/** 전체가 지금 무엇을 하는지 한 줄로 보여 준다. 할 말이 없으면 자리를 차지하지 않는다. */
@Composable
private fun StatusStrip(model: MainViewModel, state: QueueState, progress: State<QueueProgress>) {
    val context = LocalContext.current
    val queue = model.container.queue
    val settings by model.container.settings.collectAsStateWithLifecycle()
    val status by remember(state) { derivedStateOf { QueueStatus.of(state, progress.value) } }
    val retry: @Composable () -> Unit = { TextButton({ queue.retryNow() }) { Text(stringResource(R.string.action_retry_now)) } }
    val start: @Composable () -> Unit = { FilledTonalButton({ queue.start() }) { Text(stringResource(R.string.action_resume)) } }

    when (val current = status) {
        QueueStatus.Idle -> Unit
        is QueueStatus.Downloading -> Strip(
            icon = R.drawable.ic_download,
            title = listOfNotNull(
                pluralStringResource(R.plurals.notification_downloading, current.active.size, current.active.size),
                current.waiting.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.waiting_count, it, it) },
            ).joinToString(SEPARATOR),
            detail = listOfNotNull(
                context.speed(current.totals.speed),
                current.secondsLeft?.let { stringResource(R.string.time_left, context.duration(it)) },
            ).joinToString(SEPARATOR),
        )
        is QueueStatus.Checking ->
            Strip(R.drawable.ic_security, stringResource(R.string.state_checking), formatPercent(current.fraction))
        is QueueStatus.Extracting ->
            Strip(R.drawable.ic_folder_zip, stringResource(R.string.state_extracting), formatPercent(current.fraction))
        QueueStatus.Preparing -> Strip(R.drawable.ic_schedule, stringResource(R.string.status_preparing))
        QueueStatus.WaitingForNetwork -> Strip(
            icon = R.drawable.ic_wifi_off,
            title = stringResource(R.string.status_network),
            detail = stringResource(if (settings.wifiOnly) R.string.status_wifi_detail else R.string.status_network_detail),
            warning = true,
        )
        is QueueStatus.QuotaExceeded -> Strip(
            icon = R.drawable.ic_schedule,
            title = stringResource(R.string.status_quota),
            detail = stringResource(R.string.status_quota_detail, context.moment(current.until)),
            warning = true,
            action = retry,
        )
        is QueueStatus.WaitingToRetry -> Strip(
            icon = R.drawable.ic_schedule,
            title = stringResource(R.string.status_retry),
            detail = stringResource(R.string.retry_at, context.moment(current.at)),
            warning = true,
            action = retry,
        )
        is QueueStatus.Stopped -> Strip(
            icon = R.drawable.ic_pause,
            title = stringResource(R.string.status_stopped),
            detail = pluralStringResource(R.plurals.remaining_count, current.remaining, current.remaining),
            action = start,
        )
    }
}

@Composable
private fun Strip(
    @DrawableRes icon: Int,
    title: String,
    detail: String = "",
    warning: Boolean = false,
    action: @Composable () -> Unit = {},
) = Surface(
    modifier = Modifier.fillMaxWidth(),
    color = if (warning) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
) {
    Row(
        modifier = Modifier.heightIn(min = 52.dp).padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AppIcon(icon, null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        action()
    }
}

@Composable
private fun Welcome(model: MainViewModel, modifier: Modifier) {
    val nothing = stringResource(R.string.clipboard_no_link)
    EmptyState(
        icon = R.drawable.ic_download,
        title = stringResource(R.string.welcome_title),
        text = stringResource(R.string.welcome_text),
        modifier = modifier,
    ) {
        FilledTonalButton({
            val text = model.clipboardText()
            if (text != null && LinkParser.containsLink(text)) model.addText(text) else model.show(nothing)
        }) { Text(stringResource(R.string.action_paste_link)) }
    }
}

private val MAX_WIDTH = 840.dp
