package org.thegraveyard.kaha.data

import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.util.UUID
import javax.net.ssl.SSLException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** "The Glass" and "glass" file under G, whatever their case or accents. */
fun sortKey(title: String): String {
    val plain = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase().trim()
    return plain.removePrefix("the ").ifBlank { plain }
}

/** `%` and `_` are characters somebody typed, not wildcards. */
fun likeEscape(text: String) = text.trim().replace(Regex("[\\\\%_]")) { "\\" + it.value }

fun AlbumDto.rows(library: String, page: String): Pair<Album, List<Track>> {
    val artist = artist?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST
    val album = Album(
        id, library, page, title, sortKey(title), artist, year, genres.joinToString(", "),
        addedMs ?: 0, tracks.size, tracks.sumOf { it.durationMs ?: 0 },
    )
    return album to tracks.mapIndexed { i, t ->
        Track(
            t.id, id, library, i, t.disc, t.track, t.title, sortKey(t.title),
            t.artist?.takeIf { it.isNotBlank() } ?: artist, t.durationMs ?: 0, t.version, t.size, t.codec,
            t.sampleRate, t.gain?.trackGain, t.gain?.trackPeak, t.gain?.albumGain, t.gain?.albumPeak,
        )
    }
}

/**
 * Two accounts of where albums were left: the newest of each wins. An album
 * the hub no longer lists was finished or dismissed elsewhere, unless this
 * phone knows something the hub has not been told ([unsent]).
 */
fun mergeResumes(held: List<Resume>, listed: List<Resume>, unsent: Set<String>): List<Resume> {
    val hub = listed.associateBy { it.albumId }
    val here = held.associateBy { it.albumId }
    val changed = listed.filter { r -> here[r.albumId].let { it == null || (it.atMs <= r.atMs && it != r) } }
    val gone = held.filter { !it.finished && it.albumId !in hub && it.albumId !in unsent }
        .map { it.copy(finished = true) }
    return changed + gone
}

sealed interface SyncState {
    data object Idle : SyncState
    data class Running(val albums: Int) : SyncState
    data class Failed(val message: String) : SyncState
}

