package org.thegraveyard.kaha.play

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What can be asked for by media ID. The phone's screens and the car send the
 * same requests, and the service turns them into tracks, so a queue of
 * hundreds never has to cross a process boundary.
 */
sealed interface Request {
    data class AlbumFrom(val album: String, val track: String? = null) : Request
    data class ResumeAlbum(val album: String) : Request
    data class ShuffleAlbum(val album: String) : Request
    data class ArtistAll(val artist: String, val shuffle: Boolean = false) : Request
    data class OneTrack(val track: String) : Request
    /** The song list from here on. */
    data class SongsFrom(val track: String) : Request
    data object ShuffleAll : Request

    val id: String
        get() = when (this) {
            is AlbumFrom -> join("album", album, track)
            is ResumeAlbum -> join("resume", album)
            is ShuffleAlbum -> join("shuffle-album", album)
            is ArtistAll -> join(if (shuffle) "shuffle-artist" else "artist", artist)
            is OneTrack -> join("track", track)
            is SongsFrom -> join("songs", track)
            ShuffleAll -> "shuffle"
        }

    companion object {
        fun parse(id: String): Request? {
            val parts = id.split('/').map { URLDecoder.decode(it, "UTF-8") }
            if (id == "shuffle") return ShuffleAll
            val arg = parts.getOrNull(1) ?: return null
            return when (parts[0]) {
                "album" -> AlbumFrom(arg, parts.getOrNull(2))
                "resume" -> ResumeAlbum(arg)
                "shuffle-album" -> ShuffleAlbum(arg)
                "artist" -> ArtistAll(arg)
                "shuffle-artist" -> ArtistAll(arg, shuffle = true)
                "track" -> OneTrack(arg)
                "songs" -> SongsFrom(arg)
                else -> null
            }
        }

        private fun join(vararg parts: String?) =
            parts.filterNotNull().joinToString("/") { URLEncoder.encode(it, "UTF-8") }
    }
}
