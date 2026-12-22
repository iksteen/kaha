package org.thegraveyard.kaha.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.data.Album
import org.thegraveyard.kaha.data.Artist
import org.thegraveyard.kaha.data.Song
import org.thegraveyard.kaha.data.sortKey
import org.thegraveyard.kaha.play.Request
import org.thegraveyard.kaha.play.Tree

@Composable
fun LibraryScreen(first: Int) {
    val tabs = listOf("Artists", "Albums", "Songs", "Downloads")
    val pager = rememberPagerState(first) { tabs.size }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        PrimaryTabRow(pager.currentPage, containerColor = Sea.bg) {
            tabs.forEachIndexed { i, name -> Tab(pager.currentPage == i, { scope.launch { pager.animateScrollToPage(i) } }, text = { Line(name, MaterialTheme.typography.labelLarge) }) }
        }
        HorizontalPager(pager, Modifier.weight(1f), verticalAlignment = Alignment.Top) {
            when (it) {
                0 -> Artists()
                1 -> Albums()
                2 -> Songs()
                else -> DownloadList()
            }
        }
    }
}

@Composable
private fun NothingHere(offline: Boolean) =
    if (offline) Empty("Nothing on this phone yet", "Download albums while connected to have them here") else Empty("Nothing here yet", "The library is still being read")

@Composable
private fun Artists() {
    val app = LocalKaha.current
    val offline by app.offline.collectAsStateWithLifecycle()
    val all by remember { app.dao.artists() }.collectAsStateWithLifecycle(null)
    val albums by remember { app.dao.albums() }.collectAsStateWithLifecycle(emptyList())
    val list = remember(all, albums, offline) {
        val o = offline
        val shown = if (o == null) all else albums.filter { it.id in o.albums }.mapTo(mutableSetOf()) { it.artist }.let { names -> all?.filter { it.name in names } }
        shown?.sortedBy { sortKey(it.name) }
    } ?: return
    if (list.isEmpty()) return NothingHere(offline != null)
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Row {
        LazyColumn(Modifier.weight(1f), state, PaddingValues(vertical = 8.dp)) { items(list, { it.name }) { ArtistRow(it) } }
        Letters(remember(list) { starts(list.map { sortKey(it.name) }) }) { scope.launch { state.scrollToItem(it) } }
    }
}

@Composable
private fun ArtistRow(artist: Artist) {
    val go = LocalGo.current
    Row(
        Modifier.fillMaxWidth().clickable { go(ArtistRoute(artist.name)) }.padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Cover(artist.coverLibrary, artist.coverAlbum, Modifier.size(48.dp).clip(CircleShape))
        Column {
            Line(artist.name, MaterialTheme.typography.bodyLarge)
            Line(count(artist.albums, "album"), MaterialTheme.typography.bodySmall, color = Sea.dim)
        }
    }
}

@Composable
private fun Albums() {
    val app = LocalKaha.current
    val offline by app.offline.collectAsStateWithLifecycle()
    val all by remember { app.dao.albums() }.collectAsStateWithLifecycle(null)
    val list = remember(all, offline) { offline?.let { o -> all?.filter { it.id in o.albums } } ?: all } ?: return
    if (list.isEmpty()) return NothingHere(offline != null)
    val state = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    Row {
        LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.weight(1f), state, PagePadding) { items(list, { it.id }) { AlbumCard(it) } }
        Letters(remember(list) { starts(list.map { it.sortTitle }) }) { scope.launch { state.scrollToItem(it) } }
    }
}

@Composable
private fun Songs() {
    val app = LocalKaha.current
    val remote = LocalRemote.current
    val offline by app.offline.collectAsStateWithLifecycle()
    val now by remote.now.collectAsStateWithLifecycle()
    val held = offline
    if (held != null) {
        val songs by produceState<List<Song>?>(null, held) { value = app.tree.byTitle(held.tracks) }
        val list = songs ?: return
        if (list.isEmpty()) return NothingHere(true)
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            items(list, { it.track.id }) { SongRow(it, now.item?.mediaId == it.track.id) { remote.play(Request.SongsFrom(it.track.id)) } }
        }
        return
    }
    val pages = remember { Pager(PagingConfig(100)) { app.dao.songPages() }.flow }.collectAsLazyPagingItems()
    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
        items(pages.itemCount, pages.itemKey { it.track.id }) { i ->
            val song = pages[i]
            if (song == null) Box(Modifier.fillMaxWidth().padding(28.dp))
            else SongRow(song, now.item?.mediaId == song.track.id) { remote.play(Request.SongsFrom(song.track.id)) }
        }
    }
}

