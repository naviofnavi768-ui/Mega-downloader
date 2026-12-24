package app.megadownloader.service

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.megadownloader.container
import app.megadownloader.core.queue.ItemState
import app.megadownloader.core.queue.QueueState
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 할 일이 있는 동안 앱이 뒤로 가도 멈추지 않게 붙들고, 진행 상황을 알림으로 보여 준다.
 * 다운로드 자체는 [app.megadownloader.core.queue.DownloadQueue]가 한다.
 */
class DownloadService : LifecycleService() {
    private var lastStartId = 0
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiLock: WifiManager.WifiLock

    override fun onCreate() {
        super.onCreate()
        createLocks()
        // 시스템이 앱을 죽였다가 서비스만 되살린 경우에는 하던 일을 이어서 한다. 화면이 먼저 열었다면 아무 일도 하지 않는다.
        container.queue.open(autoStart = true)
        val queue = container.queue
        val servers = container.servers
        lifecycleScope.launch {
            combine(queue.state, queue.progress, servers.streaming, servers.web) { _, _, _, _ -> progress() }
                .distinctUntilChanged()
                .conflate()
                .collect { progress ->
                    Notifications.show(this@DownloadService, Notifications.PROGRESS_ID, Notifications.build(this@DownloadService, progress))
                    delay(UPDATE_INTERVAL)
                }
        }
        lifecycleScope.launch {
            queue.state.map { it.needsAwake }.distinctUntilChanged().collect(::keepAwake)
        }
        lifecycleScope.launch {
            queue.state.map { it.wakeAt }.distinctUntilChanged().collect(::scheduleWake)
        }
        lifecycleScope.launch {
            container.hasWork.collectLatest { hasWork ->
                if (hasWork) return@collectLatest
                delay(LINGER)
                stopSelf(lastStartId)
            }
        }
    }

    @SuppressLint("InlinedApi") // 종류를 모르는 옛 버전에서는 ServiceCompat이 빼고 부른다.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        Notifications.hideStopped(this)
        return try {
            ServiceCompat.startForeground(
                this,
                Notifications.PROGRESS_ID,
                Notifications.build(this, progress()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            START_STICKY
        } catch (e: IllegalStateException) {
            // Android 12부터는 화면이 없을 때 포그라운드 서비스를 시작하지 못할 수 있다.
            container.log.warn("백그라운드에서 이어받을 수 없음: ${e.message}")
            Notifications.showStopped(this, container.queue.state.value.items.count { it.isLeft })
            stopSelf()
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        keepAwake(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        val state = container.queue.state.value
        val remaining = state.items.count { it.isLeft }
        if (!state.running && remaining > 0 && !container.isScreenVisible) Notifications.showStopped(this, remaining)
        super.onDestroy()
    }

    private fun progress(): Notifications.Progress = with(container) {
        Notifications.progress(
            this@DownloadService,
            queue.state.value,
            queue.progress.value,
            servers.streaming.value,
            servers.web.value,
            servers::webAddress,
        )
    }

    @Suppress("DEPRECATION")
    private fun createLocks() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MegaDownloader:download").apply { setReferenceCounted(false) }
        // 화면이 꺼졌을 때 Wi-Fi 속도가 떨어지는 것을 막는다. 새 기기에서는 효과가 없지만 해가 되지도 않는다.
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MegaDownloader:download").apply { setReferenceCounted(false) }
    }

    /** 큰 파일은 몇 시간씩 걸리므로 시간 제한을 두지 않는다. 할 일이 없어지면 바로 놓는다. */
    @SuppressLint("WakelockTimeout")
    private fun keepAwake(awake: Boolean) {
        if (awake) {
            wakeLock.acquire()
            wifiLock.acquire()
        } else {
            wakeLock.release()
            wifiLock.release()
        }
    }

    /** 기기가 잠들면 앱 안의 타이머도 멈추므로, 다시 시도할 시각에 시스템이 깨우게 한다. */
    private fun scheduleWake(at: Long?) {
        val alarms = getSystemService(AlarmManager::class.java)
        val intent = CommandReceiver.pendingIntent(this, CommandReceiver.WAKE)
        if (at == null) alarms.cancel(intent) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    }

    companion object {
        private val UPDATE_INTERVAL = 1.seconds

        /** 다음 할 일이 곧바로 이어질 때 알림이 깜빡이지 않게 한다. */
        private val LINGER = 2.seconds

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
            } catch (e: IllegalStateException) {
                context.container.log.warn("서비스를 시작할 수 없음: ${e.message}")
            }
        }
    }
}

/** 지금 당장 할 일이 있어 기기가 잠들면 안 되는지. 한도나 재시도 시각, 네트워크를 기다릴 때는 잠들어도 된다. */
private val QueueState.needsAwake: Boolean
    get() = isBusy || (!waitingForNetwork && quotaUntil == null && items.any { it.state == ItemState.QUEUED && (running || it.forced) })
