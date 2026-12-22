package org.thegraveyard.kaha.play

/** What is playing, as far as history cares. */
data class Heard(
    val track: String,
    val album: String,
    val durationMs: Long,
    val lastOfAlbum: Boolean,
    /** Played as part of its album, in order, rather than picked or shuffled. */
    val asAlbum: Boolean,
)

/**
 * Decides what listening is worth remembering.
 *
 * A track counts as played once, on reaching 90%, which is the hub's own rule
 * for its web player. An album's place is kept once 30 seconds of it have been
 * heard, so sampling an album does not put it in Continue. Only playing time
 * counts: a seek moves the position and not the clock.
 */
class Listening(private val played: (Heard) -> Unit, private val reached: (Heard, positionMs: Long, finished: Boolean) -> Unit) {
    private var track: Heard? = null
    private var counted = false
    private var album: String? = null
    private var albumMs = 0L

    /** [elapsedMs] of actual playback since the last tick ended at [positionMs]. */
    fun tick(now: Heard, positionMs: Long, elapsedMs: Long) {
        if (now.track != track?.track || now.album != track?.album) counted = false
        track = now
        if (now.album != album) {
            album = now.album
            albumMs = 0
        }
        albumMs += elapsedMs
        if (now.durationMs <= 0) return
        val most = now.durationMs * 9 / 10
        if (positionMs < most) {
            // Back at the start of a repeated track.
            if (positionMs < now.durationMs / 10) counted = false
        } else if (!counted && elapsedMs > 0) {
            counted = true
            played(now)
        }
        if (now.asAlbum && albumMs >= KEEP_AFTER_MS) {
            val end = maxOf(most, now.durationMs - TAIL_MS)
            reached(now, positionMs, now.lastOfAlbum && positionMs >= end)
        }
    }

    /** It ran to its end, which a tick may have been too late to see. */
    fun completed(ended: Heard, elapsedMs: Long) = tick(ended, ended.durationMs, maxOf(elapsedMs, 1))

    private companion object {
        const val KEEP_AFTER_MS = 30_000L
        const val TAIL_MS = 10_000L
    }
}
