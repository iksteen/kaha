package org.thegraveyard.kaha.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Authenticator
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

@Serializable data class LibraryDto(val id: String, val name: String, @SerialName("media_type") val mediaType: String)

@Serializable data class GainDto(
    @SerialName("track_gain_db") val trackGain: Float? = null,
    @SerialName("track_peak") val trackPeak: Float? = null,
    @SerialName("album_gain_db") val albumGain: Float? = null,
    @SerialName("album_peak") val albumPeak: Float? = null,
)

@Serializable data class TrackDto(
    val id: String,
    val disc: Int? = null,
    val track: Int? = null,
    val title: String,
    val artist: String? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val version: String,
    val size: Long,
    val codec: String? = null,
    @SerialName("sample_rate") val sampleRate: Int? = null,
    val channels: Int? = null,
    @SerialName("replay_gain") val gain: GainDto? = null,
)

@Serializable data class AlbumDto(
    val id: String,
    val title: String,
    val artist: String? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    @SerialName("added_ms") val addedMs: Long? = null,
    val tracks: List<TrackDto>,
)

@Serializable data class AlbumPageDto(val albums: List<AlbumDto>, val next: String? = null)

/** The index is an option of the hub's search, which answers by library. */
@Serializable private data class IndexDto(val libraries: List<IndexedDto>)
@Serializable private data class IndexedDto(val albums: AlbumPageDto)

@Serializable data class ResumeDto(
    @SerialName("track_id") val trackId: String,
    @SerialName("position_ms") val positionMs: Long,
    @SerialName("at_ms") val atMs: Long,
)
@Serializable data class FeedAlbumDto(
    val album: AlbumDto,
    val resume: ResumeDto? = null,
    @SerialName("played_ms") val playedMs: Long? = null,
)
@Serializable private data class FeedDto(val albums: List<FeedAlbumDto>)

@Serializable private data class TokenDto(
    @SerialName("access_token") val access: String,
    @SerialName("refresh_token") val refresh: String,
)
@Serializable private data class ErrorDto(val code: String, val message: String)
@Serializable private data class BootstrapDto(@SerialName("setup_required") val setupRequired: Boolean)

/** The hub said no. [message] is its own sentence, fit to show. */
class HubError(val status: Int, val code: String, message: String) : IOException(message) {
    /** Said in the hub's own form, not by some other server in its place. */
    val fromHub get() = !code.startsWith("http_")
}

/** One page, or null when the copy held under the ETag is still right. */
class Page(val etag: String?, val body: AlbumPageDto?)

val kahaJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

