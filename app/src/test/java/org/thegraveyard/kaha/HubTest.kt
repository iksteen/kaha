package org.thegraveyard.kaha

import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.thegraveyard.kaha.data.Hub
import org.thegraveyard.kaha.data.HubError
import org.thegraveyard.kaha.data.Names
import org.thegraveyard.kaha.data.Session
import org.thegraveyard.kaha.data.Tokens

class HubTest {
    private val server = MockWebServer()
    private val session = object : Session {
        override var baseUrl: String? = null
        var other: String? = null
        override val addresses get() = listOfNotNull(baseUrl, other)
        val unproven = mutableSetOf<String>()
        override fun proven(address: String) = address !in unproven
        override fun prove(address: String, settled: String) {
            unproven -= address
            if (baseUrl == address) baseUrl = settled
        }
        @Volatile override var tokens: Tokens? = Tokens("old", "r1")
    }
    private val refreshes = AtomicInteger()
    private var refreshAnswer = 200

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/v1/auth/refresh" -> {
                    refreshes.incrementAndGet()
                    Thread.sleep(50)
                    if (refreshAnswer == 200) json("""{"access_token":"new","refresh_token":"r2","expires_in":900}""")
                    else json("""{"code":"invalid_refresh","message":"no"}""", refreshAnswer)
                }
                "/moved/api/v1/bootstrap" -> MockResponse.Builder().code(302).addHeader("Location", "/hub/api/v1/bootstrap").build()
                "/hub/api/v1/bootstrap" -> json("""{"setup_required":false}""")
                "/hub/api/v1/auth/token" -> json("""{"access_token":"a","refresh_token":"r","expires_in":900}""")
                "/web/api/v1/bootstrap" -> json("<html>")
                "/api/v1/catalogue/feeds" -> json("""{"albums":[]}""")
                else -> if (request.headers["Authorization"] == "Bearer new") json("[]") else json("""{"code":"unauthorized","message":"no"}""", 401)
            }
        }
        server.start()
        session.baseUrl = server.url("/").toString()
    }

    @After fun stop() = server.close()

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).body(body).build()
    private fun get(hub: Hub) = hub.http.newCall(Request.Builder().url(server.url("/thing")).build()).execute().use { it.code }

    @Test fun `requests that expire together share one refresh`() {
        val hub = Hub(session)
        val pool = Executors.newFixedThreadPool(6)
        val codes = (1..6).map { pool.submit<Int> { get(hub) } }.map { it.get() }
        pool.shutdown()
        assertEquals(List(6) { 200 }, codes)
        assertEquals(1, refreshes.get())
        assertEquals(Tokens("new", "r2"), session.tokens)
    }

    @Test fun `only a refused refresh signs out`() {
        val hub = Hub(session)
        refreshAnswer = 503
        assertEquals(401, get(hub))
        assertNotNull(session.tokens)
        refreshAnswer = 401
        assertEquals(401, get(hub))
        assertNull(session.tokens)
    }

    @Test fun `the token is not sent to another host`() {
        val other = MockWebServer().apply { enqueue(json("[]")); start() }
        Hub(session).http.newCall(Request.Builder().url(other.url("/")).build()).execute().close()
        assertNull(other.takeRequest().headers["Authorization"])
        other.close()
    }

    @Test fun `signing in settles on the address behind a redirect`() = runBlocking {
        val (url, tokens) = Hub(session).signIn(server.url("/moved/").toString(), "u", "p")
        assertEquals(server.url("/hub/").toString(), url)
        assertEquals(Tokens("a", "r"), tokens)
    }

    @Test fun `only the dice ask for unheard albums first`() = runBlocking {
        val hub = Hub(session)
        hub.rediscover("2027-01-02", unheardFirst = false)
        hub.rediscover("rolled", unheardFirst = true)
        val asked = List(2) { server.takeRequest().url }
        assertEquals(listOf("2027-01-02", "rolled"), asked.map { it.queryParameter("seed") })
        assertEquals(listOf(null, "true"), asked.map { it.queryParameter("unheard_first") })
    }

    @Test fun `something that is not a hub is named as such`() {
        val e = assertThrows(HubError::class.java) { runBlocking { Hub(session).signIn(server.url("/web").toString(), "u", "p") } }
        assertEquals("not_kahawai", e.code)
        assertThrows(IOException::class.java) { runBlocking { Hub(session).signIn("http://", "u", "p") } }
    }

    /** A server that knows [good] and trades [spent] for it, as the hub's other address would. */
    private fun another(good: String?, spent: String? = null) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/v1/bootstrap" -> json("""{"setup_required":false}""")
                "/api/v1/auth/refresh" ->
                    if (spent != null && spent in request.body!!.utf8()) json("""{"access_token":"$good","refresh_token":"r2","expires_in":900}""")
                    else json("""{"code":"invalid_refresh","message":"no"}""", 401)
                else -> if (request.headers["Authorization"] == "Bearer $good") json("[]") else json("""{"code":"unauthorized","message":"no"}""", 401)
            }
        }
        start()
    }

    @Test fun `requests go where the hub is now, signed at either address`() {
        val home = another("old")
        val hub = Hub(session)
        session.other = home.url("/").toString()
        // Built at home, sent when the phone had already left.
        val request = Request.Builder().url(home.url("/thing")).build()
        assertEquals(200, hub.http.newCall(request).execute().use { it.code })
        session.other = session.baseUrl.also { session.baseUrl = session.other }
        assertEquals(home.port, hub.url("api").build().port)
        home.close()
    }

    @Test fun `another address is kept only when the same hub answers there`() = runBlocking {
        val hub = Hub(session)
        val same = another("old")
        assertEquals(same.url("/").toString(), hub.sameHub("localhost:${same.port}").replace("127.0.0.1", "localhost"))
        // Our access token is no older than its fifteen minutes, or it is.
        val later = another("new", spent = "r1")
        hub.sameHub(later.url("/").toString())
        assertEquals(Tokens("new", "r2"), session.tokens)
        val stranger = another(null)
        val e = assertThrows(HubError::class.java) { runBlocking { hub.sameHub(stranger.url("/").toString()) } }
        assertEquals("another_hub", e.code)
        assertEquals("not ours to end", Tokens("new", "r2"), session.tokens)
        listOf(same, later, stranger).forEach { it.close() }
    }

    @Test fun `a mistyped address does not sign out, and a good one is proven by use`() {
        val stranger = another(null)
        session.baseUrl = stranger.url("/").toString().also { session.unproven += it }
        val hub = Hub(session)
        assertEquals(401, hub.http.newCall(Request.Builder().url(stranger.url("/thing")).build()).execute().use { it.code })
        assertEquals(Tokens("old", "r1"), session.tokens)
        val good = another("old")
        session.baseUrl = good.url("/").toString().also { session.unproven += it }
        assertEquals(200, hub.http.newCall(Request.Builder().url(good.url("/thing")).build()).execute().use { it.code })
        assertEquals(true, session.proven(session.baseUrl!!))
        stranger.close(); good.close()
    }

    @Test fun `an address saved untested settles behind its redirect on first use`() = runBlocking {
        val real = another("old")
        val front = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    MockResponse.Builder().code(302).addHeader("Location", real.url(request.url.encodedPath).toString()).build()
            }
            start()
        }
        session.baseUrl = front.url("/").toString().also { session.unproven += it }
        // A redirected POST would arrive as a GET without its token.
        Hub(session).report("me", emptyList())
        assertEquals(real.url("/").toString(), session.baseUrl)
        val last = generateSequence { real.takeRequest(100, java.util.concurrent.TimeUnit.MILLISECONDS) }.last()
        assertEquals("POST /api/v1/playback/listening-events", "${last.method} ${last.url.encodedPath}")
        assertEquals("Bearer old", last.headers["Authorization"])
        real.close(); front.close()
    }

    @Test fun `whatever is typed becomes an address paths can follow`() {
        assertEquals("http://192.168.1.20:8420/", Hub.address(" 192.168.1.20:8420 "))
        assertEquals("https://example.org/hub/", Hub.address("https://example.org/hub?x=1"))
        assertNull(Hub.address("ftp://example.org"))
        assertNull(Hub.address("  "))
    }

    @Test fun `some other device at the address does not sign out`() {
        val router = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = json("<html>Log in to your router", 401)
            }
            start()
        }
        session.baseUrl = router.url("/").toString()
        Hub(session).http.newCall(Request.Builder().url(router.url("/thing")).build()).execute().close()
        assertNotNull(session.tokens)
        router.close()
    }

    @Test fun `a network keeps its name while it lasts`() {
        val names = Names<Int>()
        names.seen(1, Names.plain("\"Home\""))
        names.seen(1, Names.plain("<unknown ssid>"))
        assertEquals(setOf("Home"), names.known)
        names.lost(1)
        names.seen(2, null)
        assertEquals(emptySet<String>(), names.known)
        assertEquals("486f6d65", Names.plain("486f6d65"))
        assertNull(Names.plain("\"\""))
        assertNull(Names.plain(null))
    }
}
