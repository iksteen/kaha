package org.thegraveyard.kaha.ui

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.thegraveyard.kaha.play.PlayerService
import org.thegraveyard.kaha.play.Request

data class Now(
    val item: MediaItem? = null,
    val index: Int = 0,
    val queue: List<MediaItem> = emptyList(),
    val playing: Boolean = false,
    /** Meant to be playing, and waiting for sound. */
    val waiting: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
)

/** The screens' hold on the player, which lives in its own service. */
class Remote(private val context: Context) {
    private val _now = MutableStateFlow(Now())
    val now: StateFlow<Now> = _now
    private var connecting: ListenableFuture<MediaController>? = null
    private var player: MediaController? = null

    fun connect() {
        if (connecting != null) return
        val token = SessionToken(context, ComponentName(context, PlayerService::class.java))
        connecting = MediaController.Builder(context, token).buildAsync().also { future ->
            future.addListener({
                val controller = runCatching { future.get() }.getOrNull() ?: return@addListener
                player = controller
                controller.addListener(object : Player.Listener {
                    override fun onEvents(p: Player, events: Player.Events) = look(p, events.contains(Player.EVENT_TIMELINE_CHANGED))
                })
                look(controller, true)
                waiting.forEach { it() }
                waiting.clear()
            }, ContextCompat.getMainExecutor(context))
        }
    }

    private val waiting = mutableListOf<Remote.() -> Unit>()

    /** Now, or as soon as the service has answered. */
    fun whenReady(act: Remote.() -> Unit) {
        if (player != null) act() else waiting += act
    }

    fun disconnect() {
        connecting?.let(MediaController::releaseFuture)
        connecting = null
        player = null
    }

    private fun look(p: Player, queueChanged: Boolean) {
        // Between asking and the service's answer the queue is a bare request.
        val queue = if (queueChanged) (0 until p.mediaItemCount).map(p::getMediaItemAt) else _now.value.queue
        if (queue.isNotEmpty() && queue.all { it.mediaMetadata.title == null }) return
        _now.value = Now(
            p.currentMediaItem, p.currentMediaItemIndex, queue, p.isPlaying,
            p.playWhenReady && p.playbackState == Player.STATE_BUFFERING, p.shuffleModeEnabled, p.repeatMode,
        )
    }

    val position: Long get() = player?.currentPosition ?: 0
    val duration: Long get() = player?.duration?.takeIf { it != C.TIME_UNSET } ?: _now.value.item?.mediaMetadata?.durationMs ?: 0

    private fun ask(request: Request) = MediaItem.Builder().setMediaId(request.id).build()

    fun play(request: Request) = player?.run {
        setMediaItem(ask(request))
        prepare()
        play()
    }

    fun next(request: Request) = player?.run { addMediaItem(if (mediaItemCount == 0) 0 else currentMediaItemIndex + 1, ask(request)) }
    fun enqueue(request: Request) = player?.run { addMediaItem(ask(request)) }

    fun toggle() = player?.run { if (isPlaying || (playWhenReady && playbackState == Player.STATE_BUFFERING)) pause() else start() }
    fun skipNext() = player?.run { seekToNextMediaItem(); if (playbackState == Player.STATE_IDLE) prepare() }
    fun skipBack() = player?.run { seekToPrevious(); if (playbackState == Player.STATE_IDLE) prepare() }
    fun seek(ms: Long) = player?.seekTo(ms)
    fun jump(index: Int) = player?.run { seekToDefaultPosition(index); start() }
    fun remove(index: Int) = player?.removeMediaItem(index)
    fun move(from: Int, to: Int) = player?.moveMediaItem(from, to)
    fun clear() = player?.clearMediaItems()
    fun shuffle() = player?.run { shuffleModeEnabled = !shuffleModeEnabled }
    fun repeat() = player?.run {
        repeatMode = when (repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun Player.start() {
        if (playbackState == Player.STATE_IDLE) prepare()
        if (playbackState == Player.STATE_ENDED) seekToDefaultPosition(currentMediaItemIndex)
        play()
    }
}
