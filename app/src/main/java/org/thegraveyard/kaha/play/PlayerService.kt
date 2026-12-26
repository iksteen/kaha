package org.thegraveyard.kaha.play

import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.Kaha
import org.thegraveyard.kaha.MainActivity
import org.thegraveyard.kaha.R
import org.thegraveyard.kaha.data.Library
import org.thegraveyard.kaha.data.QueueRow
import org.thegraveyard.kaha.play.Items.asAlbum

/** Plays, for the phone's screens, the lock screen, headphones and the car alike. */
class PlayerService : MediaLibraryService() {
    private val app get() = application as Kaha
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val tree get() = app.tree
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private var ticking: Job? = null
    private var saving: Job? = null
    private var lastTick = 0L

    /** Set once the saved queue is back, so an empty start cannot overwrite it. */
    private var restored = false

    private val listening = Listening(
        played = { h -> app.scope.launch { app.dao.song(h.track)?.let { app.library.heard(it.track) }; app.deliver() } },
        reached = { h, at, finished -> pending = Triple(h, at, finished) },
    )

    /** An album's place, written at intervals: a tick a second is too often for a disk. */
    private var pending: Triple<Heard, Long, Boolean>? = null

    override fun onCreate() {
        super.onCreate()
        player = engine(this, app.sources, { Items.gain(it, app.settings.options.value.gain) })
        Watch().let { player.addListener(it); player.addAnalyticsListener(it) }
        session = MediaLibrarySession.Builder(this, player, Callback())
            .setSessionActivity(MainActivity.intent(this, "playing")).build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_kaha) })
        scope.launch {
            val saved = saved()
            if (player.mediaItemCount == 0 && saved.mediaItems.isNotEmpty()) {
                player.setMediaItems(saved.mediaItems, saved.startIndex, saved.startPositionMs)
            }
            restored = true
        }
        // A louder or softer setting is heard at once; quality waits for the next track.
        scope.launch { app.settings.options.drop(1).collect { app.downloads.require(it) } }
    }

    override fun onGetSession(controller: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) {
            keepPlace()
            stopSelf()
        }
    }

    override fun onDestroy() {
        tick()
        keepPlace()
        session.release()
        player.release()
        scope.cancel()
        super.onDestroy()
    }

    // Keeping track

    private fun heard(item: MediaItem?) = item?.let { Items.heard(it, inOrder = !player.shuffleModeEnabled) }

    /** Playing time since the last tick, which a pause does not add to. */
    private fun elapsed(): Long {
        val now = SystemClock.elapsedRealtime()
        return if (lastTick == 0L) 0 else (now - lastTick).also { lastTick = now }
    }

    private fun tick() {
        val elapsed = elapsed()
        if (elapsed > 0) heard(player.currentMediaItem)?.let { listening.tick(it, player.currentPosition, elapsed) }
    }

    private fun keepPlace() {
        if (restored && player.mediaItemCount > 0) {
            app.settings.queueIndex = player.currentMediaItemIndex
            app.settings.queuePosition = player.currentPosition
        }
        val (heard, at, finished) = pending ?: return
        pending = null
        app.scope.launch { app.library.reached(heard.album, heard.track, at, finished) }
    }

    private suspend fun saved(): MediaItemsWithStartPosition {
        val rows = app.dao.queue()
        val songs = tree.songs(rows.map { it.trackId }.distinct()).associateBy { it.track.id }
        val index = app.settings.queueIndex
        val kept = rows.filter { it.trackId in songs }
        // Tracks that left the library shift everything behind them.
        val at = rows.take(index).count { it.trackId in songs }.coerceIn(0, maxOf(kept.size - 1, 0))
        val same = rows.getOrNull(index)?.trackId in songs
        return MediaItemsWithStartPosition(kept.map { Items.of(songs.getValue(it.trackId), it.asAlbum) }, at, if (same) app.settings.queuePosition else 0)
    }

    private inner class Watch : Player.Listener, AnalyticsListener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                app.problem.value = null
                lastTick = SystemClock.elapsedRealtime()
                ticking?.cancel()
                ticking = scope.launch {
                    var n = 0
                    while (isActive) {
                        delay(1000)
                        tick()
                        if (++n % 10 == 0) keepPlace()
                        if (n % 60 == 0) app.deliver()
                    }
                }
            } else {
                ticking?.cancel()
                tick()
                lastTick = 0
                keepPlace()
                app.deliver()
            }
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                heard(old.mediaItem)?.let { listening.completed(it, elapsed()) }
            } else if (old.mediaItemIndex != new.mediaItemIndex || reason == Player.DISCONTINUITY_REASON_REMOVE) {
                val elapsed = elapsed()
                if (elapsed > 0) heard(old.mediaItem)?.let { listening.tick(it, old.positionMs, elapsed) }
            } else {
                return
            }
            keepPlace()
            app.heldMayHaveChanged()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                heard(player.currentMediaItem)?.let { listening.completed(it, elapsed()) }
                keepPlace()
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED || !restored) return
            saving?.cancel()
            saving = scope.launch {
                delay(300)
                val rows = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).let { m -> QueueRow(it, m.mediaId, m.asAlbum) } }
                app.dao.replaceQueue(rows)
                keepPlace()
            }
        }

        /** Silence needs a reason, also while it may yet end. */
        override fun onLoadError(at: AnalyticsListener.EventTime, load: LoadEventInfo, media: MediaLoadData, error: IOException, final: Boolean) {
            if (!final && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) app.problem.value = "${Library.readable(error)}. Still trying"
        }

        override fun onPlayerError(error: PlaybackException) {
            val causes = generateSequence<Throwable>(error) { it.cause }.toList()
            app.problem.value = Library.readable(error)
            android.util.Log.w("Kaha", "playback stopped", error)
            if (causes.any { it is TrackChanged }) app.scope.launch { app.sync() }
            // The same queue afresh, so that playing again chooses a copy
            // for the connection there is by then.
            val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
            player.setMediaItems(items, player.currentMediaItemIndex, player.currentPosition)
        }
    }

    // Requests

    private suspend fun expand(items: List<MediaItem>): MediaItemsWithStartPosition {
        val each = items.map { item ->
            val said = item.requestMetadata.searchQuery
            if (item.mediaId.isEmpty() && said != null) tree.resolve(tree.spoken(said))
            else Request.parse(item.mediaId)?.let { tree.resolve(it) }
                ?: MediaItemsWithStartPosition(listOfNotNull(app.dao.song(item.mediaId)?.let { Items.of(it, item.asAlbum) }), 0, C.TIME_UNSET)
        }
        return each.singleOrNull() ?: MediaItemsWithStartPosition(each.flatMap { it.mediaItems }, C.INDEX_UNSET, C.TIME_UNSET)
    }

    private inner class Callback : MediaLibrarySession.Callback {
        /**
         * Apps the system does not trust with media may look and not touch,
         * which is Media3's own rule. A car is always let in: its trust hangs
         * on notification access, which people turn off for other reasons.
         */
        override fun onConnectAsync(s: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.ConnectionResult> =
            if (s.isAutoCompanionController(c) || s.isAutomotiveController(c)) Futures.immediateFuture(
                MediaSession.ConnectionResult.AcceptedResultBuilder(s, c)
                    .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS)
                    .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS).build(),
            )
            else super.onConnectAsync(s, c)

        override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: List<MediaItem>): ListenableFuture<List<MediaItem>> =
            scope.future { expand(items).mediaItems }

        override fun onSetMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: List<MediaItem>, index: Int, position: Long): ListenableFuture<MediaItemsWithStartPosition> =
            scope.future {
                val found = try {
                    expand(items).also { if (it.mediaItems.isEmpty()) throw IOException("There is nothing to play here") }
                } catch (e: IOException) {
                    // Refused, so that what was queued stays queued.
                    app.problem.value = e.message
                    s.sendError(SessionError(SessionError.ERROR_BAD_VALUE, e.message!!))
                    throw e
                }
                player.shuffleModeEnabled = false
                if (items.size == 1) found else MediaItemsWithStartPosition(found.mediaItems, index, position)
            }

        override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaItemsWithStartPosition> =
            scope.future { saved() }

        override fun onGetLibraryRoot(s: MediaLibrarySession, b: MediaSession.ControllerInfo, p: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            // At once: a car's request blocks the main thread until this is
            // done, so anything scheduled there would never come.
            Futures.immediateFuture(LibraryResult.ofItem(tree.root(), p))

        override fun onGetItem(s: MediaLibrarySession, b: MediaSession.ControllerInfo, id: String): ListenableFuture<LibraryResult<MediaItem>> =
            scope.future {
                val item = app.dao.song(id)?.let { Items.of(it, false) } ?: if (id == Tree.ROOT) tree.root() else null
                if (item == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) else LibraryResult.ofItem(item, null)
            }

        override fun onGetChildren(s: MediaLibrarySession, b: MediaSession.ControllerInfo, parent: String, page: Int, size: Int, p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            scope.future {
                val all = tree.children(parent) ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                LibraryResult.ofItemList(all.page(page, size), p)
            }

        override fun onSearch(s: MediaLibrarySession, b: MediaSession.ControllerInfo, query: String, p: LibraryParams?): ListenableFuture<LibraryResult<Void>> =
            scope.future {
                s.notifySearchResultChanged(b, query, tree.results(query).size, p)
                LibraryResult.ofVoid()
            }

        override fun onGetSearchResult(s: MediaLibrarySession, b: MediaSession.ControllerInfo, query: String, page: Int, size: Int, p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            scope.future { LibraryResult.ofItemList(tree.results(query).page(page, size), p) }
    }

    private fun <T> List<T>.page(page: Int, size: Int) = drop((page.toLong() * size).coerceAtMost(this.size.toLong()).toInt()).take(size)
}
