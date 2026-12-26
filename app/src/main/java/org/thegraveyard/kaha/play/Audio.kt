package org.thegraveyard.kaha.play

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import java.io.IOException
import org.thegraveyard.kaha.data.Hub
import org.thegraveyard.kaha.data.HubError
import org.thegraveyard.kaha.data.Options
import org.thegraveyard.kaha.data.Quality
import org.thegraveyard.kaha.data.Track

/** One file version of a track at one quality: a URI, and the name it is cached under. */
data class Audio(val library: String, val track: String, val version: String, val quality: Quality, val download: Boolean = false) {
    /** The hub's address is left out: it can move without changing what this is. */
    val uri: Uri
        get() = Uri.Builder().scheme(SCHEME).authority("audio").appendPath(library).appendPath(track)
            .appendQueryParameter("v", version).appendQueryParameter("q", quality.param)
            .apply { if (download) appendQueryParameter("dl", "1") }.build()
    val key: String get() = "$track|$version|${quality.param}"

    /** What a copy at any quality has in common. */
    val file: String get() = "$track|$version"

    companion object {
        const val SCHEME = "kaha"

        fun of(track: Track, quality: Quality, download: Boolean = false) =
            Audio(track.library, track.id, track.version, quality, download)

        fun parse(uri: Uri): Audio? {
            if (uri.scheme != SCHEME || uri.pathSegments.size != 2) return null
            return Audio(
                uri.pathSegments[0], uri.pathSegments[1], uri.getQueryParameter("v") ?: return null,
                Quality.of(uri.getQueryParameter("q")) ?: return null, uri.getQueryParameter("dl") == "1",
            )
        }
    }
}

enum class Network { UNMETERED, METERED, NONE }

/**
 * Which copy to play. A download serves when it is as good as what would be
 * streamed, or when nothing can be; offline, whatever the stream cache holds
 * whole is as good as a download. Null is "not without a connection".
 */
fun pick(network: Network, options: Options, downloaded: Quality?, cached: Set<Quality>): Quality? {
    val wanted = when (if (options.offline) Network.NONE else network) {
        Network.UNMETERED -> options.wifi
        Network.METERED -> options.mobile
        Network.NONE -> return (cached + setOfNotNull(downloaded)).minByOrNull { it.ordinal }
    }
    return if (downloaded != null && downloaded.atLeast(wanted)) downloaded else wanted
}

/** Without a network, which can pass, or because offline mode was [chosen], which does not. */
class NotAvailableOffline(val chosen: Boolean) : IOException("Not available offline")

/** The file on the hub is no longer the one the index describes. */
class TrackChanged : IOException("This track changed on the hub. Refresh the library")

/** Reads [Audio] URIs from the hub, and notes what it chose to send. */
class HubDataSource(private val http: OkHttpDataSource, private val hub: Hub, private val cacheFor: (Audio) -> Cache) : DataSource {
    private var opened: Uri? = null

