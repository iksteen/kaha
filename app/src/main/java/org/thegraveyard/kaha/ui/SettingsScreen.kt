package org.thegraveyard.kaha.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.BuildConfig
import org.thegraveyard.kaha.data.Gain
import org.thegraveyard.kaha.data.Quality

@Composable
fun SettingsScreen() {
    val app = LocalKaha.current
    val remote = LocalRemote.current
    val go = LocalGo.current
    val o by app.settings.options.collectAsStateWithLifecycle()
    val used by app.downloads.bytes.collectAsStateWithLifecycle()
    val waiting by remember { app.dao.eventCount() }.collectAsStateWithLifecycle(0)
    val tracks by remember { app.dao.trackCount() }.collectAsStateWithLifecycle(0)
    var leaving by remember { mutableStateOf(false) }
    val set = app.settings::update
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Text("Settings", Modifier.padding(16.dp), style = MaterialTheme.typography.headlineMedium)
        Group("Sound quality")
        Choice("On Wi-Fi", o.wifi, Quality.entries, { it.label }) { q -> set { it.copy(wifi = q) } }
        Choice("On mobile data", o.mobile, Quality.entries, { it.label }) { q -> set { it.copy(mobile = q) } }
        Choice("Downloads", o.download, Quality.entries, { it.label }) { q -> set { it.copy(download = q) } }
        Note("The hub converts as you listen. A change applies from the next track that has not started loading, and to albums downloaded from now on.")
        Group("Volume levelling")
        Choice("ReplayGain", o.gain, Gain.entries, { it.label }) { g -> set { it.copy(gain = g) } }
        Group("On this phone")
        Toggle("Offline mode", "Play only what is on this phone, and leave the hub alone", o.offline) { v ->
            set { it.copy(offline = v) }
            if (!v) app.deliver()
        }
        Toggle("Download over mobile data", "${bytes(used)} downloaded", o.downloadOnMobile) { v -> set { it.copy(downloadOnMobile = v) } }
        Choice("Keep what was streamed", o.cacheMb, listOf(512, 1024, 2048, 4096, 8192, 16384), { "Up to " + if (it < 1024) "$it MB" else "${it / 1024} GB" }) { mb -> set { it.copy(cacheMb = mb) } }
        Group("Account")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(app.session.username.orEmpty())
            }
            TextButton({ leaving = true }) { Text("Sign out", color = Sea.warn) }
        }
        val wifi by app.wifi.status.collectAsStateWithLifecycle()
        val home = app.session.home
        Column(Modifier.fillMaxWidth().clickable { go(AddressesRoute) }.padding(16.dp, 10.dp)) {
            Text("Hub address")
            Text(app.session.mainUrl.orEmpty(), color = Sea.dim, style = MaterialTheme.typography.bodySmall)
            Text(
                if (home == null) "Add another for your home network"
                else "${home.url} on ${home.wifi}" + if (home.wifi in wifi.names) ", in use now" else "",
                color = Sea.dim, style = MaterialTheme.typography.bodySmall,
            )
        }
        Note(listOfNotNull("$tracks tracks in the library", if (waiting > 0) "${count(waiting, "report")} waiting for the hub" else null, "Kaha ${BuildConfig.VERSION_NAME}").joinToString(" · "))
    }
    if (leaving) AlertDialog(
        { leaving = false },
        title = { Text("Sign out?") },
        text = { Text("Downloads and the library copy are removed from this phone." + if (waiting > 0) " Listening the hub has not been told about is lost." else "") },
        confirmButton = {
            TextButton({
                leaving = false
                remote.clear()
                app.scope.launch {
                    app.session.tokens?.let { try { app.hub.signOut(it.refresh) } catch (_: IOException) { } }
                    app.forget()
                }
            }) { Text("Sign out", color = Sea.warn) }
        },
        dismissButton = { TextButton({ leaving = false }) { Text("Stay") } },
    )
}

@Composable private fun Group(name: String) = Text(name, Modifier.padding(start = 16.dp, top = 24.dp, bottom = 4.dp), Sea.teal, style = MaterialTheme.typography.titleSmall)
@Composable private fun Note(text: String) = Text(text, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Sea.dim, style = MaterialTheme.typography.bodySmall)

@Composable
private fun <T> Choice(name: String, value: T, all: List<T>, label: (T) -> String, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f))
        Box {
            Text(label(value), color = Sea.sand)
            DropdownMenu(open, { open = false }) { all.forEach { v -> DropdownMenuItem({ Text(label(v)) }, { open = false; choose(v) }) } }
        }
    }
}

@Composable
private fun Toggle(name: String, detail: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(name)
        Text(detail, color = Sea.dim, style = MaterialTheme.typography.bodySmall)
    }
    Switch(on, null)
}
