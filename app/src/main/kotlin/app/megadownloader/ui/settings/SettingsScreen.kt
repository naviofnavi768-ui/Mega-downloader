package app.megadownloader.ui.settings

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import android.provider.Settings.EXTRA_APP_PACKAGE
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.R
import app.megadownloader.core.settings.ElcAccount
import app.megadownloader.core.settings.ProxySettings
import app.megadownloader.core.settings.Settings
import app.megadownloader.core.settings.ThemeMode
import app.megadownloader.platform.Servers
import app.megadownloader.service.Notifications
import app.megadownloader.ui.ActionIcon
import app.megadownloader.ui.BackBar
import app.megadownloader.ui.ChoiceDialog
import app.megadownloader.ui.ClickRow
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.SectionTitle
import app.megadownloader.ui.SettingRow
import app.megadownloader.ui.SwitchRow
import app.megadownloader.ui.TextDialog
import app.megadownloader.ui.formatSize
import app.megadownloader.ui.home.SpeedLimitDialog
import app.megadownloader.ui.rememberDirectoryPicker
import app.megadownloader.ui.theme.supportsDynamicColor

/** 설정 화면에서 띄울 수 있는 대화상자. */
private enum class Editing { SPEED, RETRY, THEME, STREAM_PORT, WEB_ENABLE, WEB_PASSWORD, WEB_PORT, WEB_SESSION, PROXY }

@Composable
fun SettingsScreen(model: MainViewModel, snackbar: SnackbarHostState) {
    val settings by model.container.settings.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Editing?>(null) }
    // 시스템 설정 화면에 다녀오면 권한 상태를 다시 읽는다.
    var visits by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { visits++ }

    Scaffold(
        topBar = { BackBar(stringResource(R.string.settings_title), model::back) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().testTag("settings").verticalScroll(rememberScrollState()).padding(padding).padding(bottom = 24.dp)) {
            Downloads(model, settings) { editing = it }
            Network(model, settings) { editing = it }
            Archives(model, settings)
            Look(model, settings) { editing = it }
            Streaming(model, settings) { editing = it }
            Web(model, settings) { editing = it }
            Accounts(model, settings.elcAccounts)
            System(model, visits)
        }
    }
    editing?.let { Editor(it, settings, model::updateSettings) { editing = null } }
}

@Composable
private fun Downloads(model: MainViewModel, settings: Settings, edit: (Editing) -> Unit) {
    val storage = model.container.storage
    val directory = settings.downloadDirectory.ifBlank { storage.sharedDirectory.path }
    val pick = rememberDirectoryPicker(model, directory) { path -> model.updateSettings { it.copy(downloadDirectory = path) } }
    SectionTitle(stringResource(R.string.section_downloads))
    ClickRow(
        title = stringResource(R.string.save_to),
        summary = storage.describe(directory),
        trailing = {
            if (settings.downloadDirectory.isNotBlank()) {
                TextButton({ model.updateSettings { it.copy(downloadDirectory = "") } }) { Text(stringResource(R.string.action_reset)) }
            }
        },
        onClick = pick,
    )
    SwitchRow(stringResource(R.string.make_folder), settings.folderPerPackage, stringResource(R.string.make_folder_help)) { on ->
        model.updateSettings { it.copy(folderPerPackage = on) }
    }
    StepperRow(stringResource(R.string.max_downloads), settings.maxDownloads, 1..Settings.MAX_DOWNLOADS) { value ->
        model.updateSettings { it.copy(maxDownloads = value) }
    }
    StepperRow(
        stringResource(R.string.connections_per_file),
        settings.connectionsPerFile,
        1..Settings.MAX_CONNECTIONS,
        stringResource(R.string.connections_help),
    ) { value -> model.updateSettings { it.copy(connectionsPerFile = value) } }
    ClickRow(stringResource(R.string.total_speed_limit), speedText(settings.speedLimitKb)) { edit(Editing.SPEED) }
    SwitchRow(stringResource(R.string.verify_integrity), settings.verifyIntegrity, stringResource(R.string.verify_integrity_help)) { on ->
        model.updateSettings { it.copy(verifyIntegrity = on) }
    }
    SwitchRow(stringResource(R.string.start_on_launch), settings.startOnLaunch, stringResource(R.string.start_on_launch_help)) { on ->
        model.updateSettings { it.copy(startOnLaunch = on) }
    }
    SwitchRow(stringResource(R.string.resume_after_boot), settings.resumeAfterBoot) { on ->
        model.updateSettings { it.copy(resumeAfterBoot = on) }
    }
    SwitchRow(stringResource(R.string.retry_errors), settings.retryErrors, stringResource(R.string.retry_errors_help)) { on ->
        model.updateSettings { it.copy(retryErrors = on) }
    }
    if (settings.retryErrors) {
        ClickRow(
            stringResource(R.string.retry_interval),
            pluralStringResource(R.plurals.minutes_at_most, settings.retryMinutes, settings.retryMinutes),
        ) { edit(Editing.RETRY) }
    }
}

