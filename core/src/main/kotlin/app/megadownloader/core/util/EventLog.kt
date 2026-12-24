package app.megadownloader.core.util

import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 앱 안에서 볼 수 있는 동작 기록. 링크의 키는 절대 남기지 않는다. */
class EventLog(private val file: File? = null, private val clock: () -> Long = System::currentTimeMillis) {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    data class Entry(val time: Long, val level: Level, val message: String)

    private val state = MutableStateFlow(load())
    val entries: StateFlow<List<Entry>> = state.asStateFlow()

    private val writer = file?.let {
        Executors.newSingleThreadExecutor { task -> Thread(task, "event-log").apply { isDaemon = true } }
    }

    fun debug(message: String) = add(Level.DEBUG, message)
    fun info(message: String) = add(Level.INFO, message)
    fun warn(message: String) = add(Level.WARN, message)
    fun error(message: String, cause: Throwable? = null) =
        add(Level.ERROR, if (cause == null) message else "$message: $cause")

    /** 앱이 곧 죽을 때 부른다. 파일에 남을 때까지 잠깐 기다린다. */
    fun fatal(message: String, cause: Throwable) {
        error(message + "\n" + cause.stackTraceToString())
        runCatching { writer?.submit {}?.get(2, TimeUnit.SECONDS) }
    }

    fun clear() {
        state.value = emptyList()
        writer?.execute { file?.delete() }
    }

    private fun add(level: Level, message: String) {
        val entry = Entry(clock(), level, message.replace('\n', ' ').take(MAX_MESSAGE))
        state.update { (it + entry).takeLast(MAX_ENTRIES) }
        writer?.execute { append(entry) }
    }

    private fun append(entry: Entry) {
        val target = file ?: return
        try {
            if (target.length() > MAX_FILE_BYTES) {
                target.writeText(state.value.takeLast(MAX_ENTRIES / 2).joinToString("") { it.line() })
            } else {
                target.parentFile?.mkdirs()
                target.appendText(entry.line())
            }
        } catch (_: IOException) {
            // 로그를 남기지 못했다고 다운로드를 멈출 이유는 없다.
        }
    }

    private fun load(): List<Entry> = try {
        file?.takeIf { it.isFile }?.readLines().orEmpty().takeLast(MAX_ENTRIES).mapNotNull { line ->
            val parts = line.split('\t', limit = 3)
            val time = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val level = Level.values().firstOrNull { it.name == parts.getOrNull(1) } ?: return@mapNotNull null
            Entry(time, level, parts.getOrNull(2).orEmpty())
        }
    } catch (_: IOException) {
        emptyList()
    }

    private fun Entry.line() = "$time\t$level\t$message\n"

    private companion object {
        const val MAX_ENTRIES = 1000
        const val MAX_MESSAGE = 2000
        const val MAX_FILE_BYTES = 512L * 1024
    }
}
