package app.megadownloader

import android.content.Context
import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.MegaApi
import app.megadownloader.core.download.FileDownloader
import app.megadownloader.core.library.Library
import app.megadownloader.core.link.ContainerClient
import app.megadownloader.core.link.LinkResolver
import app.megadownloader.core.queue.DownloadQueue
import app.megadownloader.core.queue.QueueEvent
import app.megadownloader.core.settings.SettingsStore
import app.megadownloader.core.util.EventLog
import app.megadownloader.platform.NetworkMonitor
import app.megadownloader.platform.Servers
import app.megadownloader.platform.Storage
import app.megadownloader.service.DownloadService
import app.megadownloader.service.Notifications
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 앱 전체가 함께 쓰는 객체들. 화면이나 서비스가 없어져도 프로세스가 살아 있는 동안 유지된다. */
class Container(context: Context, endpoint: String = BuildConfig.MEGA_ENDPOINT) {
    private val app = context.applicationContext
    private val files = app.filesDir

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val log = EventLog(File(files, "log.tsv"))
    val settingsStore = SettingsStore(File(files, "settings.json"))
    val settings get() = settingsStore.settings
    val storage = Storage(app)

    private val http = HttpClients(settings.value.proxy)
    val api = MegaApi(
        client = http::client,
        endpoint = endpoint,
        requireHttps = endpoint.startsWith("https:"),
    )
    val containers = ContainerClient(http::client)
    val resolver = LinkResolver(containers) { settings.value.elcAccounts }
    val library = Library(File(files, "library.json"))

    val queue = DownloadQueue(
        parentScope = scope,
        api = api,
        downloader = FileDownloader(http::client),
        settings = settings,
        connectivity = NetworkMonitor(app).connectivity,
        stateDirectory = File(files, "queue"),
        defaultDirectory = storage::defaultDirectory,
        log = log,
    )
    val servers = Servers(scope, api, http::client, settings, queue, resolver, log)

    /** 화면이 없어도 계속해야 할 일이 있는지. 있는 동안 [DownloadService]가 떠 있다. */
    val hasWork: Flow<Boolean> = combine(queue.state, servers.streaming, servers.web) { state, streaming, web ->
        state.isBusy || state.hasPending || streaming || web is Servers.WebStatus.On
    }.distinctUntilChanged()

    /** 화면을 보고 있으면 끝났다는 알림을 따로 띄우지 않는다. */
    @Volatile
    var isScreenVisible = false

    init {
        recordCrashes()
        scope.launch { settings.map { it.proxy }.distinctUntilChanged().collect(http::configure) }
        scope.launch { queue.events.collect(::onEvent) }
        scope.launch { hasWork.collect { if (it) DownloadService.start(app) } }
    }

    private fun onEvent(event: QueueEvent) {
        when (event) {
            is QueueEvent.FileCompleted -> storage.scan(listOf(event.path))
            is QueueEvent.Extracted -> storage.scan(event.files)
            is QueueEvent.AllDone ->
                if (settings.value.notifyOnComplete && !isScreenVisible) Notifications.showFinished(app, event)
            is QueueEvent.FileFailed, is QueueEvent.QuotaExceeded -> Unit
        }
    }

    private fun recordCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            log.fatal("앱이 예기치 않게 종료됨 (${BuildConfig.VERSION_NAME}, ${thread.name})", error)
            previous?.uncaughtException(thread, error)
        }
    }
}
