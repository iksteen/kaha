package org.thegraveyard.kaha.data

import android.content.Context
import androidx.core.content.edit
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What to ask the hub for, best first. */
enum class Quality(val param: String, val label: String) {
    ORIGINAL("original", "Original"),
    K320("320", "Opus 320 kbit/s"),
    K256("256", "Opus 256 kbit/s"),
    K192("192", "Opus 192 kbit/s"),
    K128("128", "Opus 128 kbit/s"),
    K96("96", "Opus 96 kbit/s");

    fun atLeast(other: Quality) = ordinal <= other.ordinal

    companion object {
        fun of(param: String?) = entries.firstOrNull { it.param == param }
    }
}

enum class Gain(val label: String) { ALBUM("Album"), TRACK("Track"), OFF("Off") }

data class Options(
    val wifi: Quality = Quality.ORIGINAL,
    val mobile: Quality = Quality.K192,
    val download: Quality = Quality.K256,
    val gain: Gain = Gain.ALBUM,
    val cacheMb: Int = 2048,
    val downloadOnMobile: Boolean = false,
    val offline: Boolean = false,
)

/**
 * Who this is to the hub, and the order things happened in here. Clocks are
 * wrong and get set right; a count only goes up.
 */
interface Client {
    val id: String
    fun next(): Long
}

class Settings(context: Context) : Client {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _options = MutableStateFlow(read())
    val options: StateFlow<Options> = _options

    /** Where the queue was, beside the rows that say what it was. */
    var queueIndex: Int
        get() = prefs.getInt("queue_index", 0)
        set(v) = prefs.edit { putInt("queue_index", v) }
    var queuePosition: Long
        get() = prefs.getLong("queue_position", 0)
        set(v) = prefs.edit { putLong("queue_position", v) }

    /** Which installation reports listening, and how many reports it has numbered. */
    override val id: String by lazy {
        prefs.getString("client_id", null)
            ?: UUID.randomUUID().toString().also { prefs.edit(commit = true) { putString("client_id", it) } }
    }
    // On disk before it is used: a number given twice is a report the hub drops.
    @Synchronized override fun next(): Long =
        (prefs.getLong("client_seq", 0) + 1).also { prefs.edit(commit = true) { putLong("client_seq", it) } }

    fun update(change: (Options) -> Options) {
        val o = change(_options.value)
        prefs.edit {
            putString("wifi", o.wifi.param)
            putString("mobile", o.mobile.param)
            putString("download", o.download.param)
            putString("gain", o.gain.name)
            putInt("cache_mb", o.cacheMb)
            putBoolean("download_on_mobile", o.downloadOnMobile)
            putBoolean("offline", o.offline)
        }
        _options.value = o
    }

    private fun read() = Options().let { d ->
        Options(
            Quality.of(prefs.getString("wifi", null)) ?: d.wifi,
            Quality.of(prefs.getString("mobile", null)) ?: d.mobile,
            Quality.of(prefs.getString("download", null)) ?: d.download,
            Gain.entries.firstOrNull { it.name == prefs.getString("gain", null) } ?: d.gain,
            prefs.getInt("cache_mb", d.cacheMb),
            prefs.getBoolean("download_on_mobile", d.downloadOnMobile),
            prefs.getBoolean("offline", d.offline),
        )
    }
}
