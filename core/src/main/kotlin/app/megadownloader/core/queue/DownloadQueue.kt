package app.megadownloader.core.queue

import app.megadownloader.core.api.ErrorCode
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.api.RemoteFile
import app.megadownloader.core.api.RemoteFolder
import app.megadownloader.core.crypto.FileKey
import app.megadownloader.core.crypto.MegaMac
import app.megadownloader.core.download.FileDownloader
import app.megadownloader.core.download.RateLimiter
import app.megadownloader.core.download.RenewableUrl
import app.megadownloader.core.download.SegmentState
import app.megadownloader.core.download.Segments
import app.megadownloader.core.download.Transfer
import app.megadownloader.core.extract.ArchiveExtractor
import app.megadownloader.core.extract.ArchiveName
import app.megadownloader.core.extract.ExtractException
import app.megadownloader.core.queue.DownloadItem.Companion.PART_SUFFIX
import app.megadownloader.core.settings.Settings
import app.megadownloader.core.util.EventLog
import app.megadownloader.core.util.FileNames
import app.megadownloader.core.util.JsonFile
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * 다운로드 목록 전체를 관리한다. 이름 확인, 차례 정하기, 재시도, 무결성 확인, 압축 해제, 저장을 맡는다.
 *
 * 상태를 바꾸는 일은 모두 [confined] 디스패처에서만 하므로 따로 잠그지 않는다.
 * 네트워크와 디스크 작업은 다른 디스패처로 보내고 결과만 이곳으로 가져온다.
 */
