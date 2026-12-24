package app.megadownloader.core.library

import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.util.JsonFile
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** 나중에 보거나 받으려고 모아 둔 링크 하나. */
@Serializable
data class LibraryEntry(
    val id: Long = 0,
    val name: String,
    val link: MegaLink,
    val description: String = "",
    val comments: String = "",
    // 아래 값들은 화면에 쓰지 않지만, 원본에서 가져온 자료를 다시 내보낼 때 잃어버리지 않도록 보관한다.
    val poster: String = "",
    val imdb: String = "",
    val filmaffinity: String = "",
    val allocine: String = "",
)

@Serializable
private data class LibraryFile(val nextId: Long = 1, val entries: List<LibraryEntry> = emptyList())

class Library(file: File) {
    private val storage = JsonFile(file, LibraryFile.serializer())
    private var nextId: Long
    private val state: MutableStateFlow<List<LibraryEntry>>

    init {
        val saved = storage.read() ?: LibraryFile()
        nextId = saved.nextId
        state = MutableStateFlow(saved.entries)
    }

    /** 이름순 목록. */
    val entries: StateFlow<List<LibraryEntry>> get() = state.asStateFlow()

    /** 같은 링크가 이미 있으면 넣지 않는다. @return 새로 넣은 개수 */
    @Synchronized
    fun add(entries: List<LibraryEntry>): Int {
        val known = state.value.mapTo(HashSet()) { it.link.identity }
        val fresh = entries.filter { known.add(it.link.identity) }.map { it.copy(id = nextId++) }
        if (fresh.isNotEmpty()) save(state.value + fresh)
        return fresh.size
    }

    @Synchronized
    fun update(entry: LibraryEntry) = save(state.value.map { if (it.id == entry.id) entry else it })

    @Synchronized
    fun remove(ids: Set<Long>) = save(state.value.filter { it.id !in ids })

    private fun save(entries: List<LibraryEntry>) {
        val sorted = entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        state.value = sorted
        storage.write(LibraryFile(nextId, sorted))
    }
}