@Composable
private fun Network(model: MainViewModel, settings: Settings, edit: (Editing) -> Unit) {
    SectionTitle(stringResource(R.string.section_network))
    SwitchRow(stringResource(R.string.wifi_only), settings.wifiOnly, stringResource(R.string.wifi_only_help)) { on ->
        model.updateSettings { it.copy(wifiOnly = on) }
    }
    val proxy = settings.proxy
    ClickRow(
        stringResource(R.string.proxy),
        if (proxy.isActive) "${proxy.host}:${proxy.port}" else stringResource(R.string.not_used),
    ) { edit(Editing.PROXY) }
}

@Composable
private fun Archives(model: MainViewModel, settings: Settings) {
    SectionTitle(stringResource(R.string.section_archives))
    SwitchRow(stringResource(R.string.extract_default), settings.extractByDefault, stringResource(R.string.extract_default_help)) { on ->
        model.updateSettings { it.copy(extractByDefault = on) }
    }
    SwitchRow(stringResource(R.string.delete_archives), settings.deleteArchives, stringResource(R.string.delete_archives_help)) { on ->
        model.updateSettings { it.copy(deleteArchives = on) }
    }
}

@Composable
private fun Look(model: MainViewModel, settings: Settings, edit: (Editing) -> Unit) {
    SectionTitle(stringResource(R.string.section_look))
    ClickRow(stringResource(R.string.theme), stringResource(settings.theme.label)) { edit(Editing.THEME) }
    if (supportsDynamicColor) {
        SwitchRow(stringResource(R.string.dynamic_color), settings.dynamicColor, stringResource(R.string.dynamic_color_help)) { on ->
            model.updateSettings { it.copy(dynamicColor = on) }
        }
    }
    SwitchRow(stringResource(R.string.watch_clipboard), settings.watchClipboard, stringResource(R.string.watch_clipboard_help)) { on ->
        model.updateSettings { it.copy(watchClipboard = on) }
    }
    SwitchRow(stringResource(R.string.notify_complete), settings.notifyOnComplete) { on ->
        model.updateSettings { it.copy(notifyOnComplete = on) }
    }
}

@Composable
private fun Streaming(model: MainViewModel, settings: Settings, edit: (Editing) -> Unit) {
    SectionTitle(stringResource(R.string.section_streaming))
    SwitchRow(stringResource(R.string.stream_lan), settings.streaming.allowLan, stringResource(R.string.stream_lan_help)) { on ->
        model.updateSettings { it.copy(streaming = it.streaming.copy(allowLan = on)) }
    }
    ClickRow(stringResource(R.string.port), settings.streaming.port.toString()) { edit(Editing.STREAM_PORT) }
}

