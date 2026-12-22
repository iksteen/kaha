package org.thegraveyard.kaha.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.data.Album
import org.thegraveyard.kaha.data.Library
import org.thegraveyard.kaha.data.ResumeAlbum
import org.thegraveyard.kaha.data.SyncState
import org.thegraveyard.kaha.play.Request

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Home() {
    val app = LocalKaha.current
    val remote = LocalRemote.current
    val go = LocalGo.current
    val scope = rememberCoroutineScope()
    val unfinished by remember { app.dao.unfinished() }.collectAsStateWithLifecycle(null)
    val rediscover by remember { app.dao.rediscover() }.collectAsStateWithLifecycle(emptyList())
    val added by remember { app.dao.added(30) }.collectAsStateWithLifecycle(null)
    val recent by remember { app.dao.recent() }.collectAsStateWithLifecycle(emptyList())
    val state by app.library.state.collectAsStateWithLifecycle()
    val offline by app.offline.collectAsStateWithLifecycle()
    fun List<Album>.here() = offline?.let { o -> filter { it.id in o.albums } } ?: this

    PullToRefreshBox(state is SyncState.Running, { app.scope.launch { app.sync() } }, Modifier.fillMaxSize().statusBarsPadding()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Kaha", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                    IconButton({ remote.play(Request.ShuffleAll) }) { Icon(Icons.Rounded.Shuffle, "Shuffle everything", tint = Sea.dim) }
                    IconButton({ go(SettingsRoute) }) { Icon(Icons.Rounded.Settings, "Settings", tint = Sea.dim) }
                }
            }
            item {
                val note = when (val s = state) {
                    is SyncState.Failed -> s.message to Sea.warn
                    is SyncState.Running -> (if (s.albums > 0) "Reading the library: ${s.albums} albums" else null) to Sea.dim
                    SyncState.Idle -> (if (offline != null) "Offline. Showing what is on this phone" else null) to Sea.dim
                }
                note.first?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), note.second, style = MaterialTheme.typography.bodyMedium) }
            }
            val going = unfinished.orEmpty().let { all -> offline?.let { o -> all.filter { it.album.id in o.albums } } ?: all }
            if (going.isNotEmpty()) {
                item { Heading("Continue listening") }
                item {
                    LazyRow(state = fromStart(going[0].album.id), contentPadding = PagePadding, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(going, { it.album.id }) { ContinueCard(it) }
                    }
                }
            }
            shelf("Rediscover", rediscover.here()) {
                IconButton({
                    scope.launch {
                        try {
                            app.library.rediscover(UUID.randomUUID().toString())
                        } catch (e: IOException) {
                            app.problem.value = Library.readable(e)
                        }
                    }
                }, enabled = offline == null) { Icon(Icons.Rounded.Casino, "Pick others", tint = Sea.dim) }
            }
            shelf("Recently added", added.orEmpty().here())
            shelf("Recently played", recent.here())
            if (added?.here()?.isEmpty() == true && state !is SyncState.Running) {
                item {
                    if (offline != null) Empty("Nothing on this phone yet", "Download albums while connected to have them here")
                    else Empty("No music yet", "Pull down to read the library again")
                }
            }
        }
    }
}

@Composable
private fun Heading(title: String, action: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, top = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
    action()
}

/**
 * A list stays with what it shows when something arrives in front of it. Here
 * what arrives in front is the news, so a new [first] brings the row back.
 */
@Composable
private fun fromStart(first: String): LazyListState {
    val state = rememberLazyListState()
    var shown by rememberSaveable { mutableStateOf(first) }
    LaunchedEffect(first) {
        if (first != shown) state.scrollToItem(0)
        shown = first
    }
    return state
}

private fun androidx.compose.foundation.lazy.LazyListScope.shelf(title: String, albums: List<Album>, action: @Composable () -> Unit = {}) {
    if (albums.isEmpty()) return
    item { Heading(title, action) }
    item {
        LazyRow(state = fromStart(albums[0].id), contentPadding = PagePadding, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(albums, { it.id }) { AlbumCard(it, Modifier.width(148.dp)) }
        }
    }
}

/** Wider than the rest, for what matters here is the place and not the cover. */
@Composable
private fun ContinueCard(at: ResumeAlbum) {
    val app = LocalKaha.current
    val remote = LocalRemote.current
    val go = LocalGo.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.width(300.dp).clip(RoundedCornerShape(10.dp)).combinedClickable(
                onClickLabel = "Continue", onLongClickLabel = "More", onLongClick = { menu = true },
            ) { remote.play(Request.ResumeAlbum(at.album.id)) }.padding(4.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Cover(at.album.library, at.album.id, Modifier.size(92.dp))
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Line(at.album.title, MaterialTheme.typography.titleSmall)
                Line(at.album.artist, MaterialTheme.typography.bodySmall, color = Sea.dim)
                val idx = at.trackIdx
                Line(listOfNotNull(at.trackTitle, clock(at.positionMs)).joinToString(" · "), MaterialTheme.typography.bodySmall, color = Sea.sand)
                if (idx != null) LinearProgressIndicator(
                    { (idx.toFloat() / at.album.trackCount).coerceIn(0.02f, 1f) },
                    Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp), Sea.sand, Sea.line, drawStopIndicator = {},
                )
            }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Go to album") }, { menu = false; go(AlbumRoute(at.album.id)) })
            DropdownMenuItem({ Text("Start over") }, { menu = false; remote.play(Request.AlbumFrom(at.album.id)) })
            DropdownMenuItem({ Text("Remove from Continue") }, {
                menu = false
                scope.launch { app.library.dismiss(at.album.id); app.deliver() }
            })
        }
    }
}