class Hub(private val session: Session, base: OkHttpClient = OkHttpClient()) {
    private val plain = base.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Signs every request, and refreshes the token once when it has expired. */
    val http: OkHttpClient = plain.newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            val address = addressOf(request.url)
            val response = chain.proceed(signed(request))
            if (address == null || session.proven(address)) return@addInterceptor response
            if (response.request.url == request.url) return@addInterceptor response.also { if (it.isSuccessful) session.prove(address) }
            // Nobody has followed this address to its end yet, and what was
            // redirected arrived without its token, or as a GET.
            val settled = try { sameHubNow(address) } catch (_: IOException) { return@addInterceptor response }
            response.close()
            session.prove(address, settled)
            chain.proceed(signed(request.newBuilder().url(settled + request.url.toString().removePrefix(address)).build()))
        }
        .authenticator(Refresh())
        .build()

    /**
     * For audio. A seek past what the hub has encoded waits for the encoder,
     * which takes some twenty seconds to reach the end of an hour-long track.
     */
    val audio: OkHttpClient = http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()

    /**
     * The token goes to the hub and nowhere a redirect might lead. Either
     * address will do: the phone can change networks behind a request.
     */
    private fun addressOf(url: HttpUrl) = session.addresses.firstOrNull { url.toString().startsWith(it) }

    private fun signed(request: Request): Request {
        val token = session.tokens?.access
        return if (token == null || addressOf(request.url) == null) request
        else request.newBuilder().header("Authorization", "Bearer $token").build()
    }

    fun url(path: String): HttpUrl.Builder {
        val base = session.baseUrl ?: throw HubError(401, "signed_out", "Not signed in")
        return base.toHttpUrl().newBuilder().addPathSegments(path)
    }

    /**
     * Refresh tokens rotate on use, so requests failing together must share
     * one refresh: the second to try would present a spent token and end a
     * session that was fine.
     */
    @Synchronized private fun refresh(failed: String?, base: String): Tokens {
        val now = session.tokens ?: throw HubError(401, "signed_out", "Not signed in")
        if (now.access != failed) return now
        val body = buildJsonObject { put("client", "api"); put("refresh_token", now.refresh) }
        return call<TokenDto>(plain, post((base + "api/v1/auth/refresh").toHttpUrl(), body))
            .let { Tokens(it.access, it.refresh) }.also { session.tokens = it }
    }

    private inner class Refresh : Authenticator {
        override fun authenticate(route: okhttp3.Route?, response: Response): Request? {
            if (response.priorResponse != null || addressOf(response.request.url) == null) return null
            val failed = response.request.header("Authorization")?.removePrefix("Bearer ")
            val base = session.baseUrl ?: return null
            val fresh = try {
                refresh(failed, base)
            } catch (e: HubError) {
                // Only the hub's verdict on the token signs out. A hub having
                // a bad moment, or no network, says nothing of it; nor does
                // whatever else lives at a home address or a mistyped one.
                if (e.status in 400..499 && e.fromHub && session.proven(base)) session.tokens = null
                return null
            } catch (_: IOException) {
                return null
            }
            return response.request.newBuilder().header("Authorization", "Bearer ${fresh.access}").build()
        }
    }

    private fun post(url: HttpUrl, body: JsonObject) =
        Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).build()

    private inline fun <reified T> call(client: OkHttpClient, request: Request): T =
        client.newCall(request).execute().use { kahaJson.decodeFromString<T>(it.checked().body.string()) }

    private suspend inline fun <reified T> get(url: HttpUrl): T =
        runInterruptible(Dispatchers.IO) { call<T>(http, Request.Builder().url(url).build()) }

    /**
     * The hub's address behind [typed]. Redirects are followed here once: a
     * login POST that is redirected arrives as a GET, and a signed request
     * loses its token on the way.
     */
    private fun find(typed: String): String {
        val given = (address(typed) ?: throw HubError(0, "bad_address", "That is not a web address")).toHttpUrl()
        return plain.newCall(
            Request.Builder().url(given.newBuilder().addPathSegments("api/v1/bootstrap").build()).build(),
        ).execute().use { response ->
            val state = try {
                kahaJson.decodeFromString<BootstrapDto>(response.checked().body.string())
            } catch (_: IllegalArgumentException) {
                throw HubError(0, "not_kahawai", "There is no Kahawai hub at that address")
            }
            if (state.setupRequired) {
                throw HubError(503, "setup_required", "This hub has no administrator yet. Set it up first")
            }
            response.request.url.toString().removeSuffix("api/v1/bootstrap")
        }
    }

    /** Find the hub behind [address] and sign in. Nothing is kept on failure. */
    suspend fun signIn(address: String, user: String, password: String): Pair<String, Tokens> =
        runInterruptible(Dispatchers.IO) {
            val base = find(address)
            val body = buildJsonObject { put("client", "api"); put("username", user); put("password", password) }
            val tokens = call<TokenDto>(plain, post((base + "api/v1/auth/token").toHttpUrl(), body))
            base to Tokens(tokens.access, tokens.refresh)
        }

    /**
     * Another address for the hub this phone is signed in to. A hub that does
     * not know the sign-in is a different one, and says nothing about ours.
     */
    suspend fun sameHub(address: String): String = runInterruptible(Dispatchers.IO) { sameHubNow(address) }

    private fun sameHubNow(address: String): String {
        val base = find(address)
        fun accepts(access: String?) = plain.newCall(
            Request.Builder().url(base + "api/v1/catalogue/libraries").header("Authorization", "Bearer $access").build(),
        ).execute().use { if (it.code == 401) false else { it.checked(); true } }
        val held = session.tokens?.access
        val known = accepts(held) || try {
            accepts(refresh(held, base).access)
        } catch (e: HubError) {
            if (e.status !in 400..499) throw e
            false
        }
        if (!known) throw HubError(401, "another_hub", "A Kahawai hub answers there, but it does not know this sign-in. Is it the same one?")
        return base
    }

    suspend fun musicLibraries(): List<LibraryDto> =
        get<List<LibraryDto>>(url("api/v1/catalogue/libraries").build()).filter { it.mediaType == "music" }

    suspend fun albums(library: String, after: String, etag: String?): Page = runInterruptible(Dispatchers.IO) {
        val url = url("api/v1/catalogue/search").addQueryParameter("libraries", library)
            .addQueryParameter("kinds", "items").addQueryParameter("include", "tracks")
            .addQueryParameter("sort", "id").addQueryParameter("limit", "100")
        if (after.isNotEmpty()) url.addQueryParameter("after", after)
        val request = Request.Builder().url(url.build())
        etag?.let { request.header("If-None-Match", it) }
        http.newCall(request.build()).execute().use {
            if (it.code == 304) Page(etag, null)
            else Page(it.checked().header("ETag"), kahaJson.decodeFromString<IndexDto>(it.body.string()).libraries.single().albums)
        }
    }

    private suspend fun feed(kind: String, limit: Int, offset: Int = 0, seed: String? = null, unheardFirst: Boolean = false): List<FeedAlbumDto> {
        val url = url("api/v1/catalogue/feeds").addQueryParameter("kind", kind)
            .addQueryParameter("limit", "$limit").addQueryParameter("offset", "$offset")
        seed?.let { url.addQueryParameter("seed", it) }
        if (unheardFirst) url.addQueryParameter("unheard_first", "true")
        return get<FeedDto>(url.build()).albums
    }

    /** All of them: an album left out would be taken for one the hub let go. */
    suspend fun unfinished(): List<FeedAlbumDto> = buildList {
        do {
            val more = feed("continue-listening", FEED_PAGE, size)
            addAll(more)
        } while (more.size == FEED_PAGE)
    }

    suspend fun recent(): List<FeedAlbumDto> = feed("recently-played", 30)

    suspend fun rediscover(seed: String, unheardFirst: Boolean): List<FeedAlbumDto> =
        feed("rediscover", 20, seed = seed, unheardFirst = unheardFirst)

    suspend fun report(client: String, events: List<JsonObject>) = runInterruptible(Dispatchers.IO) {
        val body = buildJsonObject { put("client_id", client); put("events", kotlinx.serialization.json.JsonArray(events)) }
        http.newCall(post(url("api/v1/playback/listening-events").build(), body)).execute().use { it.checked() }
        Unit
    }

    suspend fun signOut(refresh: String) = runInterruptible(Dispatchers.IO) {
        val body = buildJsonObject { put("client", "api"); put("refresh_token", refresh) }
        http.newCall(post(url("api/v1/auth/logout").build(), body)).execute().close()
    }

    /** A cover's bytes, or null when the album has none. [size] is one the hub names; null is the original. */
    fun cover(library: String, album: String, size: String?): ByteArray? {
        val url = url("api/v1/catalogue/libraries").addPathSegment(library).addPathSegment("items")
            .addPathSegment(album).addPathSegment("artwork")
        size?.let { url.addQueryParameter("size", it) }
        return http.newCall(Request.Builder().url(url.build()).build()).execute().use {
            if (it.code == 404) null else it.checked().body.bytes()
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        /** What was typed, as an address paths can follow. Null when nothing could be asked there. */
        fun address(typed: String): String? = typed.trim().let { if ("://" in it) it else "http://$it" }.toHttpUrlOrNull()
            ?.newBuilder()?.query(null)?.fragment(null)?.build()?.toString()?.let { if (it.endsWith('/')) it else "$it/" }

        /** The most one page of a feed may hold. */
        const val FEED_PAGE = 200

        fun Response.checked(): Response {
            if (isSuccessful) return this
            throw refusal(code, runCatching { body.string() }.getOrDefault(""))
        }

        fun refusal(status: Int, body: String): HubError {
            val error = runCatching { kahaJson.decodeFromString<ErrorDto>(body) }.getOrNull()
            return HubError(status, error?.code ?: "http_$status", error?.message ?: "The hub answered $status")
        }
    }
}
