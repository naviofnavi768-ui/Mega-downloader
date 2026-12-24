package app.megadownloader.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.megadownloader.core.queue.DownloadPackage

/** 목록 위에 겹쳐 띄우는 것. 한 번에 하나만 뜬다. */
sealed interface Overlay {
    data class ItemDetails(val id: Long) : Overlay
    data class PackageDetails(val id: Long) : Overlay
    data class EditPackage(val id: Long) : Overlay
    data class Delete(val ids: Set<Long>) : Overlay
    data class SpeedLimit(val ids: Set<Long>, val current: Int) : Overlay
    data class ArchivePassword(val itemId: Long) : Overlay
}

/** 다운로드 목록 화면의 상태. 화면을 돌려도 남아 있도록 뷰모델이 들고 있다. */
class HomeState {
    var overlay by mutableStateOf<Overlay?>(null)

    /** 방금 추가해서 화면에 보여 줘야 하는 묶음. */
    var reveal by mutableStateOf<Long?>(null)

    /** 길게 눌러 고른 항목들. 비어 있지 않으면 선택 모드다. */
    var selection by mutableStateOf(emptySet<Long>())
        private set

    private val expanded = mutableStateMapOf<Long, Boolean>()

    /** 파일이 많은 묶음은 접어 둔다. 사용자가 직접 펴거나 접었으면 그대로 따른다. */
    fun isExpanded(pack: DownloadPackage): Boolean = expanded[pack.id] ?: (pack.items.size <= FOLD_OVER)

    fun toggleExpanded(pack: DownloadPackage) {
        expanded[pack.id] = !isExpanded(pack)
    }

    fun toggle(ids: Set<Long>) {
        selection = if (selection.containsAll(ids)) selection - ids else selection + ids
    }

    fun select(ids: Set<Long>) {
        selection = ids
    }

    fun clearSelection() {
        selection = emptySet()
    }

    /** 그사이 목록에서 사라진 항목을 뺀다. */
    fun retain(existing: Set<Long>) {
        if (!existing.containsAll(selection)) selection = selection intersect existing
    }

    private companion object {
        const val FOLD_OVER = 30
    }
}
