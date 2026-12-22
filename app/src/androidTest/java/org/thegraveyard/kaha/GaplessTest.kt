package org.thegraveyard.kaha

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.thegraveyard.kaha.data.Hub
import org.thegraveyard.kaha.data.Quality
import org.thegraveyard.kaha.data.Session
import org.thegraveyard.kaha.data.Tokens
import org.thegraveyard.kaha.play.Audio
import org.thegraveyard.kaha.play.AudioSources
import org.thegraveyard.kaha.play.engine

/**
 * One sweep cut in three, played through Kaha's own player from a stand-in
 * hub. The files are the hub's: its FLAC, and what it encoded from that.
 */
class GaplessTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val joins = listOf(131077, 260011)
    private val total = 400000
    private val server = MockWebServer()
    private val dir = File(context.cacheDir, "gapless-${System.nanoTime()}")
    private lateinit var caches: List<SimpleCache>

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val original = request.url.queryParameter("quality") == "original"
                val bytes = assets.open("cut${request.url.pathSegments[6]}.${if (original) "flac" else "mp4"}").use { it.readBytes() }
                val from = request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
                return MockResponse.Builder().code(if (from > 0) 206 else 200).body(Buffer().write(bytes, from, bytes.size - from))
                    .addHeader("ETag", "\"v-x\"").addHeader("X-Kahawai-Audio", if (original) "original" else "opus-128")
                    .addHeader("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}").build()
            }
        }
        server.start()
        val media = StandaloneDatabaseProvider(context)
        caches = listOf("s", "d").map { SimpleCache(File(dir, it), NoOpCacheEvictor(), media) }
    }

    @After fun stop() {
        caches.forEach { it.release() }
        dir.deleteRecursively()
        server.close()
    }

    private class Tap : BaseAudioProcessor() {
        val heard = ByteArrayOutputStream()
        override fun onConfigure(format: AudioProcessor.AudioFormat) = format
        override fun queueInput(input: ByteBuffer) {
            if (!input.hasRemaining()) return
            val copy = ByteArray(input.remaining()).also { input.duplicate().get(it) }
            heard.write(copy)
            replaceOutputBuffer(input.remaining()).put(input).flip()
        }
    }

    /** Everything that came out, left channel, as samples. */
    private fun play(quality: Quality, gains: List<Float> = listOf(1f, 1f, 1f)): FloatArray {
        val url = server.url("/").toString()
        val session = object : Session {
            override val baseUrl = url
            override var tokens: Tokens? = Tokens("a", "r")
        }
        val sources = AudioSources(Hub(session), caches[0], caches[1]) { Audio("lib", it, "v", quality) }
        val tap = Tap()
        val done = CompletableFuture<Unit>()
        val main = InstrumentationRegistry.getInstrumentation()
        lateinit var player: Player
        main.runOnMainSync {
            player = engine(context, sources, { gains[it.mediaId.toInt() - 1] }, tap).apply {
                volume = 0f
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) done.complete(Unit) }
                    override fun onPlayerError(error: PlaybackException) { done.completeExceptionally(error) }
                })
                setMediaItems((1..3).map { MediaItem.Builder().setMediaId("$it").setUri("kaha://track").build() })
                prepare()
                play()
            }
        }
        try {
            done.get(40, TimeUnit.SECONDS)
        } finally {
            main.runOnMainSync { player.release() }
        }
        val pcm = ByteBuffer.wrap(tap.heard.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
        return FloatArray(pcm.limit() / 2) { pcm.get(it * 2) / 32768f }
    }

    /** What was cut up: a mono sweep at 0.3, spread over two channels at equal power. */
    private fun sweep(n: Int): Float {
        val t = n / 48000.0
        return (0.3 / sqrt(2.0) * kotlin.math.sin(2 * Math.PI * (200 * t + 40 * t * t))).toFloat()
    }

    @Test fun originals_join_to_the_sample_and_each_track_has_its_own_gain() {
        val gains = listOf(1f, 0.5f, 0.25f)
        val out = play(Quality.ORIGINAL, gains)
        assertEquals(total, out.size)
        val worst = out.indices.maxOf { n -> abs(out[n] - sweep(n) * gains[joins.count { n >= it }]) }
        assertTrue("off by $worst", worst < 3 / 32768f)
    }

    @Test fun transcodes_join_without_a_gap_or_a_click() {
        val out = play(Quality.K128)
        // After the last track ExoPlayer lets the codec's padding out, since
        // nothing follows for it to come between. Up to one 20 ms packet.
        assertTrue("${out.size} samples", out.size in total until total + 960)
        fun error(from: Int, until: Int) = sqrt((from until until).sumOf { (out[it] - sweep(it)).toDouble().let { e -> e * e } } / (until - from))
        val usual = error(20_000, 120_000)
        assertTrue("the sweep itself is off by $usual", usual < 0.02)
        for (join in joins) {
            val near = error(join - 480, join + 480)
            assertTrue("$near at the join against $usual elsewhere", near < 0.03)
        }
    }
}
