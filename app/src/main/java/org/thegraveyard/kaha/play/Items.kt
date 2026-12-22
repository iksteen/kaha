package org.thegraveyard.kaha.play

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.thegraveyard.kaha.Covers
import org.thegraveyard.kaha.data.Gain
import org.thegraveyard.kaha.data.Song

/** A queue entry carries what the player, history and the screens ask of it. */
object Items {
    private const val ALBUM = "album"
    private const val LIBRARY = "library"
    private const val AS_ALBUM = "as_album"
    private const val LAST = "last"
    private const val DURATION = "duration"
    private const val SOURCE = "source"
    private val GAINS = listOf("track_gain", "track_peak", "album_gain", "album_peak")

    fun of(song: Song, asAlbum: Boolean): MediaItem {
        val t = song.track
        val extras = Bundle().apply {
            putString(ALBUM, t.albumId)
            putString(LIBRARY, t.library)
            putBoolean(AS_ALBUM, asAlbum)
            putBoolean(LAST, t.idx == song.albumTracks - 1)
            putLong(DURATION, t.durationMs)
            putString(SOURCE, listOfNotNull(t.codec?.uppercase(), t.sampleRate?.let { "${khz(it)} kHz" }).joinToString(" · "))
            listOf(t.trackGain, t.trackPeak, t.albumGain, t.albumPeak).forEachIndexed { i, v -> v?.let { putFloat(GAINS[i], it) } }
        }
        return MediaItem.Builder().setMediaId(t.id)
            // Never opened as it stands: the media source picks the copy.
            .setUri("${Audio.SCHEME}://track")
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(song.albumTitle)
                    .setAlbumArtist(song.albumArtist).setTrackNumber(t.number).setDiscNumber(t.disc)
                    .setArtworkUri(Covers.uri(t.library, t.albumId)).setDurationMs(t.durationMs.takeIf { it > 0 })
                    .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(extras).build(),
            ).build()
    }

    private fun khz(rate: Int) = if (rate % 1000 == 0) "${rate / 1000}" else "${rate / 1000.0}"

    private val MediaItem.extras: Bundle get() = mediaMetadata.extras ?: Bundle.EMPTY
    val MediaItem.albumId: String? get() = extras.getString(ALBUM)
    val MediaItem.libraryId: String? get() = extras.getString(LIBRARY)
    val MediaItem.asAlbum: Boolean get() = extras.getBoolean(AS_ALBUM)
    /** The codec and rate of the file on the hub. */
    val MediaItem.source: String get() = extras.getString(SOURCE).orEmpty()

    fun heard(item: MediaItem, inOrder: Boolean): Heard? = item.extras.let { e ->
        Heard(item.mediaId, e.getString(ALBUM) ?: return null, e.getLong(DURATION), e.getBoolean(LAST), e.getBoolean(AS_ALBUM) && inOrder)
    }

    fun gain(item: MediaItem, mode: Gain): Float {
        val e = item.extras
        val (tg, tp, ag, ap) = GAINS.map { if (e.containsKey(it)) e.getFloat(it) else null }
        return gainFactor(mode, tg, tp, ag, ap)
    }
}
