package app.megadownloader.core.settings

import app.megadownloader.core.util.JsonFile
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore(file: File) {
    private val storage = JsonFile(file, Settings.serializer())
    private val state = MutableStateFlow((storage.read() ?: Settings()).normalized())

    val settings: StateFlow<Settings> = state.asStateFlow()

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(state.value).normalized()
        if (next == state.value) return
        state.value = next
        storage.write(next)
    }
}
