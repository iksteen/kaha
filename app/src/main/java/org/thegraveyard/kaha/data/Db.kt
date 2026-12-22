package org.thegraveyard.kaha.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

const val UNKNOWN_ARTIST = "Unknown artist"

/** [page] is the sync page that listed it, which is what a re-read replaces. */
@Entity(tableName = "album", indices = [Index("library", "page"), Index("artist"), Index("sortTitle"), Index("addedMs")])
data class Album(
    @PrimaryKey val id: String,
    val library: String,
    val page: String,
    val title: String,
    val sortTitle: String,
    val artist: String,
    val year: Int?,
    val genres: String,
    val addedMs: Long,
    val trackCount: Int,
    val durationMs: Long,
)

@Entity(
    tableName = "track",
    foreignKeys = [ForeignKey(Album::class, ["id"], ["albumId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("albumId", "idx"), Index("sortTitle")],
)
data class Track(
    @PrimaryKey val id: String,
    val albumId: String,
    val library: String,
    val idx: Int,
    val disc: Int?,
    val number: Int?,
    val title: String,
    val sortTitle: String,
    val artist: String,
    val durationMs: Long,
    val version: String,
    val size: Long,
    val codec: String?,
    val sampleRate: Int?,
    val trackGain: Float?,
    val trackPeak: Float?,
    val albumGain: Float?,
    val albumPeak: Float?,
)

/** A track with what it needs to be shown or played on its own. */
data class Song(
    @Embedded val track: Track,
    val albumTitle: String,
    val albumArtist: String,
    val albumTracks: Int,
)

data class Version(val id: String, val albumId: String, val version: String)

data class Artist(val name: String, val albums: Int, val coverAlbum: String, val coverLibrary: String)

@Entity(tableName = "page", primaryKeys = ["library", "after"])
data class PageRow(val library: String, val after: String, val etag: String?, val next: String?)

/** Where an album was left. The newest [atMs] wins, here as on the hub. */
@Entity(tableName = "resume")
data class Resume(
    @PrimaryKey val albumId: String,
    val trackId: String,
    val positionMs: Long,
    val atMs: Long,
    val finished: Boolean,
)
data class ResumeAlbum(@Embedded val album: Album, val trackId: String, val positionMs: Long, val trackTitle: String?, val trackIdx: Int?)

@Entity(tableName = "recent")
data class Recent(@PrimaryKey val albumId: String, val atMs: Long)

@Entity(tableName = "rediscover")
data class Rediscover(@PrimaryKey val idx: Int, val albumId: String)

/** A report the hub has not confirmed. One per album for progress. */
@Entity(tableName = "event")
data class Event(@PrimaryKey val id: String, val atMs: Long, val json: String)

@Entity(tableName = "queue")
data class QueueRow(@PrimaryKey val idx: Int, val trackId: String, val asAlbum: Boolean)

/** An album to keep on the phone, at the quality it was asked for in. */
@Entity(tableName = "pin")
data class Pin(@PrimaryKey val albumId: String, val quality: String)

private const val SONG = """SELECT t.*, a.title AS albumTitle, a.artist AS albumArtist, a.trackCount AS albumTracks
    FROM track t JOIN album a ON a.id = t.albumId """

@Dao
interface KahaDao {
    // Index
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putAlbums(albums: List<Album>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putTracks(tracks: List<Track>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putPage(page: PageRow)
    @Query("SELECT * FROM page WHERE library = :library AND after = :after") suspend fun page(library: String, after: String): PageRow?
    @Query("SELECT * FROM page") suspend fun pages(): List<PageRow>
    @Query("DELETE FROM page WHERE library = :library AND after = :after") suspend fun dropPage(library: String, after: String)
    @Query("DELETE FROM album WHERE library = :library AND page = :after") suspend fun dropPageAlbums(library: String, after: String)

    @Transaction
    suspend fun replacePage(page: PageRow, albums: List<Album>, tracks: List<Track>) {
        dropPageAlbums(page.library, page.after)
        putAlbums(albums)
        putTracks(tracks)
        putPage(page)
    }

    @Transaction
    suspend fun removePage(library: String, after: String) {
        dropPageAlbums(library, after)
        dropPage(library, after)
    }

    // Browse
    @Query("SELECT * FROM album ORDER BY sortTitle, id") fun albums(): Flow<List<Album>>
    @Query("SELECT * FROM album ORDER BY addedMs DESC, id LIMIT :limit") fun added(limit: Int): Flow<List<Album>>
    @Query("SELECT * FROM album WHERE id = :id") fun album(id: String): Flow<Album?>
    @Query("SELECT * FROM album WHERE id = :id") suspend fun albumNow(id: String): Album?
    @Query("SELECT * FROM album WHERE artist = :artist ORDER BY year IS NULL, year, sortTitle") fun artistAlbums(artist: String): Flow<List<Album>>
    // The cover is whichever of the artist's albums SQLite reads last.
    @Query("SELECT artist AS name, COUNT(*) AS albums, id AS coverAlbum, library AS coverLibrary FROM album GROUP BY artist ORDER BY artist COLLATE NOCASE")
    fun artists(): Flow<List<Artist>>
    @Query("$SONG WHERE t.albumId = :album ORDER BY t.idx") fun albumSongs(album: String): Flow<List<Song>>
    @Query("$SONG WHERE t.albumId = :album ORDER BY t.idx") suspend fun albumSongsNow(album: String): List<Song>
    @Query("$SONG WHERE a.artist = :artist ORDER BY a.year IS NULL, a.year, a.sortTitle, t.idx") suspend fun artistSongs(artist: String): List<Song>
    @Query("$SONG WHERE t.id = :id") suspend fun song(id: String): Song?
    @Query("$SONG WHERE t.id IN (:ids)") suspend fun songs(ids: List<String>): List<Song>
    @Query("$SONG ORDER BY t.sortTitle, t.id") fun songPages(): androidx.paging.PagingSource<Int, Song>
    @Query("$SONG WHERE (t.sortTitle, t.id) >= (:title, :id) ORDER BY t.sortTitle, t.id LIMIT :limit") suspend fun songsFrom(title: String, id: String, limit: Int): List<Song>
    @Query("$SONG ORDER BY RANDOM() LIMIT :limit") suspend fun randomSongs(limit: Int): List<Song>
    @Query("SELECT id, albumId, version FROM track") suspend fun versions(): List<Version>
    @Query("SELECT COUNT(*) FROM track") fun trackCount(): Flow<Int>

    // Search: the pattern is escaped by the caller
    @Query("SELECT * FROM album WHERE title LIKE :like ESCAPE '\\' OR sortTitle LIKE :plain ESCAPE '\\' OR artist LIKE :like ESCAPE '\\' ORDER BY title LIKE :start ESCAPE '\\' DESC, sortTitle LIMIT 30")
    suspend fun findAlbums(like: String, plain: String, start: String): List<Album>
    @Query("SELECT artist AS name, COUNT(*) AS albums, id AS coverAlbum, library AS coverLibrary FROM album WHERE artist LIKE :like ESCAPE '\\' GROUP BY artist ORDER BY artist LIKE :start ESCAPE '\\' DESC, artist LIMIT 12")
    suspend fun findArtists(like: String, start: String): List<Artist>
    @Query("$SONG WHERE t.title LIKE :like ESCAPE '\\' OR t.sortTitle LIKE :plain ESCAPE '\\' ORDER BY t.title LIKE :start ESCAPE '\\' DESC, t.sortTitle LIMIT 50")
    suspend fun findSongs(like: String, plain: String, start: String): List<Song>

    // Home
    @Query("SELECT a.*, r.trackId, r.positionMs, t.title AS trackTitle, t.idx AS trackIdx FROM resume r JOIN album a ON a.id = r.albumId LEFT JOIN track t ON t.id = r.trackId WHERE r.finished = 0 ORDER BY r.atMs DESC LIMIT 50") fun unfinished(): Flow<List<ResumeAlbum>>
    @Query("SELECT * FROM resume WHERE albumId = :album") suspend fun resume(album: String): Resume?
    @Query("SELECT * FROM resume") suspend fun resumes(): List<Resume>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putResumes(rows: List<Resume>)
    /** Write [rows], worked out from [seen], except where listening has moved on since. */
    @Transaction
    suspend fun mergeInto(seen: List<Resume>, rows: List<Resume>) {
        val then = seen.associateBy { it.albumId }
        val now = resumes().associateBy { it.albumId }
        putResumes(rows.filter { now[it.albumId] == then[it.albumId] })
    }
    @Query("SELECT a.* FROM recent r JOIN album a ON a.id = r.albumId ORDER BY r.atMs DESC LIMIT 30") fun recent(): Flow<List<Album>>
    // Not an upsert: Android 8 to 10 ship a SQLite without ON CONFLICT DO UPDATE.
    @Query("INSERT OR REPLACE INTO recent(albumId, atMs) VALUES(:album, MAX(:at, COALESCE((SELECT atMs FROM recent WHERE albumId = :album), 0)))") suspend fun played(album: String, at: Long)
    @Query("SELECT a.* FROM rediscover r JOIN album a ON a.id = r.albumId ORDER BY r.idx") fun rediscover(): Flow<List<Album>>
    @Query("DELETE FROM rediscover") suspend fun clearRediscover()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putRediscover(rows: List<Rediscover>)
    @Transaction
    suspend fun replaceRediscover(rows: List<Rediscover>) { clearRediscover(); putRediscover(rows) }

    // Reports
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putEvent(event: Event)
    @Query("SELECT * FROM event ORDER BY atMs, id LIMIT :limit") suspend fun events(limit: Int): List<Event>
    // By time too: a progress row replaced while its older self was in flight must stay.
    @Query("DELETE FROM event WHERE id = :id AND atMs = :at") suspend fun dropEvent(id: String, at: Long)
    @Query("SELECT COUNT(*) FROM event") fun eventCount(): Flow<Int>

    // Queue
    @Query("SELECT * FROM queue ORDER BY idx") suspend fun queue(): List<QueueRow>
    @Query("DELETE FROM queue") suspend fun clearQueue()
    @Insert suspend fun putQueue(rows: List<QueueRow>)
    @Transaction
    suspend fun replaceQueue(rows: List<QueueRow>) { clearQueue(); putQueue(rows) }

    // Downloads
    @Query("SELECT * FROM pin") fun pins(): Flow<List<Pin>>
    @Query("SELECT * FROM pin") suspend fun pinsNow(): List<Pin>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun pin(pins: List<Pin>)
    @Query("DELETE FROM pin WHERE albumId IN (:albums)") suspend fun unpin(albums: List<String>)
    @Query("SELECT a.* FROM pin p JOIN album a ON a.id = p.albumId ORDER BY a.artist COLLATE NOCASE, a.year") fun pinnedAlbums(): Flow<List<Album>>
}

@Database(
    entities = [Album::class, Track::class, PageRow::class, Resume::class, Recent::class, Rediscover::class, Event::class, QueueRow::class, Pin::class],
    version = 1,
)
abstract class KahaDb : RoomDatabase() {
    abstract fun dao(): KahaDao

    companion object {
        fun open(context: Context) = Room.databaseBuilder(context, KahaDb::class.java, "kaha.db").build()
    }
}
