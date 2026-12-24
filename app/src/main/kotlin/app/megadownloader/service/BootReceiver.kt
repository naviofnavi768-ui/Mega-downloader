package app.megadownloader.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.megadownloader.container
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 기기를 다시 켰거나 앱을 새 버전으로 바꿨을 때 하던 일을 이어서 한다. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // 컨테이너를 만들면 웹 원격 제어도 설정에 따라 다시 켜진다.
        val container = context.container
        val settings = container.settings.value
        // 열기만 해도 "멈춤"으로 저장되므로, 이어받지 않기로 했으면 앱을 직접 열 때까지 그대로 둔다.
        if (!settings.resumeAfterBoot && !settings.web.enabled) return
        container.queue.open(autoStart = settings.resumeAfterBoot)
        // 이 함수가 끝나자마자 프로세스가 정리되지 않도록 서비스가 뜰 시간을 준다.
        val broadcast = goAsync()
        container.scope.launch {
            delay(5.seconds)
            broadcast.finish()
        }
    }
}
