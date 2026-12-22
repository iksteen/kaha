package org.thegraveyard.kaha.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import coil3.compose.SubcomposeAsyncImage
import org.thegraveyard.kaha.Covers
import org.thegraveyard.kaha.Kaha
import org.thegraveyard.kaha.R
import org.thegraveyard.kaha.data.Album
import org.thegraveyard.kaha.data.Song
import org.thegraveyard.kaha.play.Request

val LocalKaha = staticCompositionLocalOf<Kaha> { error("no app") }
val LocalRemote = staticCompositionLocalOf<Remote> { error("no player") }
val LocalGo = staticCompositionLocalOf<(Any) -> Unit> { error("no navigation") }

fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun span(ms: Long): String {
    val minutes = (ms + 30_000) / 60_000
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
}

fun count(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"

fun bytes(n: Long) = when {
    n >= 1_000_000_000 -> "%.1f GB".format(n / 1e9)
    else -> "%.0f MB".format(n / 1e6)
}

@Composable
fun Cover(library: String, album: String, modifier: Modifier = Modifier, corner: Dp = 6.dp, full: Boolean = false) {
    SubcomposeAsyncImage(
        model = Covers.uri(library, album, full).toString(), contentDescription = null,
        modifier = modifier.aspectRatio(1f).clip(RoundedCornerShape(corner)).background(Sea.raised),
        error = {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Image(painterResource(R.drawable.mark), null, Modifier.fillMaxSize(0.5f), alpha = 0.35f)
            }
        },
    )
}

@Composable
fun Line(text: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    Text(text, modifier, color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
fun AlbumCard(album: Album, modifier: Modifier = Modifier) {
    val go = LocalGo.current
    Column(modifier.clip(RoundedCornerShape(8.dp)).clickable { go(AlbumRoute(album.id)) }.padding(4.dp)) {
        Cover(album.library, album.id, Modifier.fillMaxWidth())
        Line(album.title, MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        Line(album.artist, MaterialTheme.typography.bodySmall, color = Sea.dim)
    }
}

/** What can be done with a thing besides playing it. */
@Composable
fun More(actions: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = Sea.dim) }
        DropdownMenu(open, { open = false }) {
            actions.forEach { (name, act) -> DropdownMenuItem({ Text(name) }, { open = false; act() }) }
        }
    }
}

@Composable
fun SongRow(song: Song, current: Boolean, showCover: Boolean = true, playable: Boolean = true, onClick: () -> Unit) {
    val remote = LocalRemote.current
    val go = LocalGo.current
    val t = song.track
    val one = Request.OneTrack(t.id)
    val fade = if (playable) 1f else 0.4f
    Row(
        Modifier.fillMaxWidth().combinedClickable(enabled = playable, onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        if (showCover) Cover(t.library, t.albumId, Modifier.size(44.dp), 4.dp)
        else Text(t.number?.toString() ?: "·", Modifier.width(24.dp), Sea.dim.copy(alpha = fade), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
        Column(Modifier.weight(1f)) {
            Line(t.title, MaterialTheme.typography.bodyLarge, color = (if (current) Sea.sand else Sea.text).copy(alpha = fade))
            val under = if (showCover) "${t.artist} · ${song.albumTitle}" else t.artist.takeIf { it != song.albumArtist }
            if (under != null) Line(under, MaterialTheme.typography.bodySmall, color = Sea.dim.copy(alpha = fade))
        }
        Text(clock(t.durationMs), color = Sea.dim.copy(alpha = fade), style = MaterialTheme.typography.bodySmall)
        More(
            listOfNotNull(
                "Play next" to { remote.next(one); Unit },
                "Add to queue" to { remote.enqueue(one); Unit },
                ("Go to album" to { go(AlbumRoute(t.albumId)) }).takeIf { showCover },
                "Go to artist" to { go(ArtistRoute(song.albumArtist)) },
            ),
        )
    }
}

@Composable
fun Empty(title: String, detail: String, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxSize().padding(40.dp), Arrangement.Center, Alignment.CenterHorizontally,
) {
    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text(detail, Modifier.padding(top = 8.dp), Sea.dim, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

/** Letters down the edge of a long list. [starts] is where each one begins. */
@Composable
fun Letters(starts: List<Pair<String, Int>>, jump: (Int) -> Unit) {
    if (starts.size < 5) return
    // A shortcut for a finger; a screen reader has the list itself.
    Column(
        Modifier.fillMaxHeight().width(24.dp).clearAndSetSemantics {}.pointerInput(starts) {
            detectVerticalDragGestures(
                onDragStart = { jump(starts[(it.y / size.height * starts.size).toInt().coerceIn(starts.indices)].second) },
            ) { change, _ -> jump(starts[(change.position.y / size.height * starts.size).toInt().coerceIn(starts.indices)].second) }
        },
        Arrangement.SpaceEvenly, Alignment.CenterHorizontally,
    ) {
        starts.forEach { (letter, at) ->
            Text(letter, Modifier.clickable { jump(at) }, Sea.dim, style = MaterialTheme.typography.labelSmall)
        }
    }
}

fun starts(keys: List<String>): List<Pair<String, Int>> {
    val seen = LinkedHashMap<String, Int>()
    keys.forEachIndexed { i, k -> seen.putIfAbsent(k.firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() }?.toString() ?: "#", i) }
    return seen.toList()
}

val PagePadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