/** Keeps the phone's copy of the library, and the hub's copy of the listening. */
class Library(
    private val hub: Hub,
    private val dao: KahaDao,
    private val client: Client,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val syncing = Mutex()
    private val sending = Mutex()
    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state

    /** Bring everything up to date. True when it got through. */
    suspend fun sync(): Boolean = syncing.withLock {
        _state.value = SyncState.Running(0)
        try {
            send()
            index()
            home()
            _state.value = SyncState.Idle
            true
        } catch (e: java.io.IOException) {
            _state.value = SyncState.Failed(readable(e))
            false
        } finally {
            if (_state.value is SyncState.Running) _state.value = SyncState.Idle // cancelled
        }
    }

    private suspend fun index() {
        val visited = mutableSetOf<Pair<String, String>>()
        var albums = 0
        for (library in hub.musicLibraries()) {
            var after: String? = ""
            while (after != null) {
                val held = dao.page(library.id, after)
                val page = hub.albums(library.id, after, held?.etag)
                visited += library.id to after
                val body = page.body
                if (body == null) {
                    after = held?.next
                    continue
                }
                val rows = body.albums.map { it.rows(library.id, after) }
                dao.replacePage(
                    PageRow(library.id, after, page.etag, body.next),
                    rows.map { it.first }, rows.flatMap { it.second },
                )
                albums += rows.size
                _state.value = SyncState.Running(albums)
                after = body.next
            }
        }
        // Only now, with every library read: an album that moved to another
        // page has been written there, and what is left on these is gone.
        for (page in dao.pages()) {
            if (page.library to page.after !in visited) dao.removePage(page.library, page.after)
        }
    }

    private suspend fun home() {
        // The phone's side first: what is heard while the hub answers is news
        // to its answer, and must not be taken for an album it has let go.
        val unsent = dao.events(Int.MAX_VALUE).mapNotNull { it.id.removePrefixOrNull(PROGRESS) }.toSet()
        val held = dao.resumes()
        val listed = hub.unfinished().mapNotNull { a -> a.resume?.let { Resume(a.album.id, it.trackId, it.positionMs, it.atMs, false) } }
        dao.mergeInto(held, mergeResumes(held, listed, unsent))
        for (r in hub.recent()) dao.played(r.album.id, r.playedMs ?: 0)
        rediscover(LocalDate.now().toString())
    }

    /** The dice: other albums, so not the few forgotten ones that lead the day's row every time. */
    suspend fun rediscoverOthers() = rediscover(UUID.randomUUID().toString(), unheardFirst = true)

    /** A new draw for a new seed. The same seed is the same row. */
    private suspend fun rediscover(seed: String, unheardFirst: Boolean = false) =
        dao.replaceRediscover(hub.rediscover(seed, unheardFirst).mapIndexed { i, a -> Rediscover(i, a.album.id) })

    // Listening

    suspend fun heard(track: Track) {
        val id = UUID.randomUUID().toString()
        val at = now()
        val event = buildJsonObject {
            put("type", "play"); put("id", id); put("track_id", track.id); put("at_ms", at)
        }
        dao.putEvent(Event(id, at, event.toString()))
        dao.played(track.albumId, at)
    }

    suspend fun reached(albumId: String, trackId: String, positionMs: Long, finished: Boolean) {
        val at = now()
        val event = buildJsonObject {
            put("type", "progress"); put("track_id", trackId); put("position_ms", positionMs)
            put("at_ms", at); put("seq", client.next()); put("finished", finished)
        }
        dao.putResumes(listOf(Resume(albumId, trackId, positionMs, at, finished)))
        dao.putEvent(Event(PROGRESS + albumId, at, event.toString()))
    }

    /** Out of Continue, until it is played again. */
    suspend fun dismiss(albumId: String) {
        val held = dao.resume(albumId) ?: return
        val at = now()
        val event = buildJsonObject { put("type", "dismiss"); put("album_id", albumId); put("at_ms", at); put("seq", client.next()) }
        dao.putResumes(listOf(held.copy(atMs = at, finished = true)))
        // In place of any progress still waiting, which it is newer than.
        dao.putEvent(Event(PROGRESS + albumId, at, event.toString()))
    }

    /** Deliver what is waiting. Anything not confirmed stays for next time. */
    suspend fun send() = sending.withLock {
        while (true) {
            val waiting = dao.events(BATCH)
            if (waiting.isEmpty()) return@withLock
            try {
                hub.report(client.id, waiting.map { it.body() })
                waiting.forEach { dao.dropEvent(it.id, it.atMs) }
            } catch (e: HubError) {
                if (e.status != 400) throw e
                // One the hub will never take would hold up all the others.
                for (event in waiting) {
                    try {
                        hub.report(client.id, listOf(event.body()))
                    } catch (e: HubError) {
                        if (e.status != 400) throw e
                        android.util.Log.w("Kaha", "the hub refused a report: ${e.message}")
                    }
                    dao.dropEvent(event.id, event.atMs)
                }
            }
        }
    }

    /** One left by a version that did not number them came before all that are. */
    private fun Event.body() = JsonObject(mapOf("seq" to JsonPrimitive(0)) + (kahaJson.parseToJsonElement(json) as JsonObject))
    private fun String.removePrefixOrNull(prefix: String) = if (startsWith(prefix)) substring(prefix.length) else null

    companion object {
        const val PROGRESS = "progress:"
        const val BATCH = 200

        /** The first cause that means something to a listener, in words. */
        fun readable(e: Throwable): String {
            val causes = generateSequence(e) { it.cause }.toList()
            return causes.firstNotNullOfOrNull {
                when (it) {
                    is HubError -> it.message?.replaceFirstChar(Char::uppercase)
                    is UnknownHostException, is SocketException, is SocketTimeoutException -> "Can't reach the hub"
                    is SSLException -> "The hub's certificate is not trusted: ${it.message}"
                    else -> null
                }
            } ?: causes.last().let { it.message ?: it.javaClass.simpleName }
        }
    }
}