@Composable
private fun Web(model: MainViewModel, settings: Settings, edit: (Editing) -> Unit) {
    val servers = model.container.servers
    val status by servers.web.collectAsStateWithLifecycle()
    val address = remember(status) { servers.webAddress() }
    SectionTitle(stringResource(R.string.section_web))
    SwitchRow(stringResource(R.string.web_enable), settings.web.enabled, stringResource(R.string.web_help)) { on ->
        // 비밀번호 없이는 켤 수 없으므로 먼저 정하게 한다.
        if (on && settings.web.password.length < Settings.MIN_PASSWORD) edit(Editing.WEB_ENABLE) else {
            model.updateSettings { it.copy(web = it.web.copy(enabled = on)) }
        }
    }
    when {
        status is Servers.WebStatus.On && address != null -> ClickRow(
            title = stringResource(R.string.web_address),
            summary = address,
            summaryColor = MaterialTheme.colorScheme.primary,
            trailing = { ActionIcon(R.drawable.ic_content_copy, stringResource(R.string.action_copy)) { model.copy(address) } },
        ) { model.share(address) }
        status is Servers.WebStatus.On -> SettingRow(stringResource(R.string.web_address), summary = stringResource(R.string.web_no_network))
        status is Servers.WebStatus.Failed -> SettingRow(
            stringResource(R.string.web_failed),
            summary = stringResource(R.string.web_failed_help),
            summaryColor = MaterialTheme.colorScheme.error,
        )
    }
    ClickRow(
        stringResource(R.string.web_password),
        stringResource(if (settings.web.password.isEmpty()) R.string.not_set else R.string.is_set),
    ) { edit(Editing.WEB_PASSWORD) }
    ClickRow(stringResource(R.string.port), settings.web.port.toString()) { edit(Editing.WEB_PORT) }
    val minutes = settings.web.sessionMinutes
    ClickRow(
        stringResource(R.string.web_session),
        if (minutes == 0) stringResource(R.string.web_session_never) else pluralStringResource(R.plurals.minutes, minutes, minutes),
    ) { edit(Editing.WEB_SESSION) }
}

/** 시스템이 정하는 것들. 이 앱에서는 상태를 보여 주고 바꿀 수 있는 화면으로 보낸다. */
@SuppressLint("BatteryLife")
@Composable
private fun System(model: MainViewModel, visits: Int) {
    val context = LocalContext.current
    val storage = model.container.storage
    val packageUri = Uri.fromParts("package", context.packageName, null)
    val unavailable = stringResource(R.string.no_such_settings)
    val batteryFree = remember(visits) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val notifications = remember(visits) { Notifications.areAllowed(context) }
    val fullAccess = remember(visits) { storage.hasFullAccess }

    SectionTitle(stringResource(R.string.section_system))
    ClickRow(
        title = stringResource(R.string.battery),
        summary = stringResource(if (batteryFree) R.string.battery_free else R.string.battery_limited),
        enabled = !batteryFree,
    ) { model.launch(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri), unavailable) }
    ClickRow(
        title = stringResource(R.string.notifications),
        summary = stringResource(if (notifications) R.string.allowed else R.string.notifications_denied),
    ) { model.launch(Intent(ACTION_APP_NOTIFICATION_SETTINGS).putExtra(EXTRA_APP_PACKAGE, context.packageName), unavailable) }
    storage.fullAccessIntent()?.let { intent ->
        ClickRow(
            title = stringResource(R.string.full_access_title),
            summary = stringResource(if (fullAccess) R.string.allowed else R.string.full_access_help),
        ) { model.launch(intent, unavailable) }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ClickRow(stringResource(R.string.open_links), stringResource(R.string.open_links_help)) {
            model.launch(Intent(ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, packageUri), unavailable)
        }
    }
}

