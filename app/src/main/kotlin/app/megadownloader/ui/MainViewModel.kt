package app.megadownloader.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.megadownloader.R
import app.megadownloader.container
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.library.LibraryEntry
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.link.ParsedLink
import app.megadownloader.core.queue.DownloadItem
import app.megadownloader.core.settings.Settings
import app.megadownloader.player.PlayerActivity
import app.megadownloader.ui.add.AddForm
import app.megadownloader.ui.home.HomeState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { DOWNLOADS, ADD, LIBRARY, TOOLS, SETTINGS, LOG, ABOUT }

/** 화면이 한 번만 처리해야 하는 일. */
sealed interface Effect {
    data class Message(val text: String, val action: String? = null, val onAction: () -> Unit = {}) : Effect

    /** 다른 화면이나 앱을 연다. 열 수 있는 앱이 없으면 [failure]를 보여 준다. */
    data class Launch(val intent: Intent, val failure: String) : Effect
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app: Application = application
    val container = application.container
    private val storage get() = container.storage
    private val preferences = application.getSharedPreferences("ui", Context.MODE_PRIVATE)

    private val mutableEffects = Channel<Effect>(Channel.UNLIMITED)
    val effects = mutableEffects.receiveAsFlow()

    // ---- 화면 이동 ----

    private val screens = mutableStateListOf(Screen.DOWNLOADS)
    val screen: Screen get() = screens.last()
    val canGoBack: Boolean get() = screens.size > 1

    /** 지금 보이거나, 뒤로 가면 다시 보일 화면인지. */
    fun isOpen(screen: Screen) = screen in screens

    fun open(screen: Screen) {
        if (screen == Screen.ADD && formDone) {
            form = AddForm(this)
            formDone = false
        }
        screens.remove(screen)
        screens += screen
    }

    fun back() {
        if (canGoBack) screens.removeAt(screens.lastIndex)
    }

    val home = HomeState()

    // ---- 링크 추가 ----

    var form by mutableStateOf(AddForm(this))
        private set

    /** 닫히는 동안에도 화면이 보이므로 입력한 내용은 다음에 열 때 비운다. */
    private var formDone = false

    /**
     * 공유받았거나 직접 고른 글을 링크 추가 화면에 넣는다. 그 화면이 열려 있으면 이어 붙이고, 떠났으면 새로 시작한다.
     * 재생만 하고 나온 링크처럼 예전에 남겨 둔 것이 함께 추가되면 안 된다.
     */
    fun addText(text: String) {
        if (!isOpen(Screen.ADD)) formDone = true
        open(Screen.ADD)
        form.append(text)
    }

    /** 추가를 마쳤거나 그만두었다. */
    fun closeForm() {
        screens.remove(Screen.ADD)
        if (screens.isEmpty()) screens += Screen.DOWNLOADS
        formDone = true
    }

    // ---- 클립보드 ----

    /**
     * 새로 복사한 글에 MEGA 링크가 있으면 추가할지 묻는다.
     * Android 10부터는 앱이 화면 맨 앞에 있을 때만 클립보드를 읽을 수 있다.
     */
    fun checkClipboard() {
        if (!container.settings.value.watchClipboard) return
        val manager = app.getSystemService(ClipboardManager::class.java)
        val description = manager.primaryClipDescription ?: return
        // 앱이 복사한 것이거나 이미 물어본 것이면 다시 묻지 않는다. 읽으면 시스템이 알림을 띄우므로 읽기 전에 거른다.
        if (description.label == CLIP_LABEL || description.timestamp == preferences.getLong(LAST_CLIP, 0)) return
        preferences.edit { putLong(LAST_CLIP, description.timestamp) }
        val text = clipboardText(manager) ?: return
        viewModelScope.launch {
            val found = withContext(Dispatchers.Default) {
                val known = container.queue.state.value.items.mapTo(HashSet()) { it.link.identity }
                LinkParser.extract(text).filterNot { it is ParsedLink.Mega && it.link.identity in known }
            }
            if (found.isEmpty() || screen == Screen.ADD) return@launch
            val message = app.resources.getQuantityString(R.plurals.clipboard_found, found.size, found.size)
            show(message, app.getString(R.string.action_add)) { addText(text) }
        }
    }

    fun clipboardText(manager: ClipboardManager = app.getSystemService(ClipboardManager::class.java)): String? {
        val item = manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return null
        return (item.text ?: item.uri?.toString())?.toString()?.take(MAX_TEXT)?.ifBlank { null }
    }

    // ---- 파일과 재생 ----

    fun openFile(file: File) = withFile(file) { launch(storage.openIntent(it), app.getString(R.string.no_app_for_file)) }

    fun shareFile(file: File) = withFile(file) {
        launch(Intent.createChooser(storage.shareIntent(listOf(it)), null), app.getString(R.string.no_app_for_file))
    }

