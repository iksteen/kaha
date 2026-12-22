package org.thegraveyard.kaha.play

import android.app.Notification
import android.content.Context
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.thegraveyard.kaha.Kaha
import org.thegraveyard.kaha.MainActivity
import org.thegraveyard.kaha.R
import org.thegraveyard.kaha.data.KahaDao
import org.thegraveyard.kaha.data.Library
import org.thegraveyard.kaha.data.Options
import org.thegraveyard.kaha.data.Pin
import org.thegraveyard.kaha.data.Quality

/** [failed] is the first failure's reason. */
data class AlbumDownload(val done: Int, val total: Int, val fraction: Float, val failed: String?, val quality: Quality?) {
    val complete get() = done == total
}

/** Keeps what is on the phone in line with what is pinned. */
class Downloads(
    private val context: Context,
    val manager: DownloadManager,
    private val dao: KahaDao,
    private val scope: CoroutineScope,
) {
    private val _albums = MutableStateFlow<Map<String, AlbumDownload>>(emptyMap())
    /** By album ID. */
    val albums: StateFlow<Map<String, AlbumDownload>> = _albums
    private val _bytes = MutableStateFlow(0L)
    val bytes: StateFlow<Long> = _bytes
    private val reconciling = Mutex()
    private val reasons = mutableMapOf<String, String>()
    private var watching = false

    init {
        manager.addListener(object : DownloadManager.Listener {
            override fun onInitialized(m: DownloadManager) = watch()
            override fun onDownloadChanged(m: DownloadManager, download: Download, e: Exception?) {
                if (e != null) reasons[download.request.id] = Library.readable(e)
                else if (download.state != Download.STATE_FAILED) reasons.remove(download.request.id)
                watch()
            }
            override fun onDownloadRemoved(m: DownloadManager, download: Download) = watch()
        })
    }

    /** Refresh the picture, and go on doing so while there is progress to show. */
    private fun watch() {
        if (watching) return
        watching = true
        scope.launch(Dispatchers.Main) {
            try {
                do {
                    delay(300)
                    measure()
                    delay(500)
                } while (isActive && manager.currentDownloads.any { it.state == Download.STATE_DOWNLOADING })
            } finally {
                watching = false
            }
            measure()
        }
    }

    private suspend fun measure() {
        val live = manager.currentDownloads.associateBy { it.request.id }
        val why = reasons.toMap()
        withContext(Dispatchers.IO) {
            val all = mutableListOf<Download>()
            manager.downloadIndex.getDownloads().use { while (it.moveToNext()) all += live[it.download.request.id] ?: it.download }
            _bytes.value = all.sumOf { it.bytesDownloaded }
            _albums.value = all.filter { it.state != Download.STATE_REMOVING }.groupBy { String(it.request.data) }.mapValues { (_, tracks) ->
                val done = tracks.count { it.state == Download.STATE_COMPLETED }
                val failed = tracks.firstOrNull { it.state == Download.STATE_FAILED }
                AlbumDownload(
                    done, tracks.size,
                    tracks.sumOf { if (it.state == Download.STATE_COMPLETED) 1.0 else it.percentDownloaded.coerceAtLeast(0f) / 100.0 }.toFloat() / tracks.size,
                    failed?.let { why[it.request.id] ?: "The download failed" },
                    Audio.parse(tracks.first().request.uri)?.quality,
                )
            }
        }
    }

    suspend fun pin(albums: List<String>, quality: Quality) {
        dao.pin(albums.map { Pin(it, quality.param) })
        reconcile()
    }

    suspend fun unpin(albums: List<String>) {
        dao.unpin(albums)
        reconcile()
    }

    fun retry() {
        scope.launch(Dispatchers.Main) {
            val failed = withContext(Dispatchers.IO) {
                buildList { manager.downloadIndex.getDownloads(Download.STATE_FAILED).use { while (it.moveToNext()) add(it.download.request) } }
            }
            failed.forEach { manager.addDownload(it) }
            start()
        }
    }

    /**
     * Fetch what the pins ask for and drop what they no longer do: a new
     * version of a file, another quality, an album let go. An album missing
     * from the index keeps its files, since a library can come back.
     */
    suspend fun reconcile() = reconciling.withLock {
        val held = withContext(Dispatchers.IO) {
            buildMap { manager.downloadIndex.getDownloads().use { while (it.moveToNext()) put(it.download.request.id, it.download) } }
        }
        val wanted = mutableMapOf<String, DownloadRequest>()
        val keep = mutableSetOf<String>()
        for (pin in dao.pinsNow()) {
            val quality = Quality.of(pin.quality) ?: continue
            val songs = dao.albumSongsNow(pin.albumId)
            if (songs.isEmpty()) keep += pin.albumId
            for (song in songs) {
                val audio = Audio.of(song.track, quality, download = true)
                wanted[audio.key] = DownloadRequest.Builder(audio.key, audio.uri).setCustomCacheKey(audio.key)
                    .setData(pin.albumId.toByteArray()).build()
            }
        }
        withContext(Dispatchers.Main) {
            for ((id, download) in held) if (id !in wanted && String(download.request.data) !in keep) manager.removeDownload(id)
            val missing = wanted.filterKeys { held[it].let { d -> d == null || d.state == Download.STATE_REMOVING } }
            missing.values.forEach { manager.addDownload(it) }
            if (missing.isNotEmpty()) start()
        }
    }

    /** Keeps the process alive while there is work. Only ever from a screen in use. */
    private fun start() = DownloadService.sendResumeDownloads(context, FetchService::class.java, true)

    fun require(options: Options) {
        manager.requirements = Requirements(if (options.downloadOnMobile) Requirements.NETWORK else Requirements.NETWORK_UNMETERED)
    }
}

class FetchService : DownloadService(NOTIFICATION, 1000, CHANNEL, R.string.downloads, 0) {
    override fun getDownloadManager() = (application as Kaha).downloads.manager
    override fun getScheduler() = PlatformScheduler(this, JOB)
    override fun getForegroundNotification(downloads: MutableList<Download>, notMet: Int): Notification =
        DownloadNotificationHelper(this, CHANNEL).buildProgressNotification(
            this, R.drawable.ic_kaha, MainActivity.intent(this, "downloads"), null, downloads, notMet,
        )

    private companion object {
        const val NOTIFICATION = 2
        const val JOB = 1
        const val CHANNEL = "downloads"
    }
}
