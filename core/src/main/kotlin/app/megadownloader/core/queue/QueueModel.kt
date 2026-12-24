package app.megadownloader.core.queue

import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.link.MegaLink
import kotlinx.serialization.Serializable

@Serializable
enum class ItemState {
    /** 차례를 기다리는 중. 이름과 크기를 아직 모를 수도 있다. */
    QUEUED,
    DOWNLOADING,
    PAUSED,
    /** 다 받은 뒤 무결성을 확인하는 중. */
    CHECKING,
    EXTRACTING,
    COMPLETED,
    ERROR,
}

@Serializable
data class ItemError(
    val code: ErrorCode,
    val detail: String? = null,
    /** 이 시각이 되면 자동으로 다시 시도한다. null이면 사용자가 직접 다시 시도해야 한다. */
    val retryAt: Long? = null,
)

/** 압축 해제 결과. 진행 중인 상태는 [ItemState.EXTRACTING]으로 나타낸다. */
@Serializable
enum class ExtractResult { NONE, DONE, WRONG_PASSWORD, UNSUPPORTED, FAILED }

@Serializable
data class DownloadItem(
    val id: Long,
    val link: MegaLink,
    val name: String? = null,
    val size: Long = -1,
    /** 폴더 링크 안에서의 상대 경로. */
    val path: String = "",
    val state: ItemState = ItemState.QUEUED,
    val error: ItemError? = null,
    /** 받은 바이트 수. 받는 도중의 실시간 값은 [ItemProgress]에 있다. */
    val downloaded: Long = 0,
    /** 저장할 파일의 절대 경로. 처음 시작할 때 정해지고, 받는 동안에는 뒤에 [PART_SUFFIX]가 붙는다. */
    val file: String? = null,
    /** 동시 다운로드 수와 전체 일시정지를 무시하고 바로 받는다. */
    val forced: Boolean = false,
    /** KB/s. 0이면 제한하지 않는다. */
    val speedLimitKb: Int = 0,
    /** 오류가 이어진 횟수. 재시도 간격을 늘리는 데 쓴다. */
    val failures: Int = 0,
    val completedAt: Long? = null,
    val extraction: ExtractResult = ExtractResult.NONE,
) {
    /** 아직 목록을 펼치지 않은 폴더 링크. */
    val isUnresolvedFolder: Boolean get() = link.kind == MegaLink.Kind.FOLDER

    val needsInfo: Boolean get() = isUnresolvedFolder || name == null

    val isFinished: Boolean
        get() = state == ItemState.COMPLETED || state == ItemState.EXTRACTING

    /** 지금 일하고 있는지. */
    val isActive: Boolean
        get() = state == ItemState.DOWNLOADING || state == ItemState.CHECKING || state == ItemState.EXTRACTING

    /** 멈춰 있지만 사용자가 원하면 받을 수 있는지. 오류가 난 것은 뺀다. */
    val isLeft: Boolean get() = state == ItemState.QUEUED || state == ItemState.PAUSED

    val displayName: String get() = name ?: link.id

    companion object {
        const val PART_SUFFIX = ".part"
    }
}

@Serializable
data class DownloadPackage(
    val id: Long,
    val name: String,
    /** 사용자가 이름을 정하지 않아, 처음 확인된 파일이나 폴더 이름을 따르기로 했다. */
    val autoName: Boolean = false,
    val directory: String,
    /** [directory] 아래에 묶음 이름으로 폴더를 만들어 저장한다. */
    val subfolder: Boolean = true,
    /** 실제로 만든 하위 폴더 이름. 정해진 뒤에는 묶음 이름을 바꿔도 그대로 둔다. */
    val folderName: String? = null,
    val extract: Boolean = false,
    val password: String = "",
    val items: List<DownloadItem> = emptyList(),
)

@Serializable
data class QueueSnapshot(
    val packages: List<DownloadPackage> = emptyList(),
    val running: Boolean = false,
    val nextId: Long = 1,
)

