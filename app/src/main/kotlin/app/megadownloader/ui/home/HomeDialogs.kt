package app.megadownloader.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.megadownloader.R
import app.megadownloader.core.queue.DownloadPackage
import app.megadownloader.core.queue.QueueProgress
import app.megadownloader.core.queue.QueueState
import app.megadownloader.ui.CheckRow
import app.megadownloader.ui.FormDialog
import app.megadownloader.ui.InputField
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.TextDialog
import app.megadownloader.ui.rememberDirectoryPicker

/** 목록 위에 겹쳐 띄운 것 하나를 그린다. 가리키던 항목이 사라졌으면 저절로 닫힌다. */
@Composable
fun Overlays(model: MainViewModel, state: QueueState, progress: State<QueueProgress>) {
    val home = model.home
    val overlay = home.overlay ?: return
    val close = { if (home.overlay == overlay) home.overlay = null }
    val queue = model.container.queue

    @Composable
    fun forPackage(id: Long, content: @Composable (DownloadPackage) -> Unit) {
        val pack = state.packages.firstOrNull { it.id == id }
        if (pack == null) LaunchedEffect(overlay) { close() } else content(pack)
    }

    when (overlay) {
        is Overlay.ItemDetails -> {
            val item = state.item(overlay.id)
            val pack = state.packageOf(overlay.id)
            if (item == null || pack == null) LaunchedEffect(overlay) { close() } else ItemDetails(model, state, pack, item, progress, close)
        }
        is Overlay.PackageDetails -> forPackage(overlay.id) { PackageDetails(model, state, it, progress, close) }
        is Overlay.EditPackage -> forPackage(overlay.id) { EditPackageDialog(model, it, close) }
        is Overlay.Delete -> DeleteDialog(model, state, overlay.ids, close)
        is Overlay.SpeedLimit -> SpeedLimitDialog(overlay.current, stringResource(R.string.action_speed_limit), close) { limit ->
            queue.setSpeedLimit(overlay.ids, limit)
            home.clearSelection()
            close()
        }
        is Overlay.ArchivePassword -> TextDialog(
            title = stringResource(R.string.action_extract),
            initial = state.packageOf(overlay.itemId)?.password.orEmpty(),
            onDismiss = close,
            label = stringResource(R.string.archive_password),
            help = stringResource(R.string.archive_password_help),
            keyboard = KeyboardType.Password,
            confirm = stringResource(R.string.action_extract),
        ) { password ->
            queue.extract(overlay.itemId, password)
            close()
        }
    }
}

@Composable
fun SpeedLimitDialog(current: Int, title: String, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    val invalid = stringResource(R.string.number_invalid)
    TextDialog(
        title = title,
        initial = if (current > 0) current.toString() else "",
        onDismiss = onDismiss,
        label = stringResource(R.string.kilobytes_per_second),
        help = stringResource(R.string.speed_limit_help),
        keyboard = KeyboardType.Number,
        problem = { text -> if (text.isBlank() || text.trim().toIntOrNull()?.let { it in 0..MAX_SPEED_KB } == true) null else invalid },
    ) { onSave(it.toIntOrNull() ?: 0) }
}

@Composable
private fun DeleteDialog(model: MainViewModel, state: QueueState, ids: Set<Long>, onDismiss: () -> Unit) {
    val items = state.items.filter { it.id in ids }.toList()
    val finished = items.count { it.isFinished }
    val partial = items.any { !it.isFinished && it.downloaded > 0 }
    var deleteFiles by rememberSaveable { mutableStateOf(false) }
    FormDialog(
        title = stringResource(R.string.delete_title),
        confirm = stringResource(R.string.action_delete),
        onDismiss = onDismiss,
        onConfirm = {
            model.container.queue.remove(ids, deleteFiles)
            model.home.clearSelection()
            onDismiss()
        },
        destructive = true,
    ) {
        Text(items.singleOrNull()?.displayName ?: pluralStringResource(R.plurals.delete_items, items.size, items.size))
        if (partial) Text(stringResource(R.string.delete_partial), style = MaterialTheme.typography.bodyMedium)
        if (finished > 0) {
            CheckRow(pluralStringResource(R.plurals.delete_files, finished, finished), deleteFiles) { deleteFiles = it }
        }
    }
}

@Composable
private fun EditPackageDialog(model: MainViewModel, pack: DownloadPackage, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(pack.name) }
    var directory by rememberSaveable { mutableStateOf(pack.directory) }
    var subfolder by rememberSaveable { mutableStateOf(pack.subfolder) }
    var extract by rememberSaveable { mutableStateOf(pack.extract) }
    var password by rememberSaveable { mutableStateOf(pack.password) }
    val pick = rememberDirectoryPicker(model, directory) { directory = it }
    FormDialog(
        title = stringResource(R.string.package_settings),
        confirm = stringResource(R.string.action_save),
        onDismiss = onDismiss,
        onConfirm = {
            model.container.queue.editPackage(pack.id, name, directory, subfolder, extract, password)
            onDismiss()
        },
        enabled = name.isNotBlank(),
    ) {
        InputField(name, { name = it }, label = stringResource(R.string.package_name))
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = pick).padding(vertical = 8.dp)) {
            Text(stringResource(R.string.save_to), style = MaterialTheme.typography.bodyLarge)
            Text(
                model.container.storage.describe(directory),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        CheckRow(stringResource(R.string.make_folder), subfolder) { subfolder = it }
        if (pack.items.any { it.file != null }) {
            Text(stringResource(R.string.move_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CheckRow(stringResource(R.string.extract_after), extract) { extract = it }
        if (extract) {
            InputField(
                value = password,
                onChange = { password = it },
                label = stringResource(R.string.archive_password),
                keyboard = KeyboardType.Password,
            )
        }
    }
}

private const val MAX_SPEED_KB = 10_000_000
