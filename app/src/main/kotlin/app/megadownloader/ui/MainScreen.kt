package app.megadownloader.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import app.megadownloader.ui.add.AddScreen
import app.megadownloader.ui.home.HomeScreen
import app.megadownloader.ui.library.LibraryScreen
import app.megadownloader.ui.settings.SettingsScreen
import kotlinx.coroutines.launch

@Composable
fun MainScreen(model: MainViewModel) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model) {
        model.effects.collect { effect ->
            when (effect) {
                is Effect.Launch -> try {
                    context.startActivity(effect.intent)
                } catch (_: ActivityNotFoundException) {
                    model.show(effect.failure)
                }
                is Effect.Message -> launch {
                    // 밀린 알림이 차례를 기다리면 이미 지난 이야기를 하게 된다.
                    snackbar.currentSnackbarData?.dismiss()
                    // 누를 것이 있거나 읽을 것이 많으면 더 오래 보여 준다.
                    val brief = effect.action == null && effect.text.length <= BRIEF_TEXT
                    val duration = if (brief) SnackbarDuration.Short else SnackbarDuration.Long
                    val result = snackbar.showSnackbar(effect.text, effect.action, withDismissAction = effect.action != null, duration = duration)
                    if (result == SnackbarResult.ActionPerformed) effect.onAction()
                }
            }
        }
    }
    BackHandler(enabled = model.canGoBack, onBack = model::back)

    val saved = rememberSaveableStateHolder()
    // 닫은 화면은 잊는다. 그래야 다시 열었을 때 지난번에 내려놓은 자리가 아니라 맨 위에서 시작한다.
    LaunchedEffect(model.screen) { Screen.entries.filterNot(model::isOpen).forEach(saved::removeState) }
    Surface {
        AnimatedContent(model.screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { screen ->
            saved.SaveableStateProvider(screen) {
                when (screen) {
                    Screen.DOWNLOADS -> HomeScreen(model, snackbar)
                    Screen.ADD -> AddScreen(model, snackbar)
                    Screen.LIBRARY -> LibraryScreen(model, snackbar)
                    Screen.TOOLS -> ToolsScreen(model, snackbar)
                    Screen.SETTINGS -> SettingsScreen(model, snackbar)
                    Screen.LOG -> LogScreen(model, snackbar)
                    Screen.ABOUT -> AboutScreen(model)
                }
            }
        }
    }
}

/** 짧게 보여 줘도 다 읽을 수 있는 글자 수. */
private const val BRIEF_TEXT = 60