@Composable
private fun Editor(editing: Editing, settings: Settings, update: ((Settings) -> Settings) -> Unit, close: () -> Unit) {
    fun save(change: (Settings) -> Settings) {
        update(change)
        close()
    }
    val number = stringResource(R.string.number_invalid)
    val portRange = stringResource(R.string.port_invalid, Settings.PORTS.first, Settings.PORTS.last)
    val portTaken = stringResource(R.string.port_taken)
    val passwordShort = stringResource(R.string.password_short, Settings.MIN_PASSWORD)

    fun portProblem(text: String, other: Int): String? = when (text.trim().toIntOrNull()) {
        null, !in Settings.PORTS -> portRange
        other -> portTaken
        else -> null
    }

    when (editing) {
        Editing.SPEED -> SpeedLimitDialog(settings.speedLimitKb, stringResource(R.string.total_speed_limit), close) { limit ->
            save { it.copy(speedLimitKb = limit) }
        }
        Editing.RETRY -> TextDialog(
            title = stringResource(R.string.retry_interval),
            initial = settings.retryMinutes.toString(),
            onDismiss = close,
            label = stringResource(R.string.unit_minutes),
            help = stringResource(R.string.retry_interval_help),
            keyboard = KeyboardType.Number,
            problem = { text -> if (text.trim().toIntOrNull()?.let { it in 1..999 } == true) null else number },
        ) { value -> save { it.copy(retryMinutes = value.toInt()) } }
        Editing.THEME -> ChoiceDialog(
            title = stringResource(R.string.theme),
            options = ThemeMode.entries.map { it to stringResource(it.label) },
            selected = settings.theme,
            onDismiss = close,
        ) { theme -> save { it.copy(theme = theme) } }
        Editing.STREAM_PORT -> TextDialog(
            title = stringResource(R.string.port),
            initial = settings.streaming.port.toString(),
            onDismiss = close,
            help = stringResource(R.string.stream_port_help),
            keyboard = KeyboardType.Number,
            problem = { portProblem(it, settings.web.port) },
        ) { value -> save { it.copy(streaming = it.streaming.copy(port = value.toInt())) } }
        Editing.WEB_PORT -> TextDialog(
            title = stringResource(R.string.port),
            initial = settings.web.port.toString(),
            onDismiss = close,
            keyboard = KeyboardType.Number,
            problem = { portProblem(it, settings.streaming.port) },
        ) { value -> save { it.copy(web = it.web.copy(port = value.toInt())) } }
        Editing.WEB_ENABLE, Editing.WEB_PASSWORD -> TextDialog(
            title = stringResource(R.string.web_password),
            initial = settings.web.password,
            onDismiss = close,
            help = stringResource(R.string.web_password_help),
            keyboard = KeyboardType.Password,
            problem = { if (it.trim().length < Settings.MIN_PASSWORD) passwordShort else null },
        ) { value ->
            // 켜려다가 비밀번호부터 정하러 왔으면 이어서 켠다.
            save { it.copy(web = it.web.copy(password = value, enabled = it.web.enabled || editing == Editing.WEB_ENABLE)) }
        }
        Editing.WEB_SESSION -> TextDialog(
            title = stringResource(R.string.web_session),
            initial = settings.web.sessionMinutes.toString(),
            onDismiss = close,
            label = stringResource(R.string.unit_minutes),
            help = stringResource(R.string.web_session_help),
            keyboard = KeyboardType.Number,
            problem = { text -> if (text.trim().toIntOrNull()?.let { it in 0..999 } == true) null else number },
        ) { value -> save { it.copy(web = it.web.copy(sessionMinutes = value.toInt())) } }
        Editing.PROXY -> ProxyDialog(settings.proxy, close) { proxy -> save { it.copy(proxy = proxy) } }
    }
}

/** 작은 정수를 단추로 하나씩 바꾸는 줄. */
@Composable
private fun StepperRow(title: String, value: Int, range: IntRange, summary: String? = null, onChange: (Int) -> Unit) = SettingRow(
    title = title,
    summary = summary,
    trailing = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActionIcon(R.drawable.ic_remove, stringResource(R.string.decrease, title), enabled = value > range.first) { onChange(value - 1) }
            Text(value.toString(), style = MaterialTheme.typography.titleMedium)
            ActionIcon(R.drawable.ic_add, stringResource(R.string.increase, title), enabled = value < range.last) { onChange(value + 1) }
        }
    },
)

@Composable
private fun speedText(kilobytes: Int): String =
    if (kilobytes == 0) stringResource(R.string.unlimited) else stringResource(R.string.per_second, formatSize(kilobytes * 1024L))

private val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    }
