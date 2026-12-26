package org.thegraveyard.kaha

import java.io.IOException
import java.net.ConnectException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.thegraveyard.kaha.data.Gain
import org.thegraveyard.kaha.data.HubError
import org.thegraveyard.kaha.data.Library
import org.thegraveyard.kaha.data.Options
import org.thegraveyard.kaha.data.Quality
import org.thegraveyard.kaha.data.Resume
import org.thegraveyard.kaha.data.likeEscape
import org.thegraveyard.kaha.data.mergeResumes
import org.thegraveyard.kaha.data.sortKey
import org.thegraveyard.kaha.play.Heard
import org.thegraveyard.kaha.play.Listening
import org.thegraveyard.kaha.play.Network
import org.thegraveyard.kaha.play.NotAvailableOffline
import org.thegraveyard.kaha.play.Request
import org.thegraveyard.kaha.play.TrackChanged
import org.thegraveyard.kaha.play.answered
import org.thegraveyard.kaha.play.gainFactor
import org.thegraveyard.kaha.play.pick

class RulesTest {
    // Which copy

    private val options = Options(wifi = Quality.ORIGINAL, mobile = Quality.K192)

    @Test fun `each network has its own quality`() {
        assertEquals(Quality.ORIGINAL, pick(Network.UNMETERED, options, null, emptySet()))
        assertEquals(Quality.K192, pick(Network.METERED, options, null, emptySet()))
    }

    @Test fun `a download serves only when it is no worse than streaming`() {
        assertEquals(Quality.K256, pick(Network.METERED, options, Quality.K256, emptySet()))
        assertEquals(Quality.K192, pick(Network.METERED, options, Quality.K192, emptySet()))
        assertEquals(Quality.K192, pick(Network.METERED, options, Quality.K128, emptySet()))
        assertEquals(Quality.ORIGINAL, pick(Network.UNMETERED, options, Quality.K320, emptySet()))
    }

    @Test fun `without a connection the best copy held plays, or none`() {
        assertEquals(Quality.K128, pick(Network.NONE, options, Quality.K128, emptySet()))
        assertEquals(Quality.ORIGINAL, pick(Network.NONE, options, Quality.K128, setOf(Quality.ORIGINAL, Quality.K96)))
        assertNull(pick(Network.NONE, options, null, emptySet()))
        assertNull(pick(Network.UNMETERED, options.copy(offline = true), null, emptySet()))
    }

    // Listening

    private val plays = mutableListOf<String>()
    private val places = mutableListOf<Triple<String, Long, Boolean>>()
    private val listening = Listening({ plays += it.track }, { h, at, end -> places += Triple(h.track, at, end) })
    private fun song(n: Int, album: String = "A", last: Boolean = false, asAlbum: Boolean = true) = Heard("$album$n", album, 100_000, last, asAlbum)
    private fun listen(h: Heard, from: Long, until: Long) = (from + 1000..until step 1000).forEach { listening.tick(h, it, 1000) }

    @Test fun `a play is counted once, at ninety percent`() {
        listen(song(1), 0, 89_000)
        assertTrue(plays.isEmpty())
        listen(song(1), 89_000, 100_000)
        listening.completed(song(1), 0)
        assertEquals(listOf("A1"), plays)
    }

    @Test fun `a repeated track counts again`() {
        repeat(2) { listen(song(1), 0, 99_000); listening.completed(song(1), 1000) }
        assertEquals(listOf("A1", "A1"), plays)
    }

    @Test fun `a track shorter than a tick still counts when it completes`() {
        listening.completed(song(1).copy(durationMs = 700), 700)
        assertEquals(listOf("A1"), plays)
    }

    @Test fun `resting past the mark while paused is not a play`() {
        listening.tick(song(1), 95_000, 0)
        assertTrue(plays.isEmpty())
    }

    @Test fun `an album keeps its place after thirty seconds across tracks`() {
        listen(song(1), 80_000, 100_000)
        assertTrue(places.isEmpty())
        listen(song(2), 0, 10_000)
        assertEquals(listOf(Triple("A2", 10_000L, false)), places)
    }

    @Test fun `a seek is not listening`() {
        listening.tick(song(1), 70_000, 1000)
        assertTrue(places.isEmpty())
    }

    @Test fun `another album starts its own thirty seconds`() {
        listen(song(1), 0, 40_000)
        places.clear()
        listen(song(1, "B"), 0, 29_000)
        assertTrue(places.isEmpty())
    }

    @Test fun `picked and shuffled tracks leave the album's place alone`() {
        listen(song(1, asAlbum = false), 0, 60_000)
        assertTrue(places.isEmpty())
    }

