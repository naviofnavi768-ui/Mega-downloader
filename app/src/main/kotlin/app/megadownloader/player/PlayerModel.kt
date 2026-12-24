package app.megadownloader.player

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.megadownloader.R
import app.megadownloader.container
import app.megadownloader.core.api.MegaException
import app.megadownloader.core.link.LinkParser
import app.megadownloader.ui.describe
import java.io.IOException
import java.net.URLDecoder
import kotlinx.coroutines.launch

sealed interface PlayerState {
    data object Loading : PlayerState

    /** @param lanAddress 다른 기기에서 재생할 수 있게 했을 때 그 기기에 알려 줄 주소. */
    data class Ready(val name: String, val address: String, val lanAddress: String?) : PlayerState

    /** @param source 주소는 얻었지만 이 앱이 재생하지 못했을 때, 다른 앱에 넘길 수 있는 주소. */
    data class Failed(val message: String, val source: Ready?) : PlayerState
}

/** 재생 상태. 화면을 돌려도 처음부터 다시 받지 않도록 뷰모델이 들고 있다. */
class PlayerModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val servers = application.container.servers
    private var link: String? = null

    val player: ExoPlayer = ExoPlayer.Builder(application)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    var state by mutableStateOf<PlayerState>(PlayerState.Loading)
        private set

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            // 화면이 사라질 때 느린 기기의 디코더가 제때 놓아주지 못한 것이다. 다시 준비하면 그 자리에서 이어진다.
            if (error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT) return player.prepare()
            app.container.log.error("재생할 수 없음: ${error.errorCodeName}")
            val source = state as? PlayerState.Ready
            state = PlayerState.Failed(app.getString(R.string.play_failed), source)
        }
    }

    init {
        servers.viewerOpened()
        player.addListener(listener)
    }

    fun open(link: String) {
        if (this.link == link) return
        this.link = link
        load()
    }

    fun retry() {
        val source = (state as? PlayerState.Failed)?.source
        if (source == null) return load()
        // 주소가 살아 있으면 보던 자리에서 이어 본다.
        state = source
        player.prepare()
        player.play()
    }

    /** 다른 앱이나 기기에서 이어 보기로 했다. */
    fun handOver() {
        servers.addressShared()
        player.pause()
    }

    private fun load() {
        val target = LinkParser.parseOne(link.orEmpty())
        if (target == null) {
            state = PlayerState.Failed(app.getString(R.string.links_not_found), null)
            return
        }
        state = PlayerState.Loading
        viewModelScope.launch {
            state = try {
                val stream = servers.openStream(target)
                val name = URLDecoder.decode(stream.local.substringAfterLast('/'), "UTF-8")
                player.setMediaItem(MediaItem.fromUri(stream.local))
                player.prepare()
                player.play()
                PlayerState.Ready(name, stream.local, stream.lan)
            } catch (e: MegaException) {
                PlayerState.Failed(app.describe(e.code), null)
            } catch (e: IOException) {
                app.container.log.error("재생 서버를 켤 수 없음", e)
                PlayerState.Failed(app.getString(R.string.play_failed), null)
            }
        }
    }

    override fun onCleared() {
        player.removeListener(listener)
        player.release()
        servers.viewerClosed()
        app.container.scope.launch { servers.stopIfUnused() }
    }

    companion object {
        val Factory = viewModelFactory { initializer { PlayerModel(checkNotNull(this[APPLICATION_KEY])) } }
    }
}
