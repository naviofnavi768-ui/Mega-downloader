package app.megadownloader.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.container
import app.megadownloader.service.Notifications
import app.megadownloader.ui.theme.AppTheme
import app.megadownloader.ui.theme.MatchSystemBars

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels { MainViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 앱을 처음 연 방법에 따라, 앱 아이콘을 눌렀을 때 보던 화면 위에 하나 더 열릴 수 있다. 그러면 보던 화면을 드러낸다.
        if (savedInstanceState == null && !isTaskRoot && !intent.hasExtra(Intent.EXTRA_TEXT)) return finish()
        container.queue.open(container.settings.value.startOnLaunch)
        if (savedInstanceState == null) receive(intent)
        setContent {
            val settings by container.settings.collectAsStateWithLifecycle()
            AppTheme(settings.theme, settings.dynamicColor) {
                MatchSystemBars()
                MainScreen(model)
            }
        }
        // Android 9 전에는 창이 열리면 시스템이 첫 입력칸에 커서를 놓아 키보드가 화면을 가린다. 그 커서를 입력칸 바깥에서 받는다.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            val content = findViewById<View>(android.R.id.content)
            content.isFocusableInTouchMode = true
            content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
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

    /** [LinkActivity]가 넘긴 링크를 받는다. */
    private fun receive(intent: Intent) {
        // 최근 앱 목록에서 다시 열면 예전에 받은 링크가 그대로 다시 온다.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (!text.isNullOrBlank()) model.addText(text)
    }

    companion object {
        /**
         * 앱 아이콘을 누른 것과 같은 방식으로 앱을 연다. 이미 열려 있으면 보던 화면이 그대로 나온다.
         * 추가할 [text]가 있으면 메인 화면까지 돌아간다.
         */
        fun intent(context: Context, text: String? = null): Intent {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (text == null) return intent
            return intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(Intent.EXTRA_TEXT, text)
        }
    }
}