@Composable
private fun DownloadList() {
    val app = LocalKaha.current
    val go = LocalGo.current
    val pinned by remember { app.dao.pinnedAlbums() }.collectAsStateWithLifecycle(null)
    val states by app.downloads.albums.collectAsStateWithLifecycle()
    val total by app.downloads.bytes.collectAsStateWithLifecycle()
    val list = pinned ?: return
    if (list.isEmpty()) return Empty("No downloads", "Use the download button on an album or artist to keep it on this phone")
    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${count(list.size, "album")} · ${bytes(total)}", Modifier.weight(1f), Sea.dim)
                if (states.values.any { it.failed != null }) TextButton({ app.downloads.retry() }) { Text("Retry failed") }
            }
        }
        items(list, { it.id }) { album ->
            Row(
                Modifier.fillMaxWidth().clickable { go(AlbumRoute(album.id)) }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) {
                Cover(album.library, album.id, Modifier.size(52.dp), 4.dp)
                Column(Modifier.weight(1f)) {
                    Line(album.title, MaterialTheme.typography.bodyLarge)
                    val s = states[album.id]
                    val text = when {
                        s?.failed != null -> s.failed
                        s == null -> "Waiting"
                        s.complete -> "${album.artist} · ${s.quality?.label}"
                        else -> "${s.done} of ${s.total} tracks"
                    }
                    Line(text, MaterialTheme.typography.bodySmall, color = if (s?.failed != null) Sea.warn else Sea.dim)
                }
                DownloadButton(listOf(album))
            }
        }
    }
}

/** Keeps albums on the phone, shows how far along they are, and lets them go. */
@Composable
fun DownloadButton(albums: List<Album>) {
    val app = LocalKaha.current
    val pins by remember { app.dao.pins() }.collectAsStateWithLifecycle(emptyList())
    val states by app.downloads.albums.collectAsStateWithLifecycle()
    val options by app.settings.options.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    if (albums.isEmpty()) return
    val ids = albums.map { it.id }
    val pinned = remember(pins) { pins.mapTo(mutableSetOf()) { it.albumId } }.containsAll(ids)
    val mine = ids.mapNotNull { states[it] }
    IconButton({
        if (pinned) asking = true
        else {
            // Without it the downloads run just the same, only unseen.
            if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            app.scope.launch { app.downloads.pin(ids, options.download) }
        }
    }) {
        when {
            !pinned -> Icon(Icons.Rounded.Download, "Download", tint = Sea.dim)
            mine.any { it.failed != null } -> Icon(Icons.Rounded.ErrorOutline, "Download failed", tint = Sea.warn)
            mine.size == ids.size && mine.all { it.complete } -> Icon(Icons.Rounded.DownloadDone, "Downloaded", tint = Sea.teal)
            else -> CircularProgressIndicator({ mine.sumOf { it.fraction.toDouble() }.toFloat() / ids.size }, Modifier.size(22.dp), Sea.teal, 3.dp, Sea.line)
        }
    }
    if (asking) AlertDialog(
        { asking = false },
        title = { Text(if (albums.size == 1) "Remove this download?" else "Remove ${albums.size} downloads?") },
        text = { Text("The music stays on the hub.") },
        confirmButton = { TextButton({ asking = false; app.scope.launch { app.downloads.unpin(ids) } }) { Text("Remove") } },
        dismissButton = { TextButton({ asking = false }) { Text("Keep") } },
    )
}

