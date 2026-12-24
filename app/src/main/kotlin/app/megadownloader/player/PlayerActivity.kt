package app.megadownloader.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.media3.ui.R as MediaR
import app.megadownloader.R
import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.server.MimeTypes
import app.megadownloader.core.settings.ThemeMode
import app.megadownloader.ui.ActionIcon
import app.megadownloader.ui.theme.AppTheme

/** 다 받지 않고도 동영상과 음악을 재생한다. */
class PlayerActivity : ComponentActivity() {
    private val model: PlayerModel by viewModels { PlayerModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val style = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(style, style)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val link = intent.getStringExtra(LINK)
        if (link == null) return finish()
        model.open(link)
        setContent { AppTheme(ThemeMode.DARK) { PlayerScreen(model, ::showBars, ::finish) } }
    }

    override fun onStop() {
        // 화면이 가려지면 소리만 계속 나지 않게 멈춘다. 돌아오면 그 자리에서 이어 볼 수 있다.
        if (!isChangingConfigurations) model.player.pause()
        super.onStop()
    }

    private fun showBars(visible: Boolean) {
        val bars = WindowInsetsCompat.Type.systemBars()
        with(WindowCompat.getInsetsController(window, window.decorView)) {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) show(bars) else hide(bars)
        }
    }

    companion object {
        private const val LINK = "link"

        fun intent(context: Context, link: MegaLink): Intent = Intent(context, PlayerActivity::class.java).putExtra(LINK, link.toUrl())
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerScreen(model: PlayerModel, showBars: (Boolean) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val state = model.state
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(controls) { showBars(controls) }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val margins = edges()

    fun openElsewhere(address: String, name: String) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(address.toUri(), MimeTypes.of(name))
        try {
            context.startActivity(Intent.createChooser(intent, null))
            model.handOver()
        } catch (_: ActivityNotFoundException) {
            // 고르는 창 자체가 "열 수 있는 앱이 없다"고 알려 준다.
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    player = model.player
                    setShowSubtitleButton(true)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { controls = it == View.VISIBLE })
                    // 위쪽 막대, 시스템 바와 함께 한 번에 나타나고 사라지게 한다. 움직이면 그 사이에 시스템 단추와 겹친다.
                    setControllerAnimationEnabled(false)
                    // 화면 전체를 이미 어둡게 하므로, 가장자리를 비운 아래 막대만 더 어두우면 얼룩처럼 보인다.
                    findViewById<View>(MediaR.id.exo_bottom_bar).background = null
                }
            },
            modifier = Modifier.fillMaxSize().testTag("player"),
            update = { view ->
                // 한쪽만 비우면 재생 단추가 화면 가운데에서 벗어난다.
                val side = maxOf(margins.calculateLeftPadding(direction), margins.calculateRightPadding(direction))
                val controller = view.findViewById<ViewGroup>(MediaR.id.exo_controller)
                with(density) {
                    val bottom = margins.calculateBottomPadding().roundToPx()
                    controller.setPadding(side.roundToPx(), bottom, side.roundToPx(), bottom)
                }
                // 단추 뒤의 어두운 바탕은 비워 둔 가장자리까지 덮는다.
                controller.clipToPadding = false
            },
            onRelease = { it.player = null },
        )
        when (state) {
            is PlayerState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is PlayerState.Failed -> Failure(state, model, Modifier.align(Alignment.Center), ::openElsewhere)
            is PlayerState.Ready -> Unit
        }
        if (controls || state !is PlayerState.Ready) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(
                    start = margins.calculateStartPadding(direction) + 4.dp,
                    top = margins.calculateTopPadding(),
                    end = margins.calculateEndPadding(direction) + 4.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(color = Color.Transparent, contentColor = Color.White) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ActionIcon(R.drawable.ic_arrow_back, stringResource(R.string.action_back), onClick = onClose)
                        Text(
                            (state as? PlayerState.Ready)?.name.orEmpty(),
                            Modifier.weight(1f).padding(horizontal = 8.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state is PlayerState.Ready) {
                            ActionIcon(R.drawable.ic_open_in_new, stringResource(R.string.action_open_elsewhere)) {
                                openElsewhere(state.address, state.name)
                            }
                            state.lanAddress?.let { address ->
                                ActionIcon(R.drawable.ic_cast, stringResource(R.string.action_share_address)) {
                                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address)
                                    context.startActivity(Intent.createChooser(intent, null))
                                    model.handOver()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 시스템 바와 카메라 구멍이 차지하는 가장자리. 단추가 나타날 때마다 자리가 바뀌지 않도록, 바가 숨어 있을 때도 같은 크기다. */
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun edges(): PaddingValues {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bars = with(WindowInsets.systemBarsIgnoringVisibility) {
        WindowInsets(getLeft(density, direction), getTop(density), getRight(density, direction), getBottom(density))
    }
    // 옛 버전은 숨어 있는 바의 크기를 0으로 알려 주므로, 보였을 때의 크기를 기억해 둔다.
    var known by remember { mutableStateOf(bars) }
    val shown = if (bars == WindowInsets(0)) known else bars
    SideEffect { known = shown }
    return shown.union(WindowInsets.displayCutout).asPaddingValues()
}

@Composable
private fun Failure(state: PlayerState.Failed, model: PlayerModel, modifier: Modifier, openElsewhere: (String, String) -> Unit) = Column(
    modifier = modifier.padding(32.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(16.dp),
) {
    Text(state.message, color = Color.White, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    FilledTonalButton(model::retry) { Text(stringResource(R.string.action_retry)) }
    // 기기가 지원하지 않는 형식이라도 다른 재생기는 다룰 수 있다.
    val source = state.source
    if (source != null) {
        FilledTonalButton({ openElsewhere(source.address, source.name) }) { Text(stringResource(R.string.action_open_elsewhere)) }
    }
}