    @Test fun `an album is finished by the end of its last track only`() {
        listen(song(1), 0, 100_000)
        assertTrue(places.none { it.third })
        listen(song(2, last = true), 0, 89_000)
        assertTrue(places.none { it.third })
        listening.completed(song(2, last = true), 1000)
        assertTrue(places.last().third)
    }

    // Two accounts of where an album was left

    private fun at(album: String, ms: Long, time: Long, finished: Boolean = false) = Resume(album, "t", ms, time, finished)

    @Test fun `the newest place wins`() {
        assertEquals(listOf(at("A", 9, 20)), mergeResumes(listOf(at("A", 1, 10)), listOf(at("A", 9, 20)), emptySet()))
        assertTrue(mergeResumes(listOf(at("A", 1, 30)), listOf(at("A", 9, 20)), emptySet()).isEmpty())
    }

    @Test fun `an album finished elsewhere leaves, unless this phone has news`() {
        assertEquals(listOf(at("A", 1, 10, true)), mergeResumes(listOf(at("A", 1, 10)), emptyList(), emptySet()))
        assertTrue(mergeResumes(listOf(at("A", 1, 10)), emptyList(), setOf("A")).isEmpty())
    }

    @Test fun `an album finished here stays finished until the hub hears`() {
        assertTrue(mergeResumes(listOf(at("A", 1, 30, true)), listOf(at("A", 1, 20)), setOf("A")).isEmpty())
    }

    // Gain

    @Test fun `gain follows the mode and falls back to what there is`() {
        fun g(mode: Gain, track: Float?, album: Float?) = gainFactor(mode, track, 0.1f, album, 0.1f)
        assertEquals(0.501f, g(Gain.TRACK, -6f, -12f), 0.001f)
        assertEquals(0.251f, g(Gain.ALBUM, -6f, -12f), 0.001f)
        assertEquals(0.501f, g(Gain.ALBUM, -6f, null), 0.001f)
        assertEquals(1f, g(Gain.OFF, -6f, -12f), 0f)
        assertEquals(1f, g(Gain.ALBUM, null, null), 0f)
    }

    @Test fun `gain never clips`() {
        assertEquals(1.25f, gainFactor(Gain.TRACK, 12f, 0.8f, null, null), 0.001f)
        assertEquals(1f, gainFactor(Gain.TRACK, 12f, null, null, null), 0f)
    }

    // Words

    @Test fun `a failure is told by the cause that means something`() {
        val refused = IOException("Source error", ConnectException("failed to connect to /10.0.0.1").apply { initCause(RuntimeException("ECONNREFUSED")) })
        assertEquals("Can't reach the hub", Library.readable(refused))
        assertEquals("No such track", Library.readable(IOException("Source error", HubError(404, "not_found", "no such track"))))
        assertEquals("Not available offline", Library.readable(IOException("Source error", NotAvailableOffline(true))))
    }

    @Test fun `only an answer ends the trying`() {
        fun final(e: IOException, tries: Int = 1) = answered(IOException("Source error", e), tries)
        assertFalse(final(ConnectException("no VPN yet"), 50))
        assertFalse(final(NotAvailableOffline(chosen = false), 50))
        assertTrue(final(NotAvailableOffline(chosen = true)))
        assertTrue(final(TrackChanged()))
        assertTrue(final(HubError(404, "not_found", "no such track")))
        assertFalse(final(HubError(502, "bad_gateway", "restarting"), 2))
        assertTrue(final(HubError(502, "bad_gateway", "gone"), 3))
    }

    // Names

    @Test fun `requests survive being written as an ID`() {
        val odd = "child1:AC/DC %2F é:t:u:1"
        listOf(
            Request.AlbumFrom(odd), Request.AlbumFrom(odd, odd), Request.ResumeAlbum(odd), Request.ShuffleAlbum(odd),
            Request.ArtistAll(odd), Request.ArtistAll(odd, true), Request.OneTrack(odd), Request.SongsFrom(odd), Request.ShuffleAll,
        ).forEach { assertEquals(it, Request.parse(it.id)) }
        assertNull(Request.parse("child1:01ABC:t:u:1"))
    }

    @Test fun `titles file without their article, case or accents`() {
        assertEquals("glass", sortKey("The Glass"))
        assertEquals("agaetis byrjun", sortKey("Ágætis byrjun".replace("æ", "ae")))
        assertEquals("the", sortKey("The"))
        assertEquals("100\\%\\_\\\\", likeEscape(" 100%_\\ "))
    }
}
