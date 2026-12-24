package app.megadownloader.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.R
import app.megadownloader.core.library.LibraryEntry
import app.megadownloader.core.library.LibraryFormat
import app.megadownloader.core.link.MegaLink
import app.megadownloader.ui.ActionIcon
import app.megadownloader.ui.AppIcon
import app.megadownloader.ui.CheckRow
import app.megadownloader.ui.ClickRow
import app.megadownloader.ui.EmptyState
import app.megadownloader.ui.FormDialog
import app.megadownloader.ui.InputField
import app.megadownloader.ui.LINK_KEYBOARD
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.home.iconOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 나중에 받거나 보려고 모아 둔 링크들. */
@Composable
fun LibraryScreen(model: MainViewModel, snackbar: SnackbarHostState) {
    val entries by model.container.library.entries.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var selection by remember { mutableStateOf(emptySet<Long>()) }
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val shown = remember(entries, query) { entries.filter { it.matches(query.trim()) } }
    BackHandler(selection.isNotEmpty()) { selection = emptySet() }

    fun download(chosen: List<LibraryEntry>) {
        selection = emptySet()
        model.addText(chosen.joinToString("\n") { it.link.toUrl() })
    }

    Scaffold(
        topBar = {
            if (selection.isEmpty()) {
                LibraryBar(model, entries)
            } else {
                TopAppBar(
                    title = { Text(pluralStringResource(R.plurals.selected_count, selection.size, selection.size)) },
                    navigationIcon = {
                        ActionIcon(R.drawable.ic_close, stringResource(R.string.action_clear_selection)) { selection = emptySet() }
                    },
                    actions = {
                        ActionIcon(R.drawable.ic_download, stringResource(R.string.action_download)) {
                            download(entries.filter { it.id in selection })
                        }
                        ActionIcon(R.drawable.ic_delete, stringResource(R.string.action_delete)) { deleting = selection }
                    },
                )
            }
        },
        floatingActionButton = {
            if (selection.isEmpty()) {
                FloatingActionButton({ adding = true }) { AppIcon(R.drawable.ic_add, stringResource(R.string.library_add)) }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (entries.isEmpty()) {
            EmptyState(
                R.drawable.ic_bookmarks,
                stringResource(R.string.library_empty),
                stringResource(R.string.library_empty_help),
                Modifier.fillMaxSize().padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("library"), contentPadding = PaddingValues(bottom = 96.dp)) {
            item("search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text(stringResource(R.string.search)) },
                    leadingIcon = { AppIcon(R.drawable.ic_search, null) },
                    trailingIcon = if (query.isEmpty()) null else {
                        { ActionIcon(R.drawable.ic_close, stringResource(R.string.action_clear)) { query = "" } }
                    },
                    singleLine = true,
                )
            }
            items(shown, key = { it.id }) { entry ->
                EntryRow(
                    entry = entry,
                    selected = entry.id in selection,
                    selecting = selection.isNotEmpty(),
                    onClick = {
                        if (selection.isEmpty()) opened = entry.id else {
                            selection = if (entry.id in selection) selection - entry.id else selection + entry.id
                        }
                    },
                    onLongClick = { selection = selection + entry.id },
                )
            }
            if (shown.isEmpty()) {
                item("nothing") {
                    Text(
                        stringResource(R.string.search_nothing),
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    entries.firstOrNull { it.id == opened }?.let { entry ->
        EntrySheet(model, entry, onDismiss = { opened = null }, onDownload = { download(listOf(entry)) }, onEdit = { editing = entry.id }) {
            deleting = setOf(entry.id)
        }
    }
    entries.firstOrNull { it.id == editing }?.let { entry -> EntryDialog(model, entry) { editing = null } }
    if (adding) AddEntryDialog(model) { adding = false }
    if (deleting.isNotEmpty()) {
        FormDialog(
            title = stringResource(R.string.library_delete_title),
            confirm = stringResource(R.string.action_delete),
            onDismiss = { deleting = emptySet() },
            onConfirm = {
                model.removeEntries(deleting)
                selection = emptySet()
                deleting = emptySet()
            },
            destructive = true,
        ) {
            val single = entries.firstOrNull { deleting.size == 1 && it.id in deleting }
            Text(single?.name ?: pluralStringResource(R.plurals.delete_items, deleting.size, deleting.size))
        }
    }
}

@Composable
private fun LibraryBar(model: MainViewModel, entries: List<LibraryEntry>) {
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var hideLinks by rememberSaveable { mutableStateOf(false) }
    val notLibrary = stringResource(R.string.library_not_format)

    val import = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = model.read(uri) ?: return@launch
            val found = withContext(Dispatchers.Default) { LibraryFormat.import(text) }
            if (found.isEmpty()) model.show(notLibrary) else model.addEntries(found)
        }
    }
    val export = rememberLauncherForActivityResult(CreateDocument("text/plain")) { uri ->
        if (uri != null) model.write(uri, LibraryFormat.export(entries, hideLinks))
    }

    TopAppBar(
        title = { Text(stringResource(R.string.library_title)) },
        navigationIcon = { ActionIcon(R.drawable.ic_arrow_back, stringResource(R.string.action_back), onClick = model::back) },
        actions = {
            Box {
                ActionIcon(R.drawable.ic_more_vert, stringResource(R.string.action_more)) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_import)) },
                        leadingIcon = { AppIcon(R.drawable.ic_file_open, null) },
                        onClick = {
                            menu = false
                            import.launch(arrayOf("*/*"))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_export)) },
                        leadingIcon = { AppIcon(R.drawable.ic_save, null) },
                        enabled = entries.isNotEmpty(),
                        onClick = {
                            menu = false
                            exporting = true
                        },
                    )
                }
            }
        },
    )
    if (exporting) {
        FormDialog(
            title = stringResource(R.string.library_export),
            confirm = stringResource(R.string.action_save),
            onDismiss = { exporting = false },
            onConfirm = {
                exporting = false
                export.launch("MegaDownloader-library.txt")
            },
        ) {
            Text(stringResource(R.string.library_export_help))
            CheckRow(stringResource(R.string.library_hide_links), hideLinks, stringResource(R.string.library_hide_links_help)) { hideLinks = it }
        }
    }
}

