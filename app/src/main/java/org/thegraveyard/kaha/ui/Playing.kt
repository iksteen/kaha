package org.thegraveyard.kaha.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlin.math.PI
import kotlin.math.sin
import org.thegraveyard.kaha.play.Audio
import org.thegraveyard.kaha.play.Items.albumId
import org.thegraveyard.kaha.play.Items.libraryId
import org.thegraveyard.kaha.play.Items.source
import org.thegraveyard.kaha.play.holdsWhole

@Composable
fun NowPlaying(close: () -> Unit) {
    val remote = LocalRemote.current
    val now by remote.now.collectAsStateWithLifecycle()
    val item = now.item
    if (item == null) return Empty("Nothing playing", "Pick an album to start", Modifier.clickable(onClick = close))
    val wide = LocalConfiguration.current.run { screenWidthDp > screenHeightDp }
    Column(Modifier.fillMaxSize().background(Sea.bg).safeDrawingPadding()) {
        IconButton(close, Modifier.padding(4.dp)) { Icon(Icons.Rounded.KeyboardArrowDown, "Close", Modifier.size(32.dp), Sea.dim) }
        Problem()
        if (wide) Row(Modifier.weight(1f).padding(horizontal = 24.dp), Arrangement.spacedBy(32.dp), Alignment.CenterVertically) {
            Cover(item.libraryId.orEmpty(), item.albumId.orEmpty(), Modifier.fillMaxHeight().padding(bottom = 24.dp), 12.dp, full = true)
            Controls(item, now, Modifier.weight(1f))
        } else Column(Modifier.weight(1f).padding(horizontal = 24.dp), Arrangement.SpaceEvenly) {
            Cover(item.libraryId.orEmpty(), item.albumId.orEmpty(), Modifier.fillMaxWidth(), 12.dp, full = true)
            Controls(item, now, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Controls(item: MediaItem, now: Now, modifier: Modifier) {
    val remote = LocalRemote.current
    val go = LocalGo.current
    val m = item.mediaMetadata
    Column(modifier, Arrangement.spacedBy(4.dp)) {
        Line(m.title?.toString().orEmpty(), MaterialTheme.typography.headlineSmall)
        Line(m.artist?.toString().orEmpty(), MaterialTheme.typography.titleMedium, color = Sea.dim)
        Line(m.albumTitle?.toString().orEmpty(), MaterialTheme.typography.bodyMedium, color = Sea.teal, modifier = Modifier.clip(CircleShape).clickable { item.albumId?.let { go(AlbumRoute(it)) } }.padding(vertical = 4.dp))
        Seek(now.playing)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButton({ remote.shuffle() }) { Icon(Icons.Rounded.Shuffle, if (now.shuffle) "Shuffle is on" else "Shuffle is off", tint = if (now.shuffle) Sea.sand else Sea.dim) }
            IconButton({ remote.skipBack() }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(38.dp)) }
            Box(Modifier.clip(CircleShape).background(Sea.teal).padding(4.dp)) { PlayPause(now, 40, Sea.bg) }
            IconButton({ remote.skipNext() }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipNext, "Next", Modifier.size(38.dp)) }
            IconButton({ remote.repeat() }) {
                val one = now.repeat == Player.REPEAT_MODE_ONE
                val name = if (one) "Repeating this track" else if (now.repeat == Player.REPEAT_MODE_ALL) "Repeating the queue" else "Repeat is off"
                Icon(if (one) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, name, tint = if (now.repeat == Player.REPEAT_MODE_OFF) Sea.dim else Sea.sand)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(delivered(item, now), Modifier.weight(1f), Sea.dim, style = MaterialTheme.typography.bodySmall)
            IconButton({ go(QueueRoute) }) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Queue", tint = Sea.dim) }
        }
    }
}

/** What is actually being heard, in the hub's words rather than the setting's. */
@Composable
private fun delivered(item: MediaItem, now: Now): String {
    val app = LocalKaha.current
    val chosen by app.chosen.collectAsStateWithLifecycle()
    val audio: Audio = chosen[item.mediaId] ?: return ""
    // The hub's answer arrives with the first bytes, after the choice is known.
    return remember(audio, now.playing, now.waiting) {
        val sent = app.sources.delivered(audio) ?: return@remember ""
        val what = if (sent == "original") item.source.ifEmpty { "Original" } else sent.removePrefix("opus-").let { "Opus $it kbit/s" }
        if (app.sources.downloads.holdsWhole(audio.key)) "$what · downloaded" else what
    }
}

/** The mark's wave: what has been heard ripples, what is to come lies flat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Seek(playing: Boolean) {
    val remote = LocalRemote.current
    val at = position(remote, if (playing) 250 else 1000)
    val length = remote.duration
    var held by remember { mutableStateOf<Float?>(null) }
    val value = held ?: if (length > 0) (at.toFloat() / length).coerceIn(0f, 1f) else 0f
    val shown = held?.let { (it * length).toLong() } ?: at
    Slider(
        value, { held = it }, Modifier.semantics { contentDescription = "Position"; stateDescription = "${clock(shown)} of ${clock(length)}" },
        enabled = length > 0,
        onValueChangeFinished = { held?.let { remote.seek((it * length).toLong()) }; held = null },
        thumb = { Box(Modifier.width(4.dp).height(26.dp).clip(CircleShape).background(Sea.sand)) },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                val x = size.width * state.value
                val mid = size.height / 2
                val gap = 7.dp.toPx()
                if (x + gap < size.width) drawLine(Sea.line, Offset(x + gap, mid), Offset(size.width, mid), 4.dp.toPx(), StrokeCap.Round)
                if (x - gap > 0) {
                    val wave = Path().apply {
                        moveTo(0f, mid)
                        var p = 0f
                        while (p < x - gap) {
                            lineTo(p, mid + sin(p / 30.dp.toPx() * 2 * PI).toFloat() * 4.dp.toPx())
                            p += 2f
                        }
                    }
                    drawPath(wave, Sea.sand, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                }
            }
        },
    )
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(clock(shown), color = Sea.dim, style = MaterialTheme.typography.bodySmall)
        Text(clock(length), color = Sea.dim, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun QueueScreen(close: () -> Unit) {
    val remote = LocalRemote.current
    val now by remote.now.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { list.scrollToItem((now.index - 1).coerceAtLeast(0)) }
    Column(Modifier.fillMaxSize().background(Sea.bg).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Rounded.KeyboardArrowDown, "Close", Modifier.size(32.dp), Sea.dim) }
            Text("Queue", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
            TextButton({ remote.clear(); close() }) { Text("Clear") }
        }
        LazyColumn(state = list) {
            itemsIndexed(now.queue) { i, item ->
                val here = i == now.index
                Row(
                    Modifier.fillMaxWidth().background(if (here) Sea.raised else Sea.bg).clickable { remote.jump(i) }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    Cover(item.libraryId.orEmpty(), item.albumId.orEmpty(), Modifier.size(44.dp), 4.dp)
                    Column(Modifier.weight(1f)) {
                        Line(item.mediaMetadata.title?.toString().orEmpty(), MaterialTheme.typography.bodyLarge, color = if (here) Sea.sand else Sea.text)
                        Line(item.mediaMetadata.artist?.toString().orEmpty(), MaterialTheme.typography.bodySmall, color = Sea.dim)
                    }
                    More(
                        listOfNotNull(
                            ("Play next" to { remote.move(i, if (i < now.index) now.index else now.index + 1); Unit }).takeIf { !here },
                            ("Move up" to { remote.move(i, i - 1); Unit }).takeIf { i > 0 },
                            ("Move down" to { remote.move(i, i + 1); Unit }).takeIf { i < now.queue.lastIndex },
                            "Remove" to { remote.remove(i); Unit },
                        ),
                    )
                }
            }
        }
    }
}
