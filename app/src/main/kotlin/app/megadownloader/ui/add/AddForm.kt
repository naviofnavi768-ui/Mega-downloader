package app.megadownloader.ui.add

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import app.megadownloader.R
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.api.RemoteFile
import app.megadownloader.core.link.ContainerException
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.link.ParsedLink
import app.megadownloader.core.link.ProtectedLink
import app.megadownloader.core.queue.AddRequest
import app.megadownloader.core.queue.AddResult
import app.megadownloader.core.server.MimeTypes
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.describe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 입력한 글에서 찾은 것들의 개수. */
data class Found(
    val files: Int = 0,
    val folders: Int = 0,
    val containers: Int = 0,
    val locked: Int = 0,
    /** 키가 없거나 잘린 링크. 추가해도 받을 수 없다. */
    val withoutKey: Int = 0,
) {
    val total: Int get() = files + folders + containers + locked

    companion object {
        fun of(text: String): Found {
            val found = LinkParser.extract(text)
            val links = found.filterIsInstance<ParsedLink.Mega>().map { it.link }
            return Found(
                files = links.count { it.kind != MegaLink.Kind.FOLDER },
                folders = links.count { it.kind == MegaLink.Kind.FOLDER },
                containers = found.count { it is ParsedLink.Elc },
                locked = found.count { it is ParsedLink.Protected },
                withoutKey = links.count { !it.hasUsableKey },
            )
        }
    }
}

/** 암호가 걸린 링크를 풀 암호를 사용자에게 묻는다. 그만두면 null로 답한다. */
class PasswordRequest(val wrong: Boolean) {
    val answer = CompletableDeferred<String?>()
}

/** 링크 추가 화면의 입력 내용과 동작. 화면을 돌려도 남아 있도록 뷰모델이 들고 있다. */
class AddForm(private val model: MainViewModel) {
    private val container = model.container
    private val texts get() = model.getApplication<Application>()

    var text by mutableStateOf("")
    var name by mutableStateOf("")

    /** null이면 설정의 기본 폴더를 쓴다. */
    var directory by mutableStateOf<String?>(null)
    var subfolder by mutableStateOf(container.settings.value.folderPerPackage)
    var extract by mutableStateOf(container.settings.value.extractByDefault)
    var password by mutableStateOf("")
    var start by mutableStateOf(true)

    var found by mutableStateOf(Found())
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var passwordRequest by mutableStateOf<PasswordRequest?>(null)
        private set

    /** 바깥 서비스로 보내도 되는지 물어볼 DLC 내용. */
    var pendingDlc by mutableStateOf<String?>(null)

    /** 폴더 링크를 재생하려 할 때 고를 파일들. */
    var playable by mutableStateOf<List<RemoteFile>>(emptyList())

    fun append(more: String) {
        text = listOf(text.trim(), more.trim()).filter { it.isNotEmpty() }.joinToString("\n")
    }

    suspend fun analyze() {
        val current = text
        found = withContext(Dispatchers.Default) { Found.of(current) }
        error = null
    }

    fun submit() = work {
        val links = resolve() ?: return@work
        val request = AddRequest(links, name, directory, subfolder, extract, if (extract) password else "")
        val result = container.queue.add(request)
        if (start && result.added > 0) container.queue.start()
        model.home.reveal = result.packageId
        model.show(summary(result))
        model.closeForm()
    }

    /** 다운로드하지 않고 재생한다. 폴더면 그 안에서 재생할 수 있는 파일을 고르게 한다. */
    fun play() = work {
        val link = resolve()?.first() ?: return@work
        if (link.kind != MegaLink.Kind.FOLDER) return@work model.play(link)
        val files = container.api.folder(link).files.filter { MimeTypes.isPlayable(it.name) }
        when (files.size) {
            0 -> error = texts.getString(R.string.play_nothing)
            1 -> model.play(files.first().link)
            else -> playable = files.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path + "/" + it.name })
        }
    }

    /** 링크가 든 글 파일이나 DLC 파일을 연다. */
    fun openFile(uri: Uri) = work {
        val content = model.read(uri) ?: return@work
        val found = withContext(Dispatchers.Default) { LinkParser.extract(content) }
        if (found.isNotEmpty()) append(found) else pendingDlc = content
    }

    fun sendDlc(content: String) = work { append(container.containers.openDlc(content)) }

    private fun append(links: List<ParsedLink>) = append(links.joinToString("\n") { it.toText() })

    /** 글에서 찾은 것을 모두 바로 쓸 수 있는 링크로 바꾼다. 하나도 없으면 까닭을 [error]에 남기고 null. */
    private suspend fun resolve(): List<MegaLink>? {
        val current = text
        val result = withContext(Dispatchers.Default) { container.resolver.resolve(current) }
        if (result.isEmpty) error = texts.getString(R.string.links_not_found)
        val links = result.links + result.locked.mapNotNull { unlock(it) }
        if (result.failures.isNotEmpty()) {
            val reasons = result.failures.map { texts.describe(it) }.distinct().joinToString("\n")
            if (links.isEmpty()) error = reasons else model.show(reasons)
        }
        return links.ifEmpty { null }
    }

    private suspend fun unlock(link: ParsedLink.Protected): MegaLink? {
        var wrong = false
        while (true) {
            val request = PasswordRequest(wrong)
            passwordRequest = request
            val password = request.answer.await()
            passwordRequest = null
            if (password == null) return null
            when (val result = withContext(Dispatchers.Default) { ProtectedLink.unlock(link.payload, password) }) {
                is ProtectedLink.Result.Success -> return result.link
                ProtectedLink.Result.WrongPassword -> wrong = true
                ProtectedLink.Result.Unsupported -> {
                    error = texts.getString(R.string.locked_unsupported)
                    return null
                }
            }
        }
    }

    private fun summary(result: AddResult): String = with(texts.resources) {
        val skipped = result.duplicates.takeIf { it > 0 }?.let { getQuantityString(R.plurals.duplicates_skipped, it, it) }
        if (result.added == 0) return skipped.orEmpty()
        val chosen = directory != null || container.settings.value.downloadDirectory.isNotBlank()
        val private = if (chosen || container.storage.hasPermission) null else getString(R.string.saved_privately)
        listOfNotNull(getQuantityString(R.plurals.links_added, result.added, result.added), skipped, private).joinToString("\n")
    }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        model.viewModelScope.launch {
            try {
                block()
            } catch (e: MegaException) {
                error = texts.describe(e.code)
            } catch (e: ContainerException) {
                error = texts.describe(e)
            } finally {
                busy = false
            }
        }
    }
}
