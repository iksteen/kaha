package org.thegraveyard.kaha.play

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import kotlinx.coroutines.flow.first
import org.thegraveyard.kaha.Covers
import org.thegraveyard.kaha.Offline
import org.thegraveyard.kaha.data.Album
import org.thegraveyard.kaha.data.Artist
import org.thegraveyard.kaha.data.KahaDao
import org.thegraveyard.kaha.data.Song
import org.thegraveyard.kaha.data.likeEscape
import org.thegraveyard.kaha.data.sortKey

/** The library as a car sees it, and requests turned into queues. */
class Tree(private val dao: KahaDao, private val held: () -> Offline?) {
    // Resolving

    suspend fun resolve(request: Request): MediaItemsWithStartPosition {
        val offline = held()?.tracks
        fun playable(songs: List<Song>) = if (offline == null) songs else songs.filter { it.track.id in offline }
        fun queue(songs: List<Song>, asAlbum: Boolean, from: String? = null, position: Long = C.TIME_UNSET): MediaItemsWithStartPosition {
            // A chosen track that cannot play stays, and says why, rather than something else starting.
            val kept = if (offline == null) songs else songs.filter { it.track.id in offline || it.track.id == from }
            val at = kept.indexOfFirst { it.track.id == from }
            return MediaItemsWithStartPosition(kept.map { Items.of(it, asAlbum) }, maxOf(at, 0), if (at < 0) C.TIME_UNSET else position)
        }
        return when (request) {
            is Request.AlbumFrom -> queue(dao.albumSongsNow(request.album), true, request.track)
            is Request.ResumeAlbum -> {
                val at = dao.resume(request.album)?.takeIf { !it.finished }
                queue(dao.albumSongsNow(request.album), true, at?.trackId, at?.positionMs ?: 0)
            }
            is Request.ShuffleAlbum -> queue(playable(dao.albumSongsNow(request.album)).shuffled(), false)
            is Request.ArtistAll -> {
                val songs = dao.artistSongs(request.artist)
                if (request.shuffle) queue(playable(songs).shuffled().take(MOST), false) else queue(songs.take(MOST), true)
            }
            is Request.OneTrack -> queue(listOfNotNull(dao.song(request.track)), false, request.track)
            is Request.SongsFrom -> {
                val song = dao.song(request.track)
                val rest = when {
                    song == null -> emptyList()
                    offline == null -> dao.songsFrom(song.track.sortTitle, song.track.id, MOST)
                    else -> byTitle(offline).dropWhile { it.track.id != song.track.id }.take(MOST)
                }
                queue(rest, false, request.track)
            }
            Request.ShuffleAll -> queue(if (offline == null) dao.randomSongs(MOST) else songs(offline.shuffled().take(MOST)).shuffled(), false)
        }
    }

    suspend fun songs(ids: Collection<String>): List<Song> = ids.chunked(900).flatMap { dao.songs(it) }
    suspend fun byTitle(ids: Collection<String>) = songs(ids).sortedWith(compareBy({ it.track.sortTitle }, { it.track.id }))

    /** "Play Kestrel": the best match, whatever kind of thing it is. */
    suspend fun spoken(query: String): Request {
        val said = query.trim()
        if (said.isEmpty()) return Request.ShuffleAll
        val found = find(said)
        val key = sortKey(said)
        found.artists.firstOrNull { sortKey(it.name) == key }?.let { return Request.ArtistAll(it.name, shuffle = true) }
        found.albums.firstOrNull { it.sortTitle == key }?.let { return Request.AlbumFrom(it.id) }
        found.songs.firstOrNull { it.track.sortTitle == key }?.let { return Request.OneTrack(it.track.id) }
        return found.albums.firstOrNull()?.let { Request.AlbumFrom(it.id) }
            ?: found.artists.firstOrNull()?.let { Request.ArtistAll(it.name, shuffle = true) }
            ?: found.songs.firstOrNull()?.let { Request.OneTrack(it.track.id) }
            ?: throw java.io.IOException("Nothing here is called \"$said\"")
    }

    class Found(val artists: List<Artist>, val albums: List<Album>, val songs: List<Song>) {
        val isEmpty get() = artists.isEmpty() && albums.isEmpty() && songs.isEmpty()
    }

    suspend fun find(query: String): Found {
        val text = likeEscape(query)
        if (text.isEmpty()) return Found(emptyList(), emptyList(), emptyList())
        val plain = likeEscape(sortKey(query))
        val offline = held()
        val artists = dao.findArtists("%$text%", "$text%")
        val albums = dao.findAlbums("%$text%", "%$plain%", "$text%")
        val songs = dao.findSongs("%$text%", "%$plain%", "$text%")
        if (offline == null) return Found(artists, albums, songs)
        val names = offlineAlbums(offline.albums).mapTo(mutableSetOf()) { it.artist }
        return Found(artists.filter { it.name in names }, albums.filter { it.id in offline.albums }, songs.filter { it.track.id in offline.tracks })
    }

