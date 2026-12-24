package app.megadownloader.ui.add

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.R
import app.megadownloader.ui.ActionIcon
import app.megadownloader.ui.AppIcon
import app.megadownloader.ui.BackBar
import app.megadownloader.ui.FormDialog
import app.megadownloader.ui.InputField
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.SEPARATOR
import app.megadownloader.ui.SettingRow
import app.megadownloader.ui.SwitchRow
import app.megadownloader.ui.formatSize
import app.megadownloader.ui.rememberDirectoryPicker
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun AddScreen(model: MainViewModel, snackbar: SnackbarHostState) {
    val form = model.form
    val container = model.container
    val settings by container.settings.collectAsStateWithLifecycle()
    val queue by container.queue.state.collectAsStateWithLifecycle()
    LaunchedEffect(form, form.text) {
        delay(ANALYZE_DELAY)
        form.analyze()
    }
    val directory = form.directory ?: settings.downloadDirectory.ifBlank { container.storage.defaultDirectory().path }
    val pickDirectory = rememberDirectoryPicker(model) { form.directory = it }
    val openFile = rememberLauncherForActivityResult(OpenDocument()) { uri -> if (uri != null) form.openFile(uri) }
    val submit = rememberPermissionGate(form::submit)
    val clipboardEmpty = stringResource(R.string.clipboard_empty)

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = { BackBar(stringResource(R.string.add_title), onBack = model::back) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Surface(tonalElevation = 2.dp) {
                Button(
                    onClick = submit,
                    enabled = !form.busy && form.found.total > 0,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).testTag("submit"),
                ) {
                    if (form.busy) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.action_add))
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LinkField(form)
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionChip(R.drawable.ic_content_paste, stringResource(R.string.action_paste)) {
                    model.clipboardText()?.let(form::append) ?: model.show(clipboardEmpty)
                }
                ActionChip(R.drawable.ic_file_open, stringResource(R.string.action_open_container)) { openFile.launch(arrayOf("*/*")) }
                // 링크가 하나일 때만 무엇을 재생할지 분명하다.
                if (form.found.total == 1 && form.found.containers == 0) {
                    ActionChip(R.drawable.ic_play_circle, stringResource(R.string.action_play_online), enabled = !form.busy) { form.play() }
                }
            }
            InputField(
                value = form.name,
                onChange = { form.name = it },
                modifier = Modifier.padding(horizontal = 16.dp),
                label = stringResource(R.string.package_name),
                help = stringResource(R.string.package_name_help),
            )
            SettingRow(
                title = stringResource(R.string.save_to),
                modifier = Modifier.clickable(role = Role.Button, onClick = pickDirectory),
                summary = container.storage.describe(directory) + "\n" + stringResource(R.string.free_space, freeSpace(directory, model)),
                icon = R.drawable.ic_folder,
                trailing = { TextButton(pickDirectory) { Text(stringResource(R.string.action_change)) } },
            )
            SwitchRow(
                title = stringResource(R.string.make_folder),
                checked = form.subfolder,
                summary = stringResource(R.string.make_folder_help),
            ) { form.subfolder = it }
            SwitchRow(
                title = stringResource(R.string.extract_after),
                checked = form.extract,
                summary = stringResource(R.string.extract_after_help),
            ) { form.extract = it }
            if (form.extract) {
                InputField(
                    value = form.password,
                    onChange = { form.password = it },
                    modifier = Modifier.padding(horizontal = 16.dp),
                    label = stringResource(R.string.archive_password),
                    help = stringResource(R.string.archive_password_help),
                    keyboard = KeyboardType.Password,
                )
            }
            // 이미 받고 있으면 추가한 것도 차례가 되는 대로 시작되므로 물을 필요가 없다.
            if (!queue.running) {
                SwitchRow(stringResource(R.string.start_now), form.start, stringResource(R.string.start_now_help)) { form.start = it }
            }
        }
    }
    Dialogs(form, model)
}

