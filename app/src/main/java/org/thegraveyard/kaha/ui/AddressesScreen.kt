package org.thegraveyard.kaha.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.data.Home
import org.thegraveyard.kaha.data.Hub
import org.thegraveyard.kaha.data.Library
import org.thegraveyard.kaha.data.Telling

/** Where the hub is, at home and away. Anything may be saved: no one place can reach every address. */
@Composable
fun AddressesScreen(back: () -> Unit) {
    val app = LocalKaha.current
    val session = app.session
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val wifi by app.wifi.status.collectAsStateWithLifecycle()
    var saved by remember { mutableStateOf(session.home) }
    var main by rememberSaveable { mutableStateOf(session.mainUrl.orEmpty()) }
    var home by rememberSaveable { mutableStateOf(saved?.url.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(saved?.wifi.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var mainTried by remember { mutableStateOf<Pair<String, Boolean?>?>(null) }
    var homeTried by remember { mutableStateOf<Pair<String, Boolean?>?>(null) }
    var said by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var telling by remember { mutableStateOf(app.wifi.telling) }
    var vague by remember { mutableStateOf(app.wifi.vague) }
    var locationOn by remember { mutableStateOf(app.wifi.locationOn) }
    /** "Use this Wi-Fi" was asked before Android would say which that is. */
    var filling by rememberSaveable { mutableStateOf(false) }
    /** What to ask next: Android wants the two permissions asked for one at a time. */
    var wanted by rememberSaveable { mutableStateOf(Telling.NEVER) }
    var askedAt by remember { mutableLongStateOf(0) }

    fun look() {
        telling = app.wifi.telling
        vague = app.wifi.vague
        locationOn = app.wifi.locationOn
        scope.launch { app.wifi.look() }
    }
    // All of it can change in the system's settings while this screen waits behind them.
    LifecycleResumeEffect(Unit) {
        look()
        onPauseOrDispose { }
    }
    /** Where a permission can be taken back, or given after Android stopped asking. */
    fun openSettings() = context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    /** Refused often enough, Android says no without showing anything. Nobody answers this fast. */
    fun unasked() = SystemClock.elapsedRealtime() - askedAt < 400
    val askingAlways = rememberLauncherForActivityResult(RequestPermission()) { given ->
        look()
        if (!given && unasked()) openSettings()
    }
    val asking = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        look()
        if (telling == Telling.NEVER) {
            filling = false
            if (unasked()) openSettings()
        } else if (Build.VERSION.SDK_INT >= 29 && telling < wanted) {
            askedAt = SystemClock.elapsedRealtime()
            askingAlways.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }
    fun ask(want: Telling) {
        wanted = want
        askedAt = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= 29 && telling == Telling.OPEN) askingAlways.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        else asking.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    LaunchedEffect(wifi, filling) {
        if (filling) wifi.names.firstOrNull()?.let { name = it; filling = false }
    }

    fun save() {
        val url = Hub.address(main)
        val at = if (home.isBlank() && name.isBlank()) null else Hub.address(home)?.let { Home(it, name.trim()) }
        said = when {
            url == null -> "The hub address is not a web address" to false
            home.isBlank() != name.isBlank() -> "An address at home needs both the address and the Wi-Fi network" to false
            home.isNotBlank() && at == null -> "The address at home is not a web address" to false
            else -> {
                session.move(url, at)
                saved = at
                main = url
                home = at?.url.orEmpty()
                name = at?.wifi.orEmpty()
                app.deliver()
                if (at != null && telling == Telling.NEVER) "Saved, but without location Kaha cannot tell when you are home" to false
                else "Saved" to true
            }
        }
    }

    /** What came of trying one address from where the phone is now. */
    suspend fun tried(address: String): Pair<String, Boolean?> = coroutineScope {
        // An answer can come back within a blink, and look like none.
        val seen = launch { delay(600) }
        val answer = try {
            app.hub.sameHub(address)
            "works from here" to true
        } catch (e: IOException) {
            Library.readable(e).let { if (it == "Can't reach the hub") "can't reach the hub from here" else it } to false
        }
        seen.join()
        answer
    }

    fun test() {
        focus.clearFocus() // The keyboard would cover the answer.
        busy = true
        said = null
        mainTried = TESTING
        homeTried = TESTING.takeIf { home.isNotBlank() }
        scope.launch {
            launch { mainTried = tried(main) }
            if (home.isNotBlank()) launch { homeTried = tried(home) }
        }.invokeOnCompletion { busy = false }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Row(Modifier.padding(4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Hub address", style = MaterialTheme.typography.headlineMedium)
        }
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            val wide = Modifier.fillMaxWidth()
            val address = KeyboardOptions(keyboardType = KeyboardType.Uri)
            OutlinedTextField(main, { main = it; mainTried = null }, wide, label = { Text("Hub address") }, singleLine = true, keyboardOptions = address)
            Dim("Used everywhere, except where the one below is.")
            Text("At home", Modifier.padding(top = 12.dp), Sea.teal, style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(home, { home = it; homeTried = null }, wide, label = { Text("Address at home") }, placeholder = { Text("192.168.1.20:8420") }, singleLine = true, keyboardOptions = address)
            OutlinedTextField(name, { name = it }, wide, label = { Text("Home Wi-Fi network") }, singleLine = true)
            TextButton({ filling = true; if (telling == Telling.NEVER) ask(Telling.OPEN) }) { Text("Use this Wi-Fi") }
            Dim(
                when {
                    wifi.names.isNotEmpty() -> "Connected to ${wifi.names.joinToString()}"
                    wifi.connected -> "Connected to Wi-Fi, but Android is not saying which"
                    else -> "Not connected to Wi-Fi"
                },
            )
            if (home.isNotBlank() && name.isNotBlank()) {
                Text("Location", Modifier.padding(top = 12.dp), Sea.teal, style = MaterialTheme.typography.titleSmall)
                Dim("Kaha knows you are home by the name of the Wi-Fi, and Android tells that only to apps that may use your precise location. Kaha does not look up where you are, and the name stays on this phone.")
                Column(Modifier.selectableGroup()) {
                    for (t in Telling.entries) {
                        // Before Android 10 it is all or nothing.
                        if (t == Telling.OPEN && Build.VERSION.SDK_INT < 29) continue
                        Option(t, t == telling) { if (t < telling) openSettings() else if (t > telling) ask(t) }
                    }
                }
                if (vague) Dim("Kaha may only use your approximate location now, and that is not enough. Choose Precise when Android asks.")
                if (telling != Telling.NEVER && !locationOn) {
                    Dim("Location is switched off on this phone, so Android hides the name of the Wi-Fi, and Kaha uses the hub address above.")
                    TextButton({ context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text("Location settings") }
                }
            } else if (telling == Telling.NEVER) {
                Dim("You can type the name, or have it filled in. For that, Android asks whether Kaha may use your location.")
            } else {
                Dim("Without an address at home, Kaha has no use for your location.")
            }
            if (telling != Telling.NEVER) {
                Dim("You can take location access back in Android's settings for Kaha: choose Permissions, then Location. A change there closes Kaha, and stops the music.")
                TextButton(::openSettings) { Text("Take back location access") }
            }
            saved?.let { Dim(if (it.wifi in wifi.names) "Using the address at home now" else "Using the hub address now") }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(::save) { Text("Save") }
                OutlinedButton(::test, enabled = !busy) { Text("Test") }
                if (saved != null) TextButton({ home = ""; name = ""; homeTried = null; save() }) { Text("Stop using at home") }
            }
            Said(said)
            Said(mainTried, "Hub address: ")
            Said(homeTried, "Address at home: ")
            Dim("An address can work in one place and not in another: many routers do not let a phone at home use the public one.")
        }
    }
}

private val TESTING = "testing…" to null

/** Good, bad, or null while that is still to be seen. */
@Composable private fun Said(result: Pair<String, Boolean?>?, about: String = "") {
    val (text, good) = result ?: return
    Text(about + text, color = when (good) { true -> Sea.teal; false -> Sea.warn; null -> Sea.text })
}

@Composable private fun Option(telling: Telling, on: Boolean, choose: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = choose).padding(vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    val (name, effect) = when (telling) {
        Telling.NEVER -> "Off" to "Kaha always uses the hub address above."
        Telling.OPEN -> "While Kaha is open" to "Come home with Kaha in the background, and it keeps using the hub address above until you open it."
        Telling.ALWAYS -> "All the time" to "Kaha switches by itself when you come home, also in the background."
    }
    RadioButton(on, null)
    Column {
        Text(name)
        Dim(effect)
    }
}

@Composable private fun Dim(text: String) = Text(text, color = Sea.dim, style = MaterialTheme.typography.bodySmall)