    fun openDirectory(directory: File) {
        val intent = storage.openDirectoryIntent(directory)
        if (intent == null) show(app.getString(R.string.no_app_for_folder)) else launch(intent, app.getString(R.string.no_app_for_folder))
    }

    fun play(link: MegaLink) = launch(PlayerActivity.intent(app, link), "")

    private fun withFile(file: File, use: (File) -> Unit) {
        viewModelScope.launch {
            if (withContext(Dispatchers.IO) { file.exists() }) use(file) else show(app.getString(R.string.file_missing))
        }
    }

    fun copy(text: String, message: String = app.getString(R.string.copied)) {
        app.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
        // Android 13부터는 시스템이 복사했다고 알려 준다.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) show(message)
    }

    /** 주소를 보여 주지 않기로 한 링크는 빼고 복사한다. */
    fun copyLinks(items: List<DownloadItem>) {
        val (hidden, visible) = items.partition { it.link.hidden }
        if (visible.isNotEmpty()) copy(visible.joinToString("\n") { it.link.toUrl() })
        if (hidden.isNotEmpty()) show(app.resources.getQuantityString(R.plurals.links_hidden, hidden.size, hidden.size))
    }

    fun share(text: String) = launch(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null),
        app.getString(R.string.no_app_for_file),
    )

    // ---- 설정과 보관함 ----

    /** 저장이 느린 기기에서 화면이 멈칫하지 않게 뒤에서 차례대로 저장한다. */
    fun updateSettings(change: (Settings) -> Settings) = save { container.settingsStore.update(change) }

    fun updateEntry(entry: LibraryEntry) = save { container.library.update(entry) }

    fun removeEntries(ids: Set<Long>) = save { container.library.remove(ids) }

    fun addToLibrary(items: List<DownloadItem>) = addEntries(items.map { LibraryEntry(name = it.displayName, link = it.link) })

    fun addEntries(entries: List<LibraryEntry>) = save {
        val added = container.library.add(entries)
        show(
            if (added == 0) app.getString(R.string.library_already) else app.resources.getQuantityString(R.plurals.library_added, added, added),
        )
    }

    /** 글에서 찾은 링크를 보관함에 넣는다. 이름은 MEGA에 물어보고, 알 수 없으면 링크의 ID로 둔다. */
    fun addLinksToLibrary(text: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) { container.resolver.resolve(text) }
            if (result.links.isEmpty()) {
                show(result.failures.firstOrNull()?.let(app::describe) ?: app.getString(R.string.links_not_found))
                return@launch
            }
            addEntries(result.links.map { LibraryEntry(name = nameOf(it), link = it) })
        }
    }

    private suspend fun nameOf(link: MegaLink): String = try {
        if (link.kind == MegaLink.Kind.FOLDER) container.api.folder(link).name else container.api.fileInfo(link).name
    } catch (_: MegaException) {
        link.id
    }

    private val writer = Dispatchers.IO.limitedParallelism(1)

    private fun save(write: () -> Unit) {
        container.scope.launch(writer) {
            try {
                write()
            } catch (e: IOException) {
                container.log.error("저장 실패", e)
                show(app.getString(R.string.save_failed))
            }
        }
    }

    // ---- 파일 읽고 쓰기 ----

    /** 사용자가 고른 글 파일을 읽는다. 읽을 수 없으면 알리고 null. */
    suspend fun read(uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readNBytesCompat(MAX_FILE + 1)
                if (bytes.size > MAX_FILE) throw IOException("너무 큰 파일")
                bytes.toString(Charsets.UTF_8)
            }
        } catch (e: IOException) {
            unreadable(e)
        } catch (e: SecurityException) {
            unreadable(e)
        }
    }

    private fun unreadable(cause: Exception): String? {
        container.log.error("파일을 읽을 수 없음", cause)
        show(app.getString(R.string.file_unreadable))
        return null
    }

    fun write(uri: Uri, text: String) = save {
        val output = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("열 수 없음: ${uri.authority}")
        output.use { it.write(text.toByteArray()) }
        show(app.getString(R.string.saved))
    }

    // ---- 알림 ----

    fun show(text: String, action: String? = null, onAction: () -> Unit = {}) {
        mutableEffects.trySend(Effect.Message(text, action, onAction))
    }

    fun launch(intent: Intent, failure: String) {
        mutableEffects.trySend(Effect.Launch(intent, failure))
    }

    companion object {
        val Factory = viewModelFactory { initializer { MainViewModel(checkNotNull(this[APPLICATION_KEY])) } }

        private const val CLIP_LABEL = "MegaDownloader"
        private const val LAST_CLIP = "lastClip"
        private const val MAX_TEXT = 500_000
        private const val MAX_FILE = 5 * 1024 * 1024
    }
}

/** [InputStream.readNBytes]는 Android 13부터 있다. */
private fun InputStream.readNBytesCompat(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (output.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
