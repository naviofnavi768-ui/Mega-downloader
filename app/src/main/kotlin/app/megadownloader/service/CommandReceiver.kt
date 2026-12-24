package app.megadownloader.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import app.megadownloader.container
import kotlinx.coroutines.launch

/** 알림의 버튼과 시스템 알람을 받는다. */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = context.container
        val queue = container.queue
        when (intent.action) {
            START -> {
                Notifications.hideStopped(context)
                queue.open(autoStart = true)
                queue.start()
            }
            PAUSE -> queue.pause()
            STOP_STREAM -> container.scope.launch { container.servers.stopStreaming() }
            STOP_WEB -> container.settingsStore.update { it.copy(web = it.web.copy(enabled = false)) }
            WAKE -> {
                // 이 함수가 끝나면 기기가 다시 잠들 수 있으므로, 서비스가 이어받을 때까지 잠깐 붙잡는다.
                context.getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MegaDownloader:wake").acquire(HANDOVER_MILLIS)
                queue.open(autoStart = true)
                queue.wake()
            }
        }
    }

    companion object {
        const val START = "app.megadownloader.START"
        const val PAUSE = "app.megadownloader.PAUSE"
        const val STOP_STREAM = "app.megadownloader.STOP_STREAM"
        const val STOP_WEB = "app.megadownloader.STOP_WEB"
        const val WAKE = "app.megadownloader.WAKE"
        private const val HANDOVER_MILLIS = 10_000L

        fun pendingIntent(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, CommandReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
