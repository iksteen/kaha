package org.thegraveyard.kaha.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import org.thegraveyard.kaha.play.Items.albumId
import org.thegraveyard.kaha.play.Items.libraryId

@Serializable data object HomeRoute
@Serializable data class LibraryRoute(val tab: Int = 0)
@Serializable data object SearchRoute
@Serializable data object SettingsRoute
@Serializable data object AddressesRoute
@Serializable data object PlayingRoute
@Serializable data object QueueRoute
@Serializable data class AlbumRoute(val id: String)
@Serializable data class ArtistRoute(val name: String)

private val TABS = listOf(
    Triple(HomeRoute, Icons.Rounded.Home, "Home"),
    Triple(LibraryRoute(), Icons.Rounded.LibraryMusic, "Library"),
    Triple(SearchRoute, Icons.Rounded.Search, "Search"),
)

@Composable
fun App(wanted: MutableStateFlow<String?>) {
    val app = LocalKaha.current
    val signedIn by app.session.signedIn.collectAsStateWithLifecycle()
    if (!signedIn) return SignIn()

    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val here = entry?.destination
    val go: (Any) -> Unit = { nav.navigate(it) { launchSingleTop = true } }
    val screen by wanted.collectAsStateWithLifecycle()
    LaunchedEffect(screen) {
        when (screen) {
            "playing" -> go(PlayingRoute)
            "downloads" -> go(LibraryRoute(3))
        }
        wanted.value = null
    }
    /** The tab that whatever is on screen was opened from. */
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(here) {
        val root = TABS.indexOfFirst { (route) -> here?.hasRoute(route::class) == true }
        if (root >= 0) tab = root
    }
    val full = here?.hasRoute<PlayingRoute>() == true || here?.hasRoute<QueueRoute>() == true
    CompositionLocalProvider(LocalGo provides go) {
        Scaffold(
            bottomBar = {
                if (!full) Column(Modifier.background(Sea.surface)) {
                    Problem()
                    Mini()
                    NavigationBar(containerColor = Sea.surface, tonalElevation = 0.dp) {
                        TABS.forEachIndexed { i, (route, icon, name) ->
                            NavigationBarItem(
                                selected = tab == i, icon = { Icon(icon, null) }, label = { Text(name) },
                                onClick = {
                                    // Its own tab goes back to its root, another returns to where it was.
                                    if (tab != i || !nav.popBackStack(route::class, inclusive = false)) nav.navigate(route) {
                                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = tab != i
                                    }
                                    tab = i
                                },
                            )
                        }
                    }
                }
            },
        ) { inner ->
            NavHost(
                nav, HomeRoute, Modifier.padding(bottom = inner.calculateBottomPadding()).fillMaxSize(),
                enterTransition = { fadeIn() }, exitTransition = { fadeOut() },
            ) {
                composable<HomeRoute> { Home() }
                composable<LibraryRoute> { LibraryScreen(it.toRoute<LibraryRoute>().tab) }
                composable<SearchRoute> { SearchScreen() }
                composable<SettingsRoute> { SettingsScreen() }
                composable<AddressesRoute> { AddressesScreen { nav.popBackStack() } }
                composable<AlbumRoute> { AlbumScreen(it.toRoute<AlbumRoute>().id) }
                composable<ArtistRoute> { ArtistScreen(it.toRoute<ArtistRoute>().name) }
                composable<PlayingRoute>(
                    enterTransition = { slideInVertically { it / 3 } + fadeIn() }, popExitTransition = { slideOutVertically { it / 3 } + fadeOut() },
                ) { NowPlaying { nav.popBackStack() } }
                composable<QueueRoute> { QueueScreen { nav.popBackStack() } }
            }
        }
    }
}

/** What went wrong with the last thing asked of the player, until dismissed. */
@Composable
fun Problem() {
    val app = LocalKaha.current
    val problem by app.problem.collectAsStateWithLifecycle()
    AnimatedVisibility(problem != null, enter = expandVertically(), exit = shrinkVertically()) {
        Row(Modifier.fillMaxWidth().background(Sea.raised).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(problem.orEmpty(), Modifier.weight(1f), Sea.warn, style = MaterialTheme.typography.bodyMedium)
            IconButton({ app.problem.value = null }) { Icon(Icons.Rounded.Close, "Dismiss", tint = Sea.dim) }
        }
    }
}

/** The player's position, looked at [everyMs] while the screen is up. */
@Composable
fun position(remote: Remote, everyMs: Long): Long {
    var at by remember { mutableLongStateOf(remote.position) }
    LaunchedEffect(remote, everyMs) {
        while (true) {
            at = remote.position
            delay(everyMs)
        }
    }
    return at
}

@Composable
private fun Mini() {
    val remote = LocalRemote.current
    val go = LocalGo.current
    val now by remote.now.collectAsStateWithLifecycle()
    val item = now.item ?: return
    val at = position(remote, 1000)
    Row(
        Modifier.fillMaxWidth().height(64.dp).clickable(onClickLabel = "Now playing") { go(PlayingRoute) }.drawBehind {
            val done = if (remote.duration > 0) at.toFloat() / remote.duration else 0f
            drawRect(Sea.line, size = Size(size.width, 2.dp.toPx()))
            drawRect(Sea.sand, Offset.Zero, Size(size.width * done.coerceIn(0f, 1f), 2.dp.toPx()))
        }.padding(horizontal = 12.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Cover(item.libraryId.orEmpty(), item.albumId.orEmpty(), Modifier.size(44.dp), 4.dp)
        Column(Modifier.weight(1f)) {
            Line(item.mediaMetadata.title?.toString().orEmpty(), MaterialTheme.typography.titleSmall)
            Line(item.mediaMetadata.artist?.toString().orEmpty(), MaterialTheme.typography.bodySmall, color = Sea.dim)
        }
        PlayPause(now, 28)
        IconButton({ remote.skipNext() }) { Icon(Icons.Rounded.SkipNext, "Next", Modifier.size(28.dp)) }
    }
}

@Composable
fun PlayPause(now: Now, size: Int, tint: androidx.compose.ui.graphics.Color = Sea.text) {
    val remote = LocalRemote.current
    IconButton({ remote.toggle() }, Modifier.size((size + 20).dp)) {
        Box(contentAlignment = Alignment.Center) {
            if (now.waiting) CircularProgressIndicator(Modifier.size((size + 12).dp), tint, 2.dp)
            Icon(if (now.playing || now.waiting) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (now.playing || now.waiting) "Pause" else "Play", Modifier.size(size.dp), tint)
        }
    }
}