/** 인터넷 연결 상태. [METERED]는 모바일 데이터처럼 쓴 만큼 요금이 드는 연결이다. */
enum class Connectivity { OFFLINE, METERED, UNMETERED }

data class QueueState(
    val packages: List<DownloadPackage> = emptyList(),
    /** 사용자가 다운로드를 켜 두었는지. 받을 것이 없어도 켜져 있을 수 있다. */
    val running: Boolean = false,
    /** MEGA 전송 한도 때문에 이 시각까지 새로 시작하지 않는다. */
    val quotaUntil: Long? = null,
    /** 인터넷이 없거나, Wi-Fi에서만 받기로 했는데 Wi-Fi가 아니다. */
    val waitingForNetwork: Boolean = false,
    /** 지금 하는 일이 없더라도 이 시각에는 다시 움직여야 한다. */
    val wakeAt: Long? = null,
) {
    val items: Sequence<DownloadItem> get() = packages.asSequence().flatMap { it.items }

    /** 받거나 확인하거나 압축을 푸는 중이다. 이때는 기기가 잠들면 안 된다. */
    val isBusy: Boolean get() = items.any { it.isActive }

    /** 때가 되면 스스로 이어서 할 일이 남아 있다. */
    val hasPending: Boolean
        get() = items.any { (running || it.forced) && (it.state == ItemState.QUEUED || it.error?.retryAt != null) }

    /** 지금 받고 있거나, 저절로 받기 시작할 것이 있다. */
    val isWorking: Boolean
        get() = hasPending || items.any { it.state == ItemState.DOWNLOADING || it.state == ItemState.CHECKING }

    fun packageOf(itemId: Long): DownloadPackage? = packages.firstOrNull { p -> p.items.any { it.id == itemId } }
    fun item(itemId: Long): DownloadItem? = items.firstOrNull { it.id == itemId }

    /** 바뀌지 않은 묶음과 항목은 같은 객체로 남겨 화면이 다시 그려지지 않게 한다. */
    internal inline fun mapItems(transform: (DownloadItem) -> DownloadItem): QueueState {
        var changed = false
        val mapped = packages.map { pack ->
            var packageChanged = false
            val items = pack.items.map { item -> transform(item).also { if (it !== item) packageChanged = true } }
            if (packageChanged) pack.copy(items = items).also { changed = true } else pack
        }
        return if (changed) copy(packages = mapped) else this
    }

    internal inline fun mapPackage(id: Long, transform: (DownloadPackage) -> DownloadPackage): QueueState =
        copy(packages = packages.map { if (it.id == id) transform(it) else it })
}

data class ItemProgress(
    val downloaded: Long,
    /** 바이트/초. */
    val speed: Long = 0,
    val connections: Int = 0,
    /** 무결성 확인이나 압축 해제의 진행률(0~1). 다운로드 중에는 null. */
    val fraction: Float? = null,
)

data class QueueProgress(val items: Map<Long, ItemProgress> = emptyMap()) {
    val speed: Long get() = items.values.sumOf { it.speed }
    val connections: Int get() = items.values.sumOf { it.connections }
}

/** 새로 추가할 링크들. 한 번에 추가한 링크는 묶음 하나가 된다. */
data class AddRequest(
    val links: List<MegaLink>,
    val name: String = "",
    val directory: String? = null,
    val subfolder: Boolean = true,
    val extract: Boolean = false,
    val password: String = "",
)

data class AddResult(val packageId: Long?, val added: Int, val duplicates: Int)

enum class MoveTo { TOP, UP, DOWN, BOTTOM }

sealed interface QueueEvent {
    data class FileCompleted(val item: DownloadItem, val path: String) : QueueEvent
    data class Extracted(val item: DownloadItem, val directory: String, val files: List<String>) : QueueEvent
    data class FileFailed(val item: DownloadItem) : QueueEvent
    data class QuotaExceeded(val until: Long) : QueueEvent

    /** 받을 것이 더 없다. [name]은 받은 파일이 하나뿐일 때 그 이름이다. */
    data class AllDone(val completed: Int, val failed: Int, val name: String?) : QueueEvent
}