class DownloadQueue(
    parentScope: CoroutineScope,
    private val api: MegaApi,
    private val downloader: FileDownloader,
    private val settings: StateFlow<Settings>,
    private val connectivity: StateFlow<Connectivity>,
    stateDirectory: File,
    private val defaultDirectory: () -> File,
    private val log: EventLog,
    private val extractor: ArchiveExtractor = ArchiveExtractor(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val progressInterval: Duration = 1.seconds,
) {
    private val confined = Dispatchers.Default.limitedParallelism(1)
    private val scope =
        CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) + confined)

    private val queueFile = JsonFile(File(stateDirectory, "queue.json"), QueueSnapshot.serializer())
    private val progressFile = JsonFile(
        File(stateDirectory, "progress.json"),
        MapSerializer(Long.serializer(), ListSerializer(SegmentState.serializer())),
    )
    private val queueWrite = Mutex()
    private val progressWrite = Mutex()

    private val restored = queueFile.read() ?: QueueSnapshot()
    private var nextId = restored.nextId

    /** 아직 다 받지 않은 파일들의 구간 상태. */
    private val saved = HashMap(progressFile.read().orEmpty())

    private val mutableState = MutableStateFlow(QueueState(packages = restored.packages.map(::afterRestart)))
    val state: StateFlow<QueueState> = mutableState.asStateFlow()

    private val mutableProgress = MutableStateFlow(QueueProgress())

    /** 받는 중인 항목들의 실시간 상태. [state]보다 훨씬 자주 바뀌어 따로 둔다. */
    val progress: StateFlow<QueueProgress> = mutableProgress.asStateFlow()

    private val mutableEvents = MutableSharedFlow<QueueEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<QueueEvent> = mutableEvents.asSharedFlow()

    private val opened = AtomicBoolean()
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)
    private val activity = Channel<Unit>(Channel.CONFLATED)

    private val downloads = HashMap<Long, ActiveDownload>()
    private val lookups = HashMap<Long, Job>()
    private val extractions = HashMap<Long, ActiveExtraction>()
    private val verification = Mutex()
    private val extraction = Mutex()

    private var online = false
    private val completedInRun = ArrayList<String>()
    private var failedInRun = 0
    private var wasWorking = false

    private class ActiveDownload(val id: Long) {
        var job: Job? = null
        var transfer: Transfer? = null
        val limiter = RateLimiter()
        val speed = SpeedMeter()

        /** 네트워크를 쓰는 단계인지. 무결성 확인은 동시 다운로드 자리를 차지하지 않는다. */
        var transferring = true

        @Volatile
        var checked: Float? = null
    }

    private class ActiveExtraction {
        var job: Job? = null

        @Volatile
        var fraction: Float = 0f
    }

    private sealed interface Outcome {
        class Completed(val file: File) : Outcome
        data object Stopped : Outcome
        class Failed(val error: MegaException) : Outcome
    }

    /** 앱이 죽기 전에 하던 일을 다시 시작할 수 있는 상태로 되돌린다. */
    private fun afterRestart(pack: DownloadPackage): DownloadPackage = pack.copy(
        items = pack.items.map { item ->
            when (item.state) {
                ItemState.DOWNLOADING, ItemState.CHECKING -> item.copy(
                    state = ItemState.QUEUED,
                    downloaded = saved[item.id]?.sumOf { it.position - it.start } ?: 0,
                )
                else -> item
            }
        },
    )

    /**
     * 저장된 목록으로 일을 시작한다. 여러 번 불러도 처음 한 번만 효과가 있다.
     *
     * @param autoStart 지난번에 받던 중이었다면 이어서 받는다.
     */
    fun open(autoStart: Boolean) {
        if (!opened.compareAndSet(false, true)) return
        scope.launch {
            if (autoStart && restored.running) mutableState.value = mutableState.value.copy(running = true)
            mutableState.value.items.filter { it.state == ItemState.EXTRACTING }.forEach { item ->
                launchExtraction(item)
            }
            launch { watchConditions() }
            launch { trackProgress() }
            launch { saveChanges() }
            schedule()
        }
    }

    // ---- 사용자 조작 ----

    suspend fun add(request: AddRequest): AddResult = withContext(confined) {
        val known = pendingIdentities()
        val fresh = request.links.filter { known.add(it.identity) }
        val duplicates = request.links.size - fresh.size
        if (fresh.isEmpty()) return@withContext AddResult(null, 0, duplicates)

        val name = request.name.trim()
        val pack = DownloadPackage(
            id = nextId++,
            name = name.ifEmpty { fresh.first().id },
            autoName = name.isEmpty(),
            directory = request.directory?.ifBlank { null } ?: baseDirectory(),
            subfolder = request.subfolder,
            extract = request.extract,
            password = request.password,
            items = fresh.map { link ->
                val item = DownloadItem(id = nextId++, link = link)
                if (link.hasUsableKey) item else item.copy(state = ItemState.ERROR, error = ItemError(ErrorCode.KEY_MISSING))
            },
        )
        mutableState.value = mutableState.value.let { it.copy(packages = it.packages + pack) }
        log.info("링크 ${fresh.size}개 추가" + if (duplicates > 0) " (이미 목록에 있는 ${duplicates}개 제외)" else "")
        wake()
        AddResult(pack.id, fresh.size, duplicates)
    }

    /** 대기 중인 항목을 모두 받기 시작한다. 기다리는 것이 하나도 없으면 멈춰 둔 항목을 이어받는다. */
    fun start() = act {
        val current = mutableState.value
        val waiting = current.items.any { it.state == ItemState.QUEUED || it.error?.retryAt != null || it.isActive }
        mutableState.value = current.copy(running = true, quotaUntil = null).mapItems { item ->
            when {
                item.error?.retryAt != null -> item.queued()
                !waiting && item.state == ItemState.PAUSED -> item.queued()
                else -> item
            }
        }
        log.info("다운로드 시작")
    }

    /** 받던 것을 모두 멈춘다. 압축 해제는 도중에 멈추면 처음부터 다시 해야 하므로 끝까지 한다. */
    fun pause() = act {
        mutableState.value = mutableState.value.copy(running = false)
            .mapItems { if (it.forced) it.copy(forced = false) else it }
        suspendDownloads { true }
        log.info("다운로드 일시정지")
    }

    fun pause(ids: Set<Long>) = act {
        updateItems(ids) { item ->
            when (item.state) {
                ItemState.QUEUED, ItemState.DOWNLOADING, ItemState.CHECKING, ItemState.ERROR ->
                    item.copy(
                        state = ItemState.PAUSED,
                        error = null,
                        forced = false,
                        // 연결이 다 정리되기 전에도 화면의 받은 양이 되돌아가지 않게 한다.
                        downloaded = downloads[item.id]?.transfer?.segments?.downloaded ?: item.downloaded,
                    )
                else -> item
            }
        }
        for (id in ids) {
            downloads[id]?.job?.cancel()
            lookups.remove(id)?.cancel()
            extractions[id]?.job?.cancel()
        }
    }

    /** 멈췄거나 실패한 항목을 다시 받는다. 전체가 멈춰 있을 때는 이 항목들만 바로 시작한다. */
    fun resume(ids: Set<Long>) = act {
        val damaged = mutableState.value.items
            .filter { it.id in ids && it.error?.code == ErrorCode.INTEGRITY }
            .mapTo(HashSet()) { it.id }
        damaged.forEach { discard(it) }
        val running = mutableState.value.running
        updateItems(ids - damaged) { item ->
            if (item.state == ItemState.PAUSED || item.state == ItemState.ERROR) {
                item.queued().copy(failures = 0, forced = item.forced || !running)
            } else {
                item
            }
        }
    }

    /** 동시 다운로드 수나 전체 일시정지와 상관없이 바로 받는다. */
    fun force(ids: Set<Long>) = act {
        updateItems(ids) { item ->
            when (item.state) {
                ItemState.QUEUED, ItemState.PAUSED -> item.queued().copy(forced = true)
                else -> item
            }
        }
    }

    /** 받은 데이터를 버리고 처음부터 다시 받는다. 이미 완성된 파일은 지우지 않는다. */
    fun restart(ids: Set<Long>) = act { ids.forEach { discard(it) } }

    /** 무결성 확인에 실패한 파일을 그대로 쓰기로 한다. */
    fun accept(id: Long) = act {
        val item = mutableState.value.item(id) ?: return@act
        val file = item.file ?: return@act
        if (item.error?.code != ErrorCode.INTEGRITY) return@act
        try {
            val final = withContext(Dispatchers.IO) { publish(File(file)) }
            complete(id, final)
            log.warn("무결성 확인을 건너뛰고 완료: ${final.name}")
        } catch (e: MegaException) {
            fail(id, e)
        }
    }

    /** 목록에서 지운다. 받다 만 파일은 쓸 수 없으므로 항상 지우고, 완성된 파일은 [deleteFiles]일 때만 지운다. */
    fun remove(ids: Set<Long>, deleteFiles: Boolean) = act {
        val current = mutableState.value
        val removed = current.packages.flatMap { pack -> pack.items.filter { it.id in ids }.map { pack to it } }
        if (removed.isEmpty()) return@act
        mutableState.value = current.copy(
            packages = current.packages.mapNotNull { pack ->
                val left = pack.items.filter { it.id !in ids }
                if (left.size == pack.items.size) pack else pack.copy(items = left).takeIf { left.isNotEmpty() }
            },
        )
        for ((pack, item) in removed) {
            saved.remove(item.id)
            lookups.remove(item.id)?.cancel()
            val jobs = listOfNotNull(downloads[item.id]?.job, extractions[item.id]?.job)
            jobs.forEach { it.cancel() }
            val path = item.file ?: continue
            scope.launch {
                jobs.forEach { it.join() }
                withContext(Dispatchers.IO) {
                    val deleted = listOf(File(path + PART_SUFFIX), File(path))
                        .filterIndexed { index, _ -> index == 0 || deleteFiles }
                        .count { it.delete() }
                    if (deleted > 0) deleteEmptyFolders(File(path).parentFile, File(pack.directory))
                }
            }
        }
        persistProgress()
    }

    fun clearCompleted() = act {
        val done = mutableState.value.items.filter { it.state == ItemState.COMPLETED }.mapTo(HashSet()) { it.id }
        val current = mutableState.value
        mutableState.value = current.copy(
            packages = current.packages.mapNotNull { pack ->
                pack.copy(items = pack.items.filter { it.id !in done }).takeIf { it.items.isNotEmpty() }
            },
        )
    }

    fun movePackage(id: Long, to: MoveTo) = act {
        mutableState.value = mutableState.value.let { it.copy(packages = it.packages.moved(to) { pack -> pack.id == id }) }
    }

    fun moveItem(id: Long, to: MoveTo) = act {
        val pack = mutableState.value.packageOf(id) ?: return@act
        mutableState.value = mutableState.value.mapPackage(pack.id) { it.copy(items = it.items.moved(to) { item -> item.id == id }) }
    }

    /** 저장 위치를 바꿔도 이미 받기 시작한 파일은 원래 자리에 남는다. */
    fun editPackage(id: Long, name: String, directory: String, subfolder: Boolean, extract: Boolean, password: String) = act {
        mutableState.value = mutableState.value.mapPackage(id) { pack ->
            val newName = name.trim().ifEmpty { pack.name }
            val moved = directory != pack.directory || subfolder != pack.subfolder
            pack.copy(
                name = newName,
                autoName = pack.autoName && newName == pack.name,
                directory = directory.ifBlank { pack.directory },
                subfolder = subfolder,
                folderName = if (moved) null else pack.folderName,
                extract = extract,
                password = password,
            )
        }
        val pack = mutableState.value.packages.firstOrNull { it.id == id } ?: return@act
        if (extract) {
            pack.items.filter { it.state == ItemState.COMPLETED && it.extraction != ExtractResult.DONE }
                .forEach { extractIfReady(it.id) }
        }
    }

    fun setSpeedLimit(ids: Set<Long>, kilobytes: Int) = act {
        val limit = kilobytes.coerceAtLeast(0)
        updateItems(ids) { it.copy(speedLimitKb = limit) }
        for (id in ids) downloads[id]?.limiter?.bytesPerSecond = limit * 1024L
    }

    /** 완료된 압축 파일을 지금 푼다. [password]를 주면 묶음의 암호로 저장한다. */
    fun extract(id: Long, password: String? = null) = act {
        val pack = mutableState.value.packageOf(id) ?: return@act
        if (password != null) mutableState.value = mutableState.value.mapPackage(pack.id) { it.copy(password = password) }
        extractIfReady(id, requested = true)
    }

    /** 전송 한도나 재시도 대기 시간을 기다리지 않고 지금 다시 해 본다. */
    fun retryNow() = act {
        mutableState.value = mutableState.value.copy(quotaUntil = null)
            .mapItems { if (it.error?.retryAt != null) it.queued() else it }
    }

    /** 기기가 잠들어 제때 깨지 못했을 때 바깥에서 다시 살펴보게 한다. */
    fun wake() {
        wakeUp.trySend(Unit)
    }

    /** 지금까지의 상태를 모두 저장한다. 앱이 곧 종료될 수 있을 때 부른다. */
    suspend fun flush() = withContext(confined) {
        checkpoint()
        persistQueue()
    }

    // ---- 일정 관리 ----

    private fun act(block: suspend () -> Unit) {
        scope.launch {
            block()
            wake()
        }
    }

    private suspend fun watchConditions() {
        combine(settings, connectivity) { settings, connectivity -> settings to connectivity }
            .collect { (settings, connectivity) ->
                val limit = settings.speedLimitKb * 1024L
                if (downloader.limiter.bytesPerSecond != limit) downloader.limiter.bytesPerSecond = limit
                online = when (connectivity) {
                    Connectivity.OFFLINE -> false
                    Connectivity.METERED -> !settings.wifiOnly
                    Connectivity.UNMETERED -> true
                }
                if (!online) suspendDownloads { it.transferring }
                wake()
            }
    }

    private suspend fun schedule() {
        while (true) {
            // 깨우는 신호가 이미 와 있으면 receive()가 취소를 확인하지 않고 바로 돌아온다.
            currentCoroutineContext().ensureActive()
            val next = tick()
            if (next == null) {
                wakeUp.receive()
            } else {
                withTimeoutOrNull((next - clock()).coerceAtLeast(MIN_WAIT_MILLIS)) { wakeUp.receive() }
            }
        }
    }

    /** 지금 할 수 있는 일을 모두 시작하고, 다음에 다시 살펴볼 시각을 돌려준다. */
    private fun tick(): Long? {
        val now = clock()
        var current = mutableState.value
        if (current.quotaUntil != null && current.quotaUntil <= now) current = current.copy(quotaUntil = null)
        current = current.mapItems { item ->
            val due = item.error?.retryAt?.let { it <= now } ?: false
            if (due && (current.running || item.forced)) item.queued() else item
        }
        mutableState.value = current

        if (online) {
            startLookups()
            if (current.quotaUntil == null) startDownloads()
        }

        current = mutableState.value
        val pending = current.hasPending || lookups.isNotEmpty()
        val next = listOfNotNull(
            current.quotaUntil,
            current.items.filter { current.running || it.forced }.mapNotNull { it.error?.retryAt }.minOrNull(),
        ).minOrNull()
        mutableState.value = current.copy(waitingForNetwork = !online && pending, wakeAt = next)

        val working = downloads.isNotEmpty() || extractions.isNotEmpty() || current.hasPending
        // 사용자가 전체를 멈춘 것은 "모두 끝남"이 아니다.
        val nothingLeft = current.items.none { it.state == ItemState.QUEUED }
        if (wasWorking && !working && nothingLeft && completedInRun.size + failedInRun > 0) {
            mutableEvents.tryEmit(QueueEvent.AllDone(completedInRun.size, failedInRun, completedInRun.singleOrNull()))
        }
        if (!working) {
            completedInRun.clear()
            failedInRun = 0
        }
        wasWorking = working
        return next
    }

    private fun startLookups() {
        for (item in mutableState.value.items) {
            if (lookups.size >= MAX_LOOKUPS) return
            if (item.state == ItemState.QUEUED && item.needsInfo && item.id !in lookups) launchLookup(item)
        }
    }

    private fun startDownloads() {
        val current = mutableState.value
        var slots = settings.value.maxDownloads - downloads.values.count { it.transferring }
        val ready = current.items.filter { it.state == ItemState.QUEUED && !it.needsInfo && it.id !in downloads }
        for (item in ready.sortedByDescending { it.forced }) {
            if (!item.forced && (!current.running || slots <= 0)) return
            slots--
            launchDownload(item)
        }
    }

    private fun suspendDownloads(which: (ActiveDownload) -> Boolean) {
        for (active in downloads.values.filter(which)) {
            updateItem(active.id) { if (it.isActive) it.copy(state = ItemState.QUEUED) else it }
            active.job?.cancel()
        }
    }

    // ---- 이름과 크기 확인 ----

    private fun launchLookup(item: DownloadItem) {
        // 시작하기도 전에 취소되면 정리할 기회가 없으므로 첫 중단 지점까지는 바로 실행한다.
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (item.isUnresolvedFolder) expand(item.id, api.folder(item.link)) else describe(item.id, api.fileInfo(item.link))
            } catch (e: MegaException) {
                fail(item.id, e)
            } finally {
                if (lookups[item.id] === coroutineContext.job) lookups.remove(item.id)
                wake()
            }
        }
        if (job.isActive) lookups[item.id] = job
    }

    private fun describe(id: Long, file: RemoteFile) {
        mutableState.value = mutableState.value.mapItems {
            if (it.id != id) return@mapItems it
            it.copy(name = file.name, size = file.size, link = file.link.copy(hidden = it.link.hidden), failures = 0)
        }.withAutoName(id)
    }

    /** 폴더 링크 하나를 그 안의 파일들로 바꾼다. */
    private fun expand(id: Long, folder: RemoteFolder) {
        val pack = mutableState.value.packageOf(id) ?: return
        val source = pack.items.first { it.id == id }
        if (folder.files.isEmpty()) throw MegaException(ErrorCode.FOLDER_EMPTY, folder.name)

        // 폴더 하나만 담긴 묶음은 묶음 폴더가 곧 그 폴더이므로 한 겹 더 만들지 않는다.
        val alone = pack.items.size == 1
        val prefix = if (alone && pack.subfolder) "" else FileNames.sanitize(folder.name)
        val known = pendingIdentities()
        val files = folder.files.filter { known.add(it.link.identity) }.map { file ->
            DownloadItem(
                id = nextId++,
                link = file.link.copy(hidden = source.link.hidden),
                name = file.name,
                size = file.size,
                path = listOf(prefix, file.path).filter { it.isNotEmpty() }.joinToString("/"),
                forced = source.forced,
                speedLimitKb = source.speedLimitKb,
            )
        }
        log.info("폴더 '${folder.name}'에서 파일 ${files.size}개 확인")
        val current = mutableState.value
        val expanded = current.copy(
            packages = current.packages.mapNotNull { other ->
                if (other.id != pack.id) return@mapNotNull other
                other.copy(
                    name = if (other.autoName && alone) folder.name else other.name,
                    autoName = other.autoName && !alone,
                    items = other.items.flatMap { if (it.id == id) files else listOf(it) },
                ).takeIf { it.items.isNotEmpty() }
            },
        )
        mutableState.value = files.firstOrNull()?.let { expanded.withAutoName(it.id) } ?: expanded
    }

    /** 이름을 정하지 않은 묶음은 목록에서 가장 앞선 파일의 이름을 따른다. */
    private fun QueueState.withAutoName(itemId: Long): QueueState {
        val pack = packageOf(itemId) ?: return this
        if (!pack.autoName || pack.folderName != null) return this
        val name = pack.items.firstNotNullOfOrNull { it.name } ?: return this
        return mapPackage(pack.id) {
            it.copy(name = FileNames.titleOf(name), autoName = it.items.any { item -> item.needsInfo })
        }
    }

    // ---- 다운로드 ----

    private fun launchDownload(item: DownloadItem) {
        val active = ActiveDownload(item.id)
        downloads[item.id] = active
        updateItem(item.id) { it.copy(state = ItemState.DOWNLOADING, error = null) }
        activity.trySend(Unit)
        active.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val outcome = try {
                Outcome.Completed(download(active))
            } catch (_: CancellationException) {
                Outcome.Stopped
            } catch (e: MegaException) {
                Outcome.Failed(e)
            } catch (e: Exception) {
                Outcome.Failed(MegaException(ErrorCode.UNKNOWN, e.toString(), cause = e))
            }
            finish(active, outcome)
        }
    }

    private suspend fun download(active: ActiveDownload): File {
        val item = mutableState.value.item(active.id) ?: throw CancellationException()
        val key = FileKey.parse(item.link.key) ?: throw MegaException(ErrorCode.KEY_MISSING)
        val target = locate(item)
        val part = File(target.path + PART_SUFFIX)

        val segments = saved[item.id]?.let { states ->
            withContext(Dispatchers.IO) { if (part.length() == item.size) Segments.restore(item.size, states) else null }
        }
        if (segments == null || !segments.isComplete) receive(active, item, key, part, segments)

        active.transferring = false
        wake()
        val size = mutableState.value.item(active.id)?.size ?: throw CancellationException()
        if (settings.value.verifyIntegrity && size > 0) verify(active, key, part, size)
        return publishSafely(target)
    }

    private suspend fun receive(active: ActiveDownload, item: DownloadItem, key: FileKey, part: File, restored: Segments?) {
        val ticket = api.ticket(item.link)
        val size = ticket.file.size
        val connections = settings.value.connectionsPerFile
        val segments = restored?.takeIf { it.size == size } ?: Segments.create(size, connections).also {
            // 새로 만든 빈 파일에 예전 기록이 남아 있으면 받지 않은 곳을 받았다고 착각하게 된다.
            if (saved.remove(item.id) != null) persistProgress()
        }
        updateItem(item.id) { it.copy(size = size, downloaded = segments.downloaded) }

        val transfer = Transfer(key, segments, part, connections, active.limiter)
        active.limiter.bytesPerSecond = (mutableState.value.item(item.id)?.speedLimitKb ?: 0) * 1024L
        active.transfer = transfer
        checkSpace(part)
        if (size >= SAVE_AT_ONCE_BYTES) persistQueue()
        log.info("받는 중: ${item.displayName}")
        downloader.download(transfer, RenewableUrl(ticket.url) { api.ticket(item.link).url })
        saved[item.id] = segments.snapshot()
    }

    /** 저장할 경로를 정한다. 한 번 정하면 이어받을 때도 같은 경로를 쓴다. */
    private suspend fun locate(item: DownloadItem): File {
        item.file?.let { return File(it) }
        val pack = mutableState.value.packageOf(item.id) ?: throw CancellationException()
        val folder = pack.folderName ?: FileNames.sanitize(pack.name)
        if (pack.subfolder && pack.folderName == null) {
            mutableState.value = mutableState.value.mapPackage(pack.id) { it.copy(folderName = folder, autoName = false) }
        }
        val base = if (pack.subfolder) File(pack.directory, folder) else File(pack.directory)
        val directory = if (item.path.isEmpty()) base else File(base, FileNames.sanitizePath(item.path))
        // 대소문자를 구분하지 않는 저장소도 있다.
        val reserved = mutableState.value.items.mapNotNullTo(HashSet()) { it.file?.lowercase() }
        val target = withContext(Dispatchers.IO) {
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                throw MegaException(ErrorCode.STORAGE_ERROR, "폴더를 만들 수 없음: $directory")
            }
            val name = FileNames.unique(FileNames.sanitize(item.displayName)) { candidate ->
                val file = File(directory, candidate)
                file.path.lowercase() in reserved || file.exists() || File(file.path + PART_SUFFIX).exists()
            }
            File(directory, name)
        }
        // 기다리는 사이 같은 이름을 다른 다운로드가 먼저 차지했을 수 있다.
        if (mutableState.value.items.any { it.file.equals(target.path, ignoreCase = true) }) return locate(item)
        updateItem(item.id) { it.copy(file = target.path) }
        return target
    }

    private suspend fun checkSpace(part: File) {
        val transfers = downloads.values.mapNotNull { it.transfer }
        withContext(Dispatchers.IO) {
            val directory = part.parentFile ?: return@withContext
            val volume = directory.totalSpace
            val needed = transfers.filter { it.partFile.parentFile?.totalSpace == volume }
                .sumOf { it.segments.size - it.segments.downloaded }
            val free = directory.usableSpace
            if (volume > 0 && free < needed) {
                throw MegaException(ErrorCode.STORAGE_FULL, "필요 ${needed / MEGABYTE}MB, 남음 ${free / MEGABYTE}MB")
            }
        }
    }

    private suspend fun verify(active: ActiveDownload, key: FileKey, part: File, size: Long) {
        updateItem(active.id) { it.copy(state = ItemState.CHECKING, downloaded = size) }
        active.checked = 0f
        val mac = verification.withLock {
            val job = currentCoroutineContext().job
            withContext(Dispatchers.IO) {
                try {
                    part.inputStream().use { input ->
                        MegaMac.compute(input, key) { read ->
                            active.checked = (read.toFloat() / size).coerceIn(0f, 1f)
                            job.isActive
                        }
                    }
                } catch (e: IOException) {
                    throw FileDownloader.storageError(e, part)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (mac == null || !mac.contentEquals(key.metaMac)) throw MegaException(ErrorCode.INTEGRITY)
    }

    /** 이름을 바꾸고 나면 취소되더라도 결과를 버리지 않는다. */
    private suspend fun publishSafely(target: File): File =
        withContext(NonCancellable) { withContext(Dispatchers.IO) { publish(target) } }

    private fun publish(target: File): File {
        // renameTo는 이미 있는 파일을 말없이 덮어쓴다.
        val final = if (!target.exists()) target else {
            File(target.parentFile, FileNames.unique(target.name) { File(target.parentFile, it).exists() })
        }
        if (!File(target.path + PART_SUFFIX).renameTo(final)) {
            throw MegaException(ErrorCode.STORAGE_ERROR, "이름을 바꿀 수 없음: ${final.name}")
        }
        return final
    }

    private fun finish(active: ActiveDownload, outcome: Outcome) {
        downloads.remove(active.id)
        val segments = active.transfer?.segments
        val exists = mutableState.value.item(active.id) != null
        if (exists && segments != null && outcome !is Outcome.Completed) {
            saved[active.id] = segments.snapshot()
            updateItem(active.id) { it.copy(downloaded = segments.downloaded) }
        }
        when (outcome) {
            is Outcome.Completed -> complete(active.id, outcome.file)
            is Outcome.Stopped -> updateItem(active.id) { if (it.isActive) it.copy(state = ItemState.QUEUED) else it }
            is Outcome.Failed -> fail(active.id, outcome.error)
        }
        scope.launch { persistProgress() }
        wake()
    }

    private fun complete(id: Long, file: File) {
        saved.remove(id)
        updateItem(id) {
            it.copy(
                state = ItemState.COMPLETED,
                error = null,
                downloaded = it.size,
                file = file.path,
                forced = false,
                failures = 0,
                completedAt = clock(),
            )
        }
        val item = mutableState.value.item(id) ?: return
        completedInRun += file.name
        log.info("완료: ${file.name}")
        mutableEvents.tryEmit(QueueEvent.FileCompleted(item, file.path))
        if (mutableState.value.packageOf(id)?.extract == true) extractIfReady(id)
    }

    private fun fail(id: Long, error: MegaException) {
        val item = mutableState.value.item(id) ?: return
        // 사용자가 그 사이 멈춘 항목을 오류로 바꾸지 않는다.
        if (item.state == ItemState.PAUSED) return
        if (error.code == ErrorCode.QUOTA_EXCEEDED) {
            val until = clock() + (error.retryAfterSeconds?.coerceIn(30, MAX_QUOTA_SECONDS) ?: DEFAULT_QUOTA_SECONDS) * 1000
            log.warn("MEGA 전송 한도 초과 (${error.message})")
            if (mutableState.value.quotaUntil == null) mutableEvents.tryEmit(QueueEvent.QuotaExceeded(until))
            mutableState.value = mutableState.value.copy(quotaUntil = until)
            updateItem(id) { it.queued() }
            return
        }
        if (error.code == ErrorCode.NETWORK && !online) {
            updateItem(id) { it.queued() }
            return
        }
        val failures = item.failures + 1
        val options = settings.value
        val retryAt = if (options.retryErrors && error.code.transient && failures <= MAX_AUTO_RETRIES) {
            val minutes = minOf(1L shl (failures - 1).coerceAtMost(10), options.retryMinutes.toLong())
            clock() + minutes * 60_000
        } else {
            null
        }
        updateItem(id) {
            it.copy(state = ItemState.ERROR, error = ItemError(error.code, error.detail, retryAt), failures = failures)
        }
        log.error("${item.displayName}: ${error.code}" + error.detail?.let { " ($it)" }.orEmpty())
        if (retryAt == null) {
            failedInRun++
            mutableState.value.item(id)?.let { mutableEvents.tryEmit(QueueEvent.FileFailed(it)) }
        }
    }

    /** 받은 데이터를 지우고 새 항목처럼 되돌린다. */
    private suspend fun discard(id: Long) {
        val item = mutableState.value.item(id) ?: return
        if (item.isUnresolvedFolder || item.state == ItemState.EXTRACTING) return
        // 정리하는 동안 다시 시작되지 않게 멈춘 상태로 둔다.
        updateItem(id) { it.copy(state = ItemState.PAUSED) }
        downloads[id]?.job?.run { cancel(); join() }
        val path = mutableState.value.item(id)?.file
        if (path != null) withContext(Dispatchers.IO) { File(path + PART_SUFFIX).delete() }
        if (saved.remove(id) != null) persistProgress()
        val running = mutableState.value.running
        updateItem(id) {
            it.queued().copy(
                downloaded = 0,
                file = null,
                failures = 0,
                forced = it.forced || !running,
                completedAt = null,
                extraction = ExtractResult.NONE,
            )
        }
    }

    // ---- 압축 해제 ----

    /** 분할 압축이면 모든 조각이 모였을 때 한 번만 푼다. */
    private fun extractIfReady(id: Long, requested: Boolean = false) {
        val pack = mutableState.value.packageOf(id) ?: return
        val file = pack.items.first { it.id == id }.file?.let(::File) ?: return
        val archive = ArchiveName.of(file.name) ?: return
        val volumes = pack.items.mapNotNull { item ->
            val name = (item.file ?: item.name)?.let { File(it).name } ?: return@mapNotNull null
            val volume = ArchiveName.of(name)?.takeIf { it.key == archive.key } ?: return@mapNotNull null
            if (item.file != null && File(item.file).parentFile != file.parentFile) null else volume.volume to item
        }.sortedBy { it.first }
        if (volumes.any { (_, item) -> item.state != ItemState.COMPLETED }) {
            if (requested) log.warn("분할 압축의 나머지 파일이 아직 완료되지 않음: ${file.name}")
            return
        }
        val first = volumes.firstOrNull()?.second ?: return
        if (first.id in extractions || (!requested && first.extraction == ExtractResult.DONE)) return
        launchExtraction(first)
    }

    private fun launchExtraction(item: DownloadItem) {
        val archive = File(item.file ?: return)
        val active = ActiveExtraction()
        extractions[item.id] = active
        updateItem(item.id) { it.copy(state = ItemState.EXTRACTING, extraction = ExtractResult.NONE) }
        activity.trySend(Unit)
        // UNDISPATCHED로 시작해야 곧바로 취소되더라도 finally가 실행된다.
        active.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var result = ExtractResult.NONE
            try {
                extraction.withLock { result = runExtraction(item.id, archive, active) }
            } finally {
                extractions.remove(item.id)
                updateItem(item.id) { it.copy(state = ItemState.COMPLETED, extraction = result) }
                wake()
            }
        }
    }

    private suspend fun runExtraction(id: Long, archive: File, active: ActiveExtraction): ExtractResult {
        val password = mutableState.value.packageOf(id)?.password.orEmpty()
        val job = currentCoroutineContext().job
        val parent = archive.parentFile ?: return ExtractResult.FAILED
        val name = FileNames.unique(FileNames.sanitize(ArchiveName.titleOf(archive.name))) { File(parent, it).exists() }
        val destination = File(parent, name)
        log.info("압축 해제: ${archive.name}")
        val files = try {
            withContext(Dispatchers.IO) {
                extractor.extract(archive, destination, password) { fraction ->
                    active.fraction = fraction
                    job.isActive
                }
            }
        } catch (e: ExtractException) {
            log.error("압축 해제 실패: ${archive.name} (${e.result}: ${e.message})")
            return e.result
        } ?: return ExtractResult.NONE
        log.info("압축 해제 완료: ${archive.name} (파일 ${files.size}개)")
        mutableState.value.item(id)?.let { item ->
            mutableEvents.tryEmit(QueueEvent.Extracted(item, destination.path, files.map { it.path }))
        }
        if (settings.value.deleteArchives) deleteVolumes(id, archive)
        return ExtractResult.DONE
    }

    private suspend fun deleteVolumes(id: Long, archive: File) {
        val key = ArchiveName.of(archive.name)?.key ?: return
        val volumes = mutableState.value.packageOf(id)?.items.orEmpty().mapNotNull { it.file?.let(::File) }
            .filter { it.parentFile == archive.parentFile && ArchiveName.of(it.name)?.key == key }
        withContext(Dispatchers.IO) { volumes.forEach { it.delete() } }
    }

    // ---- 진행률과 저장 ----

    private suspend fun trackProgress() {
        var sinceSave = Duration.ZERO
        while (true) {
            if (downloads.isEmpty() && extractions.isEmpty()) {
                mutableProgress.value = QueueProgress()
                activity.receive()
            }
            mutableProgress.value = measure()
            delay(progressInterval)
            sinceSave += progressInterval
            if (sinceSave >= SAVE_PROGRESS_EVERY) {
                sinceSave = Duration.ZERO
                checkpoint()
            }
        }
    }

    private fun measure(): QueueProgress {
        val items = HashMap<Long, ItemProgress>()
        for (active in downloads.values) {
            val transfer = active.transfer
            items[active.id] = ItemProgress(
                downloaded = transfer?.segments?.downloaded ?: mutableState.value.item(active.id)?.downloaded ?: 0,
                speed = if (transfer != null && active.transferring) active.speed.sample(transfer.received.get()) else 0,
                connections = transfer?.openConnections?.get() ?: 0,
                fraction = active.checked,
            )
        }
        for ((id, active) in extractions) {
            items[id] = ItemProgress(downloaded = mutableState.value.item(id)?.size ?: 0, fraction = active.fraction)
        }
        return QueueProgress(items)
    }

    private suspend fun checkpoint() {
        val transfers = downloads.values.mapNotNull { active -> active.transfer?.let { active.id to it } }
        val states = withContext(Dispatchers.IO) { transfers.map { (id, transfer) -> id to transfer.checkpoint() } }
        // 기다리는 사이 끝났거나 버려진 다운로드의 기록을 되살리지 않는다.
        for ((id, segments) in states) if (id in downloads) saved[id] = segments
        persistProgress()
    }

    private suspend fun saveChanges() {
        state.distinctUntilChangedBy { snapshot(it) }.collect {
            // 목록이 크면 파일도 커지므로 그만큼 뜸하게 써서 저장 장치를 아낀다.
            val pause = SAVE_DELAY + (lastQueueBytes / WRITE_BUDGET_BYTES_PER_SECOND).seconds
            delay(pause)
            persistQueue()
        }
    }

    private var lastQueueBytes = 0L

    private fun snapshot(state: QueueState) = QueueSnapshot(state.packages, state.running, nextId)

    private suspend fun persistQueue() = queueWrite.withLock {
        val snapshot = snapshot(mutableState.value)
        withContext(Dispatchers.IO) { save("목록") { lastQueueBytes = queueFile.write(snapshot) } }
    }

    private suspend fun persistProgress() = progressWrite.withLock {
        val snapshot = HashMap(saved)
        withContext(Dispatchers.IO) { save("진행 상태") { progressFile.write(snapshot) } }
    }

    private fun save(what: String, write: () -> Unit) {
        try {
            write()
        } catch (e: IOException) {
            log.error("$what 저장 실패", e)
        }
    }

    // ---- 도우미 ----

    private fun updateItem(id: Long, change: (DownloadItem) -> DownloadItem) = updateItems(setOf(id), change)

    private fun updateItems(ids: Set<Long>, change: (DownloadItem) -> DownloadItem) {
        mutableState.value = mutableState.value.mapItems { if (it.id in ids) change(it) else it }
    }

    private fun DownloadItem.queued() = copy(state = ItemState.QUEUED, error = null)

    private fun pendingIdentities(): HashSet<String> =
        mutableState.value.items.filter { !it.isFinished }.mapTo(HashSet()) { it.link.identity }

    private fun baseDirectory(): String = settings.value.downloadDirectory.ifBlank { defaultDirectory().path }

    private fun deleteEmptyFolders(from: File?, base: File) {
        var folder = from
        // delete()는 빈 폴더만 지우므로 사용자가 따로 넣어 둔 파일은 안전하다.
        while (folder != null && folder != base && folder.path.startsWith(base.path + "/") && folder.delete()) {
            folder = folder.parentFile
        }
    }

    private fun <T> List<T>.moved(to: MoveTo, which: (T) -> Boolean): List<T> {
        val from = indexOfFirst(which)
        if (from < 0) return this
        val target = when (to) {
            MoveTo.TOP -> 0
            MoveTo.UP -> from - 1
            MoveTo.DOWN -> from + 1
            MoveTo.BOTTOM -> lastIndex
        }.coerceIn(0, lastIndex)
        return toMutableList().apply { add(target, removeAt(from)) }
    }

    /** 최근 몇 번의 측정값으로 부드러운 속도를 구한다. */
    private class SpeedMeter {
        private val samples = ArrayDeque<Pair<Long, Long>>()

        fun sample(bytes: Long): Long {
            val now = System.nanoTime()
            samples.addLast(now to bytes)
            if (samples.size > WINDOW) samples.removeFirst()
            val (time, first) = samples.first()
            val elapsed = (now - time) / 1e9
            return if (elapsed <= 0) 0 else ((bytes - first) / elapsed).toLong()
        }

        private companion object {
            const val WINDOW = 6
        }
    }

    private companion object {
        const val MAX_LOOKUPS = 4
        const val MAX_AUTO_RETRIES = 12
        const val MIN_WAIT_MILLIS = 50L
        const val MEGABYTE = 1_048_576L
        const val DEFAULT_QUOTA_SECONDS = 600L
        const val MAX_QUOTA_SECONDS = 24 * 3600L
        const val SAVE_AT_ONCE_BYTES = 32 * MEGABYTE
        const val WRITE_BUDGET_BYTES_PER_SECOND = 100_000L
        val SAVE_DELAY = 500.milliseconds
        val SAVE_PROGRESS_EVERY = 5.seconds
    }
}
