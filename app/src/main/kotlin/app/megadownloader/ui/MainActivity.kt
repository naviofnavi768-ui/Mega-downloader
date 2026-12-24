package app.megadownloader.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.container
import app.megadownloader.service.Notifications
import app.megadownloader.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels { MainViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container.queue.open(container.settings.value.startOnLaunch)
        if (savedInstanceState == null) receive(intent)
        setContent {
            val settings by container.settings.collectAsStateWithLifecycle()
            AppTheme(settings.theme, settings.dynamicColor) { MainScreen(model) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onStart() {
        super.onStart()
        container.isScreenVisible = true
        Notifications.hideStopped(this)
        Notifications.hideFinished(this)
    }

    override fun onStop() {
        container.isScreenVisible = false
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) model.checkClipboard()
    }

    /** 다른 앱에서 공유했거나 눌러서 연 링크를 받는다. */
    private fun receive(intent: Intent) {
        // 최근 앱 목록에서 다시 열면 예전에 받은 링크가 그대로 다시 온다.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        if (!text.isNullOrBlank()) model.addText(text)
    }
}