    override fun open(spec: DataSpec): Long {
        val audio = Audio.parse(spec.uri) ?: throw IOException("not a Kaha track: ${spec.uri}")
        val url = hub.url("api/v1/catalogue/libraries").addPathSegment(audio.library).addPathSegment("items")
            .addPathSegment(audio.track).addPathSegment("audio").addQueryParameter("quality", audio.quality.param)
        if (audio.download) url.addQueryParameter("download", "true")
        val length = try {
            http.open(spec.buildUpon().setUri(url.build().toString().toUri()).build())
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            // 416 is a position past the end, which the cache asks about and understands.
            if (e.responseCode == 416) throw e
            throw Hub.refusal(e.responseCode, String(e.responseBody))
        }
        fun header(name: String) = http.responseHeaders.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
        // Bytes of another version, spliced behind cached ones, would play as noise.
        if (header("etag")?.startsWith("\"${audio.version}-") != true) {
            http.close()
            throw TrackChanged()
        }
        header(DELIVERED)?.let {
            cacheFor(audio).applyContentMetadataMutations(audio.key, ContentMetadataMutations().set(DELIVERED, it))
        }
        opened = spec.uri
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = http.read(buffer, offset, length)
    override fun getUri(): Uri? = opened
    override fun getResponseHeaders(): Map<String, List<String>> = http.responseHeaders
    override fun addTransferListener(listener: TransferListener) = http.addTransferListener(listener)
    override fun close() {
        opened = null
        http.close()
    }

    companion object {
        const val DELIVERED = "x-kahawai-audio"
    }
}

fun Cache.holdsWhole(key: String): Boolean {
    val length = ContentMetadata.getContentLength(getContentMetadata(key))
    return length != C.LENGTH_UNSET.toLong() && isCached(key, 0, length)
}

/** The caches, and the sources that read through them. */
class AudioSources(private val hub: Hub, val streams: Cache, val downloads: Cache, private val choose: (String) -> Audio) {
    val fromHub = DataSource.Factory { HubDataSource(OkHttpDataSource.Factory(hub.audio).createDataSource(), hub) { if (it.download) downloads else streams } }

    private val playing = CacheDataSource.Factory()
        .setCache(downloads)
        .setCacheWriteDataSinkFactory(null)
        .setUpstreamDataSourceFactory(
            CacheDataSource.Factory().setCache(streams).setUpstreamDataSourceFactory(fromHub)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR),
        )

    /** What the hub sent for this copy, "original" or "opus-192", if it ever said. */
    fun delivered(audio: Audio): String? = listOf(downloads, streams)
        .firstNotNullOfOrNull { it.getContentMetadata(audio.key).get(HubDataSource.DELIVERED, null as String?) }

    fun downloaded(track: Track): Quality? = Quality.entries.firstOrNull { downloads.holdsWhole(Audio.of(track, it).key) }
    fun cached(track: Track): Set<Quality> = Quality.entries.filterTo(mutableSetOf()) { streams.holdsWhole(Audio.of(track, it).key) }

    /** Every file held whole, as [Audio.file]. */
    fun playableOffline(): Set<String> = listOf(downloads, streams)
        .flatMapTo(mutableSetOf()) { cache -> cache.keys.filter { cache.holdsWhole(it) }.map { it.substringBeforeLast('|') } }

    /**
     * Decides a track's quality when its first byte is needed, so settings and
     * network count as they are then, and holds it for as long as the track is
     * in the queue: a seek must land in the encoding that is already playing.
     */
    val mediaSources = object : MediaSource.Factory {
        override fun createMediaSource(item: MediaItem): MediaSource {
            val choice = lazy { choose(item.mediaId) }
            val source = ResolvingDataSource.Factory(playing) { spec ->
                spec.buildUpon().setUri(choice.value.uri).setKey(choice.value.key).build()
            }
            return ProgressiveMediaSource.Factory(source, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
                .setLoadErrorHandlingPolicy(Retry)
                .createMediaSource(item)
        }

        override fun getSupportedTypes() = intArrayOf(C.CONTENT_TYPE_OTHER)
        override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = this
        override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = this
    }

    /**
     * Ride out a tunnel, or the walk from the front door until the VPN is up:
     * a try every five seconds comes to five minutes. While there is music
     * loaded nobody hears any of it, and the count only matters after that.
     */
    private object Retry : DefaultLoadErrorHandlingPolicy(60) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (answered(info.exception, info.errorCount)) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }
}

/** Whether asking again after [tries] would get the same answer. Not reaching the hub is no answer. */
fun answered(error: Throwable, tries: Int): Boolean = generateSequence(error) { it.cause }.any {
    when (it) {
        is NotAvailableOffline -> it.chosen
        is TrackChanged -> true
        // A 5xx may be a passing thing, such as a restart. Not for long.
        is HubError -> it.status < 500 || tries > 2
        else -> false
    }
}
