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
import org.thegraveyard.kaha.data.Session
import org.thegraveyard.kaha.data.Tokens

class HubTest {
    private val server = MockWebServer()
    private val session = object : Session {
        override var baseUrl: String? = null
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

    @Test fun `something that is not a hub is named as such`() {
        val e = assertThrows(HubError::class.java) { runBlocking { Hub(session).signIn(server.url("/web").toString(), "u", "p") } }
        assertEquals("not_kahawai", e.code)
        assertThrows(IOException::class.java) { runBlocking { Hub(session).signIn("http://", "u", "p") } }
    }
}