@Composable
private fun LinkField(form: AddForm) = Column(Modifier.padding(horizontal = 16.dp)) {
    val summary = foundSummary(form.found)
    val problem = form.error ?: stringResource(R.string.links_not_found).takeIf { form.text.isNotBlank() && form.found.total == 0 && !form.busy }
    OutlinedTextField(
        value = form.text,
        onValueChange = { form.text = it },
        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 280.dp).testTag("links"),
        label = { Text(stringResource(R.string.links)) },
        placeholder = { Text(stringResource(R.string.links_placeholder)) },
        trailingIcon = if (form.text.isEmpty()) null else {
            { ActionIcon(R.drawable.ic_close, stringResource(R.string.action_clear)) { form.text = "" } }
        },
        supportingText = {
            Text(problem ?: summary, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        },
        isError = problem != null,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
    )
    if (form.found.withoutKey > 0) {
        Text(
            stringResource(R.string.links_without_key, form.found.withoutKey),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

/** "파일 3개 · 폴더 1개" */
@Composable
private fun foundSummary(found: Found): String = with(LocalResources.current) {
    if (found.total == 0) return getString(R.string.links_help)
    listOf(
        found.files to R.plurals.found_files,
        found.folders to R.plurals.found_folders,
        found.containers to R.plurals.found_containers,
        found.locked to R.plurals.found_locked,
    ).filter { it.first > 0 }.joinToString(SEPARATOR) { (count, text) -> getQuantityString(text, count, count) }
}

@Composable
private fun ActionChip(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) = AssistChip(
    onClick = onClick,
    label = { Text(label) },
    leadingIcon = { AppIcon(icon, null, Modifier.size(AssistChipDefaults.IconSize)) },
    enabled = enabled,
)

@Composable
private fun freeSpace(directory: String, model: MainViewModel): String {
    val bytes by produceState<Long?>(null, directory) {
        value = withContext(Dispatchers.IO) { model.container.storage.freeSpace(File(directory)) }
    }
    return bytes?.let(::formatSize) ?: "…"
}

/** 저장과 알림에 필요한 권한을 먼저 묻고 [action]을 한다. 거절해도 할 수 있는 만큼은 한다. */
@Composable
private fun rememberPermissionGate(action: () -> Unit): () -> Unit {
    val context = LocalContext.current
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(RequestMultiplePermissions()) { action() }
    val wanted = remember(askedNotifications) {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedNotifications) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    return {
        val missing = wanted.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            action()
        } else {
            askedNotifications = true
            launcher.launch(missing.toTypedArray())
        }
    }
}

@Composable
private fun Dialogs(form: AddForm, model: MainViewModel) {
    form.passwordRequest?.let { request ->
        var password by remember(request) { mutableStateOf("") }
        FormDialog(
            title = stringResource(R.string.locked_title),
            confirm = stringResource(R.string.action_unlock),
            onDismiss = { request.answer.complete(null) },
            onConfirm = { request.answer.complete(password) },
            enabled = password.isNotEmpty(),
        ) {
            Text(stringResource(R.string.locked_text))
            InputField(
                value = password,
                onChange = { password = it },
                label = stringResource(R.string.password),
                error = if (request.wrong && password.isEmpty()) stringResource(R.string.password_wrong) else null,
                keyboard = KeyboardType.Password,
                autoFocus = true,
                onDone = { if (password.isNotEmpty()) request.answer.complete(password) },
            )
        }
    }
    form.pendingDlc?.let { content ->
        FormDialog(
            title = stringResource(R.string.dlc_title),
            confirm = stringResource(R.string.action_send),
            onDismiss = { form.pendingDlc = null },
            onConfirm = {
                form.pendingDlc = null
                form.sendDlc(content)
            },
        ) { Text(stringResource(R.string.dlc_text)) }
    }
    if (form.playable.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { form.playable = emptyList() },
            title = { Text(stringResource(R.string.play_choose)) },
            text = {
                LazyColumn {
                    items(form.playable) { file ->
                        Text(
                            file.name,
                            modifier = Modifier.fillMaxWidth()
                                .clickable(role = Role.Button) {
                                    form.playable = emptyList()
                                    model.play(file.link)
                                }
                                .padding(vertical = 12.dp),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            confirmButton = { TextButton({ form.playable = emptyList() }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private const val ANALYZE_DELAY = 150L