@Composable
fun AlbumScreen(id: String) {
    val app = LocalKaha.current
    val remote = LocalRemote.current
    val go = LocalGo.current
    val album by remember(id) { app.dao.album(id) }.collectAsStateWithLifecycle(null)
    val songs by remember(id) { app.dao.albumSongs(id) }.collectAsStateWithLifecycle(emptyList())
    val unfinished by remember { app.dao.unfinished() }.collectAsStateWithLifecycle(emptyList())
    val offline by app.offline.collectAsStateWithLifecycle()
    val now by remote.now.collectAsStateWithLifecycle()
    val a = album ?: return
    val at = unfinished.firstOrNull { it.album.id == id && it.trackIdx != null }
    val discs = songs.mapNotNull { it.track.disc }.distinct().size > 1
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.fillMaxWidth().padding(20.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Cover(a.library, a.id, Modifier.fillMaxWidth(0.72f), 10.dp, full = true)
                Text(a.title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Text(a.artist, Modifier.clip(CircleShape).clickable { go(ArtistRoute(a.artist)) }.padding(horizontal = 12.dp, vertical = 4.dp), Sea.teal, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(a.year?.toString(), count(a.trackCount, "track"), span(a.durationMs), a.genres.ifBlank { null }).joinToString(" · "), color = Sea.dim, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    DownloadButton(listOf(a))
                    Button({ remote.play(if (at != null) Request.ResumeAlbum(id) else Request.AlbumFrom(id)) }) {
                        Icon(Icons.Rounded.PlayArrow, null)
                        Text(if (at != null) "Continue at ${at.trackIdx!! + 1}, ${clock(at.positionMs)}" else "Play", Modifier.padding(start = 6.dp))
                    }
                    IconButton({ remote.play(Request.ShuffleAlbum(id)) }) { Icon(Icons.Rounded.Shuffle, "Shuffle", tint = Sea.dim) }
                    More(
                        listOfNotNull(
                            ("Start over" to { remote.play(Request.AlbumFrom(id)); Unit }).takeIf { at != null },
                            "Play next" to { remote.next(Request.AlbumFrom(id)); Unit },
                            "Add to queue" to { remote.enqueue(Request.AlbumFrom(id)); Unit },
                        ),
                    )
                }
            }
        }
        songs.forEachIndexed { i, song ->
            val disc = song.track.disc
            if (discs && disc != songs.getOrNull(i - 1)?.track?.disc) item(key = "disc$i") {
                Text("Disc ${disc ?: "?"}", Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp), Sea.dim, style = MaterialTheme.typography.titleSmall)
            }
            item(key = song.track.id) {
                SongRow(song, now.item?.mediaId == song.track.id, showCover = false, playable = offline?.let { song.track.id in it.tracks } != false) {
                    remote.play(Request.AlbumFrom(id, song.track.id))
                }
            }
        }
    }
}

@Composable
fun ArtistScreen(name: String) {
    val app = LocalKaha.current
    val remote = LocalRemote.current
    val offline by app.offline.collectAsStateWithLifecycle()
    val all by remember(name) { app.dao.artistAlbums(name) }.collectAsStateWithLifecycle(emptyList())
    val albums = offline?.let { o -> all.filter { it.id in o.albums } } ?: all
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PagePadding) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(horizontal = 4.dp, vertical = 16.dp)) {
                Text(name, style = MaterialTheme.typography.headlineMedium)
                Text("${count(albums.size, "album")} · ${span(albums.sumOf { it.durationMs })}", color = Sea.dim)
                Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Button({ remote.play(Request.ArtistAll(name)) }) { Icon(Icons.Rounded.PlayArrow, null); Text("Play", Modifier.padding(start = 6.dp)) }
                    IconButton({ remote.play(Request.ArtistAll(name, shuffle = true)) }) { Icon(Icons.Rounded.Shuffle, "Shuffle", tint = Sea.dim) }
                    DownloadButton(all)
                }
            }
        }
        items(albums, { it.id }) { AlbumCard(it) }
    }
}

@Composable
fun SearchScreen() {
    val app = LocalKaha.current
    val remote = LocalRemote.current
    var query by rememberSaveable { mutableStateOf("") }
    val offline by app.offline.collectAsStateWithLifecycle()
    val now by remote.now.collectAsStateWithLifecycle()
    var found by remember { mutableStateOf<Tree.Found?>(null) }
    LaunchedEffect(query, offline) {
        delay(120)
        found = if (query.isBlank()) null else app.tree.find(query)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(16.dp), placeholder = { Text("Artists, albums, songs") }, singleLine = true,
            shape = CircleShape, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear") } },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        )
        val f = found ?: return@Column
        if (f.isEmpty) return@Column Empty("No matches", if (offline != null) "Only music on this phone is searched while offline" else "Nothing in the library is called that")
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(f.artists, { "a" + it.name }) { ArtistRow(it) }
            if (f.albums.isNotEmpty()) item {
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PagePadding) { items(f.albums, { it.id }) { AlbumCard(it, Modifier.size(140.dp, 200.dp)) } }
            }
            items(f.songs, { "s" + it.track.id }) { SongRow(it, now.item?.mediaId == it.track.id) { remote.play(Request.OneTrack(it.track.id)) } }
        }
    }
}
