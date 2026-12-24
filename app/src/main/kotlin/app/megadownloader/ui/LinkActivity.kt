package app.megadownloader.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * 다른 앱에서 공유했거나 눌러서 연 링크를 메인 화면에 넘긴다.
 *
 * 메인 화면이 직접 받으면 링크를 보낸 앱의 작업 안에서 하나 더 열리거나, 그것을 막으려다 앱 아이콘을 누를 때마다
 * 보고 있던 재생 화면이 닫힌다.
 */
class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        startActivity(MainActivity.intent(this, text?.toString()))
        finish()
    }
}
