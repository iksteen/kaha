package org.thegraveyard.kaha

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadManager
import java.io.File
import java.io.IOException
import java.util.TreeSet
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.thegraveyard.kaha.data.Hub
import org.thegraveyard.kaha.data.HubError
import org.thegraveyard.kaha.data.KahaDb
import org.thegraveyard.kaha.data.Library
import org.thegraveyard.kaha.data.Settings
import org.thegraveyard.kaha.data.StoredSession
import org.thegraveyard.kaha.data.Wifi
import org.thegraveyard.kaha.play.Audio
import org.thegraveyard.kaha.play.AudioSources
import org.thegraveyard.kaha.play.Downloads
import org.thegraveyard.kaha.play.Network
import org.thegraveyard.kaha.play.NotAvailableOffline
import org.thegraveyard.kaha.play.Tree
import org.thegraveyard.kaha.play.pick

/** What can be played without a connection. */
data class Offline(val tracks: Set<String>, val albums: Set<String>)

/** What Now Playing says about the sound. */
data class Playing(val trackId: String, val audio: Audio)

/** The parts every screen and service shares, made once. */
class Kaha : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val wifi by lazy { Wifi(this) }
    val session by lazy { StoredSession(this) { wifi.status.value.names } }
    val settings by lazy { Settings(this) }
    val hub by lazy { Hub(session) }
    private val db by lazy { KahaDb.open(this) }
    val dao by lazy { db.dao() }
    val library by lazy { Library(hub, dao, settings) }
    val tree by lazy { Tree(dao) { offline.value } }

    /** The last playback failure, in words. */
    val problem = MutableStateFlow<String?>(null)
    val chosen = MutableStateFlow<Map<String, Audio>>(emptyMap())
    private val _network = MutableStateFlow(Network.NONE)
    val network: StateFlow<Network> = _network
    private val heldChanged = MutableStateFlow(0)

    /** One helper for the one file: two would lock each other out. */
    private val media by lazy { StandaloneDatabaseProvider(this) }

    val sources by lazy {
        AudioSources(
            hub,
            SimpleCache(File(cacheDir, "streams"), Evictor { settings.options.value.cacheMb * 1024L * 1024 }, media),
            SimpleCache(File(filesDir, "downloads"), NoOpCacheEvictor(), media),
            ::choose,
        )
    }

    val downloads by lazy {
        val manager = DownloadManager(this, media, sources.downloads, sources.fromHub, Executors.newFixedThreadPool(2))
        manager.maxParallelDownloads = 2
        Downloads(this, manager, dao, scope).also { it.require(settings.options.value) }
    }

    /** Null while the hub can be asked; else what plays without it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val offline: StateFlow<Offline?> by lazy {
        val away = combine(network, settings.options) { n, o -> o.offline || n == Network.NONE }.distinctUntilChanged()
        combine(away, heldChanged, downloads.albums.map { a -> a.mapValues { it.value.done } }.distinctUntilChanged()) { a, _, _ -> a }
            .mapLatest { if (it) withContext(Dispatchers.IO) { held() } else null }
            .stateIn(scope, SharingStarted.Eagerly, null)
    }

    override fun onCreate() {
        super.onCreate()
        downloads // The manager belongs to the thread that makes it: this one.
        wifi.watch()
        // Coming home can bring a hub in reach that was not.
        scope.launch { wifi.status.map { session.atHome }.distinctUntilChanged().collect { if (it) deliver() } }
        val connectivity = getSystemService(ConnectivityManager::class.java)
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: android.net.Network, c: NetworkCapabilities) {
                val was = _network.value
                _network.value = if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) Network.UNMETERED else Network.METERED
                if (was == Network.NONE) deliver()
            }
            override fun onLost(n: android.net.Network) {
                _network.value = Network.NONE
            }
        })
    }

    /** Whether anything may be asked of the hub: offline mode means silence. */
    val mayAsk get() = !settings.options.value.offline && session.tokens != null

    /** Hand over what has been listened to. What does not arrive is kept. */
    fun deliver() {
        if (!mayAsk) return
        scope.launch {
            try {
                library.send()
            } catch (e: IOException) {
                android.util.Log.i("Kaha", "reports wait: ${e.message}")
            }
        }
    }

    suspend fun sync(): Boolean {
        if (!mayAsk) return false
        return library.sync().also {
            if (it) {
                synced = SystemClock.elapsedRealtime()
                downloads.reconcile()
            }
        }
    }

    @Volatile private var synced = 0L
    val stale get() = synced == 0L || SystemClock.elapsedRealtime() - synced > 15 * 60 * 1000

    /** The caches gained or lost something offline listening may care about. */
    fun heldMayHaveChanged() {
        heldChanged.value++
    }

    private suspend fun held(): Offline {
        val files = sources.playableOffline()
        val rows = dao.versions().filter { "${it.id}|${it.version}" in files }
        return Offline(rows.mapTo(mutableSetOf()) { it.id }, rows.mapTo(mutableSetOf()) { it.albumId })
    }

    /** Runs on a loading thread, when a track's first byte is wanted. */
    private fun choose(trackId: String): Audio {
        val track = runBlocking { dao.song(trackId) }?.track ?: throw HubError(404, "not_found", "This track is no longer in the library")
        val quality = pick(network.value, settings.options.value, sources.downloaded(track), sources.cached(track))
            ?: throw NotAvailableOffline(settings.options.value.offline)
        return Audio.of(track, quality).also { a -> chosen.value = chosen.value + (trackId to a) }
    }

    /** Leave nothing of one account for the next. */
    suspend fun forget() {
        withContext(Dispatchers.Main) { downloads.manager.removeAllDownloads() }
        withContext(Dispatchers.IO) {
            db.clearAllTables()
            for (key in sources.streams.keys.toList()) sources.streams.removeResource(key)
            File(cacheDir, "covers").deleteRecursively()
        }
        session.tokens = null
    }

    /** Least recently used goes first, to a limit that can change underfoot. */
    private class Evictor(private val limit: () -> Long) : CacheEvictor {
        private val held = TreeSet(compareBy<CacheSpan> { it.lastTouchTimestamp }.thenBy { it })
        private var bytes = 0L
        override fun requiresCacheSpanTouches() = true
        override fun onCacheInitialized() = Unit
        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) = evict(cache, length)
        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            if (held.add(span)) bytes += span.length
            evict(cache, 0)
        }
        override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
            if (held.remove(span)) bytes -= span.length
        }
        override fun onSpanTouched(cache: Cache, old: CacheSpan, new: CacheSpan) {
            onSpanRemoved(cache, old)
            onSpanAdded(cache, new)
        }

        private fun evict(cache: Cache, coming: Long) {
            // The cache answers each removal through onSpanRemoved above.
            while (held.isNotEmpty() && bytes + maxOf(coming, 0) > limit()) cache.removeSpan(held.first())
        }
    }
}