@Composable
private fun EntryRow(entry: LibraryEntry, selected: Boolean, selecting: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) = Surface(
    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .combinedClickable(onLongClickLabel = stringResource(R.string.action_select), onLongClick = onLongClick, onClick = onClick)
            .semantics { if (selecting) this.selected = selected }
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AppIcon(if (selected) R.drawable.ic_check_circle else iconOf(entry), null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (entry.description.isNotBlank()) {
                Text(
                    entry.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun EntrySheet(
    model: MainViewModel,
    entry: LibraryEntry,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) = ModalBottomSheet(onDismiss) {
    fun then(action: () -> Unit) {
        onDismiss()
        action()
    }
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
        SelectionContainer {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.name, style = MaterialTheme.typography.titleLarge)
                for (text in listOf(entry.description, entry.comments).filter { it.isNotBlank() }) Text(text)
            }
        }
        ClickRow(stringResource(R.string.action_download), icon = R.drawable.ic_download) { then(onDownload) }
        if (entry.link.kind != MegaLink.Kind.FOLDER) {
            ClickRow(stringResource(R.string.action_play_online), icon = R.drawable.ic_play_circle) { then { model.play(entry.link) } }
        }
        if (!entry.link.hidden) {
            ClickRow(stringResource(R.string.action_copy_link), icon = R.drawable.ic_link) { then { model.copy(entry.link.toUrl()) } }
        }
        ClickRow(stringResource(R.string.action_edit), icon = R.drawable.ic_edit) { then(onEdit) }
        ClickRow(stringResource(R.string.action_delete), icon = R.drawable.ic_delete) { then(onDelete) }
    }
}

@Composable
private fun EntryDialog(model: MainViewModel, entry: LibraryEntry, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(entry.name) }
    var description by rememberSaveable { mutableStateOf(entry.description) }
    var comments by rememberSaveable { mutableStateOf(entry.comments) }
    FormDialog(
        title = stringResource(R.string.action_edit),
        confirm = stringResource(R.string.action_save),
        onDismiss = onDismiss,
        onConfirm = {
            model.updateEntry(entry.copy(name = name.trim(), description = description.trim(), comments = comments.trim()))
            onDismiss()
        },
        enabled = name.isNotBlank(),
    ) {
        InputField(name, { name = it }, label = stringResource(R.string.entry_name))
        for ((value, label, change) in listOf<Triple<String, Int, (String) -> Unit>>(
            Triple(description, R.string.entry_description) { description = it },
            Triple(comments, R.string.entry_comments) { comments = it },
        )) {
            OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, minLines = 2, maxLines = 6)
        }
    }
}

/** 링크만 넣으면 이름은 MEGA에 물어서 채운다. */
@Composable
private fun AddEntryDialog(model: MainViewModel, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    FormDialog(
        title = stringResource(R.string.library_add),
        confirm = stringResource(R.string.action_add),
        onDismiss = onDismiss,
        onConfirm = {
            model.addLinksToLibrary(text)
            onDismiss()
        },
        enabled = text.isNotBlank(),
    ) {
        Text(stringResource(R.string.library_add_help))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.links)) },
            keyboardOptions = LINK_KEYBOARD,
            minLines = 3,
            maxLines = 8,
        )
    }
}

private fun LibraryEntry.matches(query: String) =
    query.isEmpty() || listOf(name, description, comments).any { it.contains(query, ignoreCase = true) }

private fun iconOf(entry: LibraryEntry): Int = if (entry.link.kind == MegaLink.Kind.FOLDER) R.drawable.ic_folder else iconOf(entry.name)