    private suspend fun offlineAlbums(ids: Set<String>) = dao.albums().first().filter { it.id in ids }

    // Browsing

    fun root() = folder(ROOT, "Kaha")

    suspend fun children(parent: String): List<MediaItem>? = when {
        parent == ROOT -> listOf(folder(HOME, "Home", grid = true), folder(ARTISTS, "Artists"), folder(ALBUMS, "Albums"), folder(DOWNLOADS, "Downloads", grid = true))
        parent == HOME ->
            allowed(dao.unfinished().first().map { it.album }).take(ROW).map { item(it, Request.ResumeAlbum(it.id), "Continue listening") } +
                allowed(dao.rediscover().first()).take(ROW).map { item(it, Request.AlbumFrom(it.id), "Rediscover") } +
                allowed(dao.added(ROW * 3).first()).take(ROW).map { item(it, Request.AlbumFrom(it.id), "Recently added") }
        parent == DOWNLOADS -> dao.pinnedAlbums().first().map { item(it, Request.AlbumFrom(it.id)) }
        parent == ALBUMS -> letters(allowed(dao.albums().first()).map { it.sortTitle }, ALBUMS)
        parent == ARTISTS -> letters(artists().map { sortKey(it.name) }, ARTISTS)
        parent.startsWith("$ALBUMS/") -> allowed(dao.albums().first()).filter { letter(it.sortTitle) == parent.substringAfter('/') }
            .map { item(it, Request.AlbumFrom(it.id)) }
        parent.startsWith("$ARTISTS/") -> artists().filter { letter(sortKey(it.name)) == parent.substringAfter('/') }
            .map { folder(ARTIST + it.name, it.name, "${it.albums} albums", Covers.uri(it.coverLibrary, it.coverAlbum)) }
        parent.startsWith(ARTIST) -> parent.removePrefix(ARTIST).let { name ->
            listOf(playable(Request.ArtistAll(name, shuffle = true).id, "Shuffle all", name, null)) +
                allowed(dao.artistAlbums(name).first()).map { item(it, Request.AlbumFrom(it.id)) }
        }
        else -> null
    }

    suspend fun results(query: String): List<MediaItem> = find(query).let { f ->
        f.artists.map { playable(Request.ArtistAll(it.name, shuffle = true).id, it.name, "Artist", Covers.uri(it.coverLibrary, it.coverAlbum), "Artists") } +
            f.albums.map { item(it, Request.AlbumFrom(it.id), "Albums") } +
            f.songs.map { playable(Request.OneTrack(it.track.id).id, it.track.title, it.track.artist, Covers.uri(it.track.library, it.track.albumId), "Songs") }
    }

    private fun allowed(albums: List<Album>) = held()?.let { o -> albums.filter { it.id in o.albums } } ?: albums

    private suspend fun artists(): List<Artist> {
        val all = dao.artists().first()
        val offline = held() ?: return all
        val names = offlineAlbums(offline.albums).mapTo(mutableSetOf()) { it.artist }
        return all.filter { it.name in names }
    }

    /** A car takes only so long a list, and cuts the rest without a word. */
    private fun letters(keys: List<String>, under: String) = keys.groupingBy(::letter).eachCount().toSortedMap()
        .map { (letter, n) -> folder("$under/$letter", letter, "$n", grid = under == ALBUMS) }

    private fun letter(key: String) = key.firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() }?.toString() ?: "#"

    private fun item(a: Album, request: Request, group: String? = null) =
        playable(request.id, a.title, a.artist, Covers.uri(a.library, a.id), group, MediaMetadata.MEDIA_TYPE_ALBUM)

    private fun playable(id: String, title: String, subtitle: String?, art: android.net.Uri?, group: String? = null, type: Int = MediaMetadata.MEDIA_TYPE_MUSIC) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setArtist(subtitle).setSubtitle(subtitle).setArtworkUri(art)
                .setIsPlayable(true).setIsBrowsable(false).setMediaType(type)
                .setExtras(Bundle().apply { group?.let { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) } }).build(),
        ).build()

    private fun folder(id: String, title: String, subtitle: String? = null, art: android.net.Uri? = null, grid: Boolean = false) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtworkUri(art).setIsPlayable(false).setIsBrowsable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .setExtras(
                    Bundle().apply {
                        val style = if (grid) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
                        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, style)
                    },
                ).build(),
        ).build()

    companion object {
        const val ROOT = "root"
        const val HOME = "home"
        const val ARTISTS = "artists"
        const val ALBUMS = "albums"
        const val DOWNLOADS = "downloads"
        private const val ARTIST = "in-artist/"
        private const val ROW = 12
        private const val MOST = 500
    }
}
