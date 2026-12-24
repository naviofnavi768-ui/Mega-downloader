package app.megadownloader.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.megadownloader.R
import app.megadownloader.core.queue.QueueEvent
import app.megadownloader.core.queue.QueueProgress
import app.megadownloader.core.queue.QueueState
import app.megadownloader.core.queue.QueueStatus
import app.megadownloader.platform.Servers
import app.megadownloader.ui.MainActivity
import app.megadownloader.ui.SEPARATOR
import app.megadownloader.ui.moment
import app.megadownloader.ui.pace

object Notifications {
    const val PROGRESS_ID = 1
    private const val STOPPED_ID = 2
    private const val FINISHED_ID = 3
    private const val PROGRESS_CHANNEL = "progress"
    private const val RESULT_CHANNEL = "result"

    /** 진행 알림에 담을 내용. 바뀌지 않았으면 다시 띄우지 않으려고 알림과 따로 만든다. */
    data class Progress(
        val title: String,
        val text: String = "",
        /** null이면 막대를 그리지 않고, 음수면 얼마나 걸릴지 모르는 막대를 그린다. */
        val percent: Int? = null,
        /** 단추 하나. [CommandReceiver]의 동작 이름. */
        val action: String? = null,
    )

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(PROGRESS_CHANNEL, context.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) },
                NotificationChannel(RESULT_CHANNEL, context.getString(R.string.channel_result), NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    fun areAllowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun progress(
        context: Context,
        state: QueueState,
        progress: QueueProgress,
        streaming: Boolean,
        web: Servers.WebStatus,
        webAddress: () -> String?,
    ): Progress = with(context) {
        when (val status = QueueStatus.of(state, progress)) {
            is QueueStatus.Downloading -> Progress(
                title = status.active.singleOrNull()?.displayName
                    ?: resources.getQuantityString(R.plurals.notification_downloading, status.active.size, status.active.size),
                text = listOfNotNull(
                    pace(status.totals, status.secondsLeft).ifEmpty { null },
                    status.waiting.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.waiting_count, it, it) },
                ).joinToString(SEPARATOR),
                percent = status.totals.fraction?.let { (it * 100).toInt() } ?: -1,
                action = CommandReceiver.PAUSE,
            )
            is QueueStatus.Checking ->
                Progress(getString(R.string.state_checking), status.item.displayName, (status.fraction * 100).toInt(), CommandReceiver.PAUSE)
            is QueueStatus.Extracting ->
                Progress(getString(R.string.state_extracting), status.item.displayName, (status.fraction * 100).toInt())
            QueueStatus.Preparing -> Progress(getString(R.string.status_preparing), percent = -1, action = CommandReceiver.PAUSE)
            QueueStatus.WaitingForNetwork ->
                Progress(getString(R.string.status_network), getString(R.string.status_network_detail), action = CommandReceiver.PAUSE)
            is QueueStatus.QuotaExceeded ->
                Progress(getString(R.string.status_quota), getString(R.string.retry_at, moment(status.until)), action = CommandReceiver.PAUSE)
            is QueueStatus.WaitingToRetry ->
                Progress(getString(R.string.status_retry), getString(R.string.retry_at, moment(status.at)), action = CommandReceiver.PAUSE)
            is QueueStatus.Stopped, QueueStatus.Idle -> when {
                streaming -> Progress(
                    getString(R.string.status_streaming),
                    getString(R.string.status_streaming_detail),
                    action = CommandReceiver.STOP_STREAM,
                )
                web is Servers.WebStatus.On ->
                    Progress(getString(R.string.status_web), webAddress().orEmpty(), action = CommandReceiver.STOP_WEB)
                else -> Progress(getString(R.string.app_name))
            }
        }
    }

    fun build(context: Context, progress: Progress): Notification = builder(context, PROGRESS_CHANNEL)
        .setContentTitle(progress.title)
        .setContentText(progress.text)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .apply {
            if (progress.percent != null) setProgress(100, progress.percent.coerceAtLeast(0), progress.percent < 0)
            if (progress.action != null) addAction(context, progress.action)
        }
        .build()

    /** 멈춘 뒤에도 앱을 열지 않고 이어받을 수 있게 한다. 밀어서 치울 수 있다. */
    fun showStopped(context: Context, remaining: Int) = show(
        context,
        STOPPED_ID,
        builder(context, PROGRESS_CHANNEL)
            .setContentTitle(context.getString(R.string.status_stopped))
            .setContentText(context.resources.getQuantityString(R.plurals.remaining_count, remaining, remaining))
            .addAction(context, CommandReceiver.START),
    )

    fun hideStopped(context: Context) = NotificationManagerCompat.from(context).cancel(STOPPED_ID)

    fun showFinished(context: Context, event: QueueEvent.AllDone) = with(context.resources) {
        val parts = listOfNotNull(
            event.completed.takeIf { it > 0 }?.let { getQuantityString(R.plurals.finished_count, it, it) },
            event.failed.takeIf { it > 0 }?.let { getQuantityString(R.plurals.failed_count, it, it) },
        )
        show(
            context,
            FINISHED_ID,
            builder(context, RESULT_CHANNEL)
                .setContentTitle(getString(if (event.completed > 0) R.string.finished_title else R.string.finished_failed_title))
                .setContentText(parts.joinToString(SEPARATOR))
                .setCategory(NotificationCompat.CATEGORY_STATUS),
        )
    }

    fun hideFinished(context: Context) = NotificationManagerCompat.from(context).cancel(FINISHED_ID)

    @SuppressLint("MissingPermission")
    fun show(context: Context, id: Int, notification: Notification) {
        if (areAllowed(context)) NotificationManagerCompat.from(context).notify(id, notification)
    }

    private fun show(context: Context, id: Int, builder: NotificationCompat.Builder) =
        show(context, id, builder.setAutoCancel(true).build())

    private fun builder(context: Context, channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(context.getColor(R.color.brand))
        .setContentIntent(
            PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )

    private fun NotificationCompat.Builder.addAction(context: Context, action: String): NotificationCompat.Builder {
        val (icon, label) = when (action) {
            CommandReceiver.PAUSE -> R.drawable.ic_pause to R.string.action_pause
            CommandReceiver.START -> R.drawable.ic_play_arrow to R.string.action_resume
            CommandReceiver.STOP_STREAM -> R.drawable.ic_close to R.string.action_stop
            else -> R.drawable.ic_close to R.string.action_turn_off
        }
        return addAction(icon, context.getString(label), CommandReceiver.pendingIntent(context, action))
    }
}
