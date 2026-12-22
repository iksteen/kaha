package org.thegraveyard.kaha

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.thegraveyard.kaha.data.Client
import org.thegraveyard.kaha.data.Event
import org.thegraveyard.kaha.data.Hub
import org.thegraveyard.kaha.data.KahaDb
import org.thegraveyard.kaha.data.Library
import org.thegraveyard.kaha.data.Session
import org.thegraveyard.kaha.data.Settings
import org.thegraveyard.kaha.data.Tokens

class LibraryTest {
    private val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, KahaDb::class.java).build()
    private val dao = db.dao()
    private val server = MockWebServer()
    private var clock = 1000L
    private val phone = object : Client {
        override val id = "phone"
        private var seq = 0L
        override fun next() = ++seq
    }
    private lateinit var library: Library

    /** Pages by cursor: album IDs, and the next cursor. */
    private var pages = mapOf("" to (listOf("A", "B") to "B"), "B" to (listOf("C") to null))
    private var unfinished = listOf<String>()
    private var whileListing: () -> Unit = {}
    private val sent = CopyOnWriteArrayList<Int>()
    private val reported = CopyOnWriteArrayList<String>()
    private var reports: (String) -> Int = { 204 }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/v1/catalogue/libraries" -> ok("""[{"id":"L","name":"Music","media_type":"music"},{"id":"F","name":"Film","media_type":"movies"}]""")
                "/api/v1/catalogue/search" -> {
                    assertEquals(listOf("L", "items", "tracks", "id"), listOf("libraries", "kinds", "include", "sort").map { request.url.queryParameter(it) })
                    val after = request.url.queryParameter("after").orEmpty()
                    val (ids, next) = pages.getValue(after)
                    val tag = "\"${ids.hashCode()}-$next\""
                    val code = if (request.headers["If-None-Match"] == tag) 304 else 200
                    sent += code
                    if (code == 304) MockResponse.Builder().code(304).build()
                    else ok("""{"libraries":[{"library":{"id":"L"},"albums":{"albums":[${ids.joinToString { album(it) }}],"next":${next?.let { "\"$it\"" }}}}]}""", tag)
                }
                "/api/v1/catalogue/feeds" -> {
                    val offset = request.url.queryParameter("offset")!!.toInt()
                    val limit = request.url.queryParameter("limit")!!.toInt()
                    if (request.url.queryParameter("kind") != "continue-listening") ok("""{"albums":[]}""")
                    else {
                        whileListing()
                        ok("""{"albums":[${unfinished.drop(offset).take(limit).joinToString()}]}""")
                    }
                }
                "/api/v1/playback/listening-events" -> {
                    val body = request.body!!.utf8()
                    val code = reports(body)
                    if (code == 204) reported += body
                    if (code == 204) MockResponse.Builder().code(204).build()
                    else MockResponse.Builder().code(code).body("""{"code":"bad","message":"no"}""").build()
                }
                else -> MockResponse.Builder().code(404).build()
            }
        }
        server.start()
        val session = object : Session {
            override val baseUrl = server.url("/").toString()
            override var tokens: Tokens? = Tokens("a", "r")
        }
        library = Library(Hub(session), dao, phone) { clock++ }
    }

    @After fun stop() { server.close(); db.close() }

    private fun ok(body: String, tag: String? = null) = MockResponse.Builder().body(body).apply { tag?.let { addHeader("ETag", it) } }.build()
    private fun album(id: String) = """{"id":"$id","title":"The $id","tracks":[{"id":"$id:1","title":"One","version":"v","size":1},{"id":"$id:2","title":"Two","version":"v","size":1}]}"""
    private suspend fun albums() = dao.albums().first().map { it.id }

    @Test fun an_unchanged_library_is_not_sent_again() = runBlocking {
        assertTrue(library.sync())
        assertEquals(listOf("A", "B", "C"), albums())
        assertTrue(library.sync())
        assertEquals(listOf(200, 200, 304, 304), sent)
        assertEquals(listOf("A", "B", "C"), albums())
        assertEquals(6, dao.trackCount().first())
    }

    @Test fun albums_that_moved_between_pages_stay_and_removed_ones_go() = runBlocking {
        library.sync()
        pages = mapOf("" to (listOf("B", "D") to null))
        library.sync()
        assertEquals(listOf("B", "D"), albums())
        assertEquals(4, dao.trackCount().first())
    }

    @Test fun a_place_kept_while_the_hub_answers_is_not_lost() = runBlocking {
        library.sync()
        library.reached("A", "A:1", 5, false)
        library.send()
        // Heard, and delivered, after the hub worked out its answer.
        whileListing = { runBlocking { library.reached("A", "A:2", 9, false); library.reached("B", "B:1", 7, false); library.send() } }
        library.sync()
        assertEquals(listOf("B" to 7L, "A" to 9L), dao.unfinished().first().map { it.album.id to it.positionMs })
    }

    @Test fun an_album_finished_elsewhere_leaves_continue() = runBlocking {
        library.sync()
        library.reached("A", "A:1", 5, false)
        library.sync()
        assertTrue(dao.unfinished().first().isEmpty())
    }

    @Test fun a_long_continue_list_is_read_to_its_end() = runBlocking {
        library.sync()
        fun left(id: String) = """{"album":${album(id)},"resume":{"track_id":"$id:1","position_ms":5,"at_ms":1}}"""
        unfinished = List(Hub.FEED_PAGE) { left("x$it") } + left("C")
        library.sync()
        assertEquals(listOf("C"), dao.unfinished().first().map { it.album.id })
    }

    @Test fun a_dismissal_replaces_the_progress_still_waiting() = runBlocking {
        library.sync()
        library.reached("A", "A:1", 5, false)
        library.dismiss("A")
        assertTrue(dao.unfinished().first().isEmpty())
        library.send()
        assertEquals("""{"client_id":"phone","events":[{"seq":2,"type":"dismiss","album_id":"A","at_ms":${clock - 1}}]}""", reported.single())
    }

    /** What an update finds waiting from before reports were numbered. */
    @Test fun an_unnumbered_report_goes_first() = runBlocking {
        dao.putEvent(Event("progress:A", 1, """{"type":"progress","track_id":"A:1","position_ms":5,"at_ms":1,"finished":false}"""))
        library.send()
        assertTrue(reported.single(), "\"seq\":0" in reported.single())
    }

    @Test fun a_number_is_never_given_twice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = Settings(context)
        val given = List(3) { before.next() }
        val after = Settings(context)
        assertEquals(before.id, after.id)
        assertTrue(after.next() > given.last())
        assertEquals(given.sorted().distinct(), given)
    }

    @Test fun reports_wait_for_the_hub_and_arrive_once() = runBlocking {
        library.sync()
        library.heard(dao.albumSongsNow("A")[0].track)
        repeat(3) { library.reached("A", "A:1", it.toLong(), false) }
        reports = { 503 }
        assertFalse(library.sync())
        reports = { 204 }
        library.send()
        library.send()
        assertEquals(1, reported.size)
        // One play, and of the three places only the last.
        assertEquals(1, Regex("\"type\":\"play\"").findAll(reported[0]).count())
        assertEquals(1, Regex("\"type\":\"progress\"").findAll(reported[0]).count())
        assertTrue(reported[0].contains("\"position_ms\":2"))
    }

    @Test fun a_report_the_hub_refuses_does_not_hold_up_the_rest() = runBlocking {
        library.sync()
        library.heard(dao.albumSongsNow("A")[0].track)
        library.heard(dao.albumSongsNow("B")[0].track)
        reports = { if ("A:1" in it) 400 else 204 }
        library.send()
        assertEquals(1, reported.size)
        assertEquals(0, dao.eventCount().first())
    }
}
