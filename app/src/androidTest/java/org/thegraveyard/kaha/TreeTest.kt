package org.thegraveyard.kaha

import androidx.media3.common.C
import androidx.media3.session.MediaConstants
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.thegraveyard.kaha.data.AlbumDto
import org.thegraveyard.kaha.data.KahaDb
import org.thegraveyard.kaha.data.PageRow
import org.thegraveyard.kaha.data.Resume
import org.thegraveyard.kaha.data.TrackDto
import org.thegraveyard.kaha.data.rows
import org.thegraveyard.kaha.play.Items.asAlbum
import org.thegraveyard.kaha.play.Request
import org.thegraveyard.kaha.play.Tree

class TreeTest {
    private val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, KahaDb::class.java).build()
    private var offline: Offline? = null
    private val tree = Tree(db.dao()) { offline }

    @Before fun fill() = runBlocking {
        val rows = listOf(album("k1", "Unbroken", "Kestrel"), album("k2", "Short Cuts", "Kestrel"), album("o", "Ótta", "Sólstafir"), album("n", "1984", "Van Halen"))
            .map { it.rows("L", "") }
        db.dao().replacePage(PageRow("L", "", null, null), rows.map { it.first }, rows.flatMap { it.second })
    }

    @After fun close() = db.close()

    private fun album(id: String, title: String, artist: String) = AlbumDto(id, title, artist, 2000, addedMs = 1, tracks = (1..3).map { TrackDto("$id:$it", 1, it, "$title $it", durationMs = 60_000, version = "v", size = 1) })
    private suspend fun ids(request: Request) = tree.resolve(request).let { r -> r.mediaItems.map { it.mediaId } to r.startIndex }
    private suspend fun titles(parent: String) = tree.children(parent)!!.map { it.mediaMetadata.title.toString() }

    @Test fun a_car_gets_four_tabs_and_lists_by_letter() = runBlocking {
        assertEquals(listOf("Home", "Artists", "Albums", "Downloads"), titles(Tree.ROOT))
        assertEquals(listOf("#", "O", "S", "U"), titles(Tree.ALBUMS))
        assertEquals(listOf("Ótta"), titles("albums/O"))
        val kestrel = tree.children("artists/K")!!.single()
        assertEquals(listOf("Shuffle all", "Short Cuts", "Unbroken"), titles(kestrel.mediaId))
        assertEquals(null, tree.children("nowhere"))
    }

    @Test fun home_groups_its_rows() = runBlocking {
        db.dao().putResumes(listOf(Resume("k1", "k1:2", 7000, 5, false), Resume("k2", "k2:1", 1, 6, true)))
        val home = tree.children(Tree.HOME)!!
        assertEquals("Continue listening", home[0].mediaMetadata.extras!!.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE))
        assertEquals(Request.ResumeAlbum("k1"), Request.parse(home[0].mediaId))
        assertEquals("Recently added", home[1].mediaMetadata.extras!!.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE))
    }

    @Test fun an_album_resumes_where_it_was_left() = runBlocking {
        db.dao().putResumes(listOf(Resume("k1", "k1:2", 7000, 5, false)))
        val r = tree.resolve(Request.ResumeAlbum("k1"))
        assertEquals(1 to 7000L, r.startIndex to r.startPositionMs)
        assertTrue(r.mediaItems.all { it.asAlbum })
        // The track it stopped at is gone, or it was finished: from the top.
        db.dao().putResumes(listOf(Resume("k1", "gone", 7000, 6, false)))
        assertEquals(0 to C.TIME_UNSET, tree.resolve(Request.ResumeAlbum("k1")).let { it.startIndex to it.startPositionMs })
        db.dao().putResumes(listOf(Resume("k1", "k1:3", 7000, 7, true)))
        assertEquals(0, tree.resolve(Request.ResumeAlbum("k1")).startIndex)
    }

    @Test fun requests_become_queues() = runBlocking {
        assertEquals(listOf("k1:1", "k1:2", "k1:3") to 1, ids(Request.AlbumFrom("k1", "k1:2")))
        assertEquals(listOf("o:3") to 0, ids(Request.OneTrack("o:3")))
        assertEquals(6, ids(Request.ArtistAll("Kestrel")).first.size)
        assertEquals(listOf("k1:2", "k1:3") to 0, ids(Request.SongsFrom("k1:2")))
        val shuffled = tree.resolve(Request.ShuffleAlbum("k1")).mediaItems
        assertEquals(setOf("k1:1", "k1:2", "k1:3"), shuffled.map { it.mediaId }.toSet())
        assertTrue(shuffled.none { it.asAlbum })
    }

    @Test fun offline_offers_and_queues_only_what_is_held() = runBlocking {
        offline = Offline(setOf("k1:1", "k1:3"), setOf("k1"))
        assertEquals(listOf("U"), titles(Tree.ALBUMS))
        assertEquals(listOf("k1:1", "k1:3") to 0, ids(Request.AlbumFrom("k1")))
        assertTrue(tree.find("ótta").isEmpty)
        // One asked for by name stays, to fail in words rather than play another.
        assertEquals(listOf("k1:1", "k1:2", "k1:3") to 1, ids(Request.AlbumFrom("k1", "k1:2")))
    }

    @Test fun spoken_names_find_the_closest_thing() = runBlocking {
        assertEquals(Request.ArtistAll("Kestrel", shuffle = true), tree.spoken("kestrel"))
        assertEquals(Request.AlbumFrom("o"), tree.spoken("otta"))
        assertEquals(Request.OneTrack("k1:2"), tree.spoken("Unbroken 2"))
        assertEquals(Request.AlbumFrom("k2"), tree.spoken("short cut"))
        assertEquals(Request.ShuffleAll, tree.spoken(" "))
        assertThrows(java.io.IOException::class.java) { runBlocking { tree.spoken("100%") } }
        Unit
    }
}
