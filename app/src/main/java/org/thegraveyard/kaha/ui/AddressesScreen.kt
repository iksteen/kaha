package org.thegraveyard.kaha.ui

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.data.Home
import org.thegraveyard.kaha.data.Hub
import org.thegraveyard.kaha.data.Library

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
    var allowed by remember { mutableStateOf(app.wifi.allowed) }
    var locationOn by remember { mutableStateOf(app.wifi.locationOn) }
    /** "Use this Wi-Fi" was asked before Android would say which that is. */
    var filling by rememberSaveable { mutableStateOf(false) }

    // Both can change in the system's settings while this screen waits behind them.
    LifecycleResumeEffect(Unit) {
        allowed = app.wifi.allowed
        locationOn = app.wifi.locationOn
        scope.launch { app.wifi.look() }
        onPauseOrDispose { }
    }
    val asking = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        allowed = app.wifi.allowed
        if (allowed) scope.launch { app.wifi.look() } else filling = false
    }
    fun ask() = asking.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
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
                if (at != null && !allowed) ask()
                app.deliver()
                "Saved" to true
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
            TextButton({ filling = true; if (!allowed) ask() }) { Text("Use this Wi-Fi") }
            Dim(
                when {
                    wifi.names.isNotEmpty() -> "Connected to ${wifi.names.joinToString()}"
                    wifi.connected -> "Connected to Wi-Fi, but Android is not saying which"
                    else -> "Not connected to Wi-Fi"
                },
            )
            if (!allowed) {
                Dim("Android tells the name of a Wi-Fi network only to apps with precise location. Without it, Kaha always uses the hub address above.")
                TextButton(::ask) { Text("Allow location") }
            } else if (!locationOn) {
                Dim("Location is switched off, so Android hides the name of the Wi-Fi network, and Kaha uses the hub address above.")
                TextButton({ context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text("Location settings") }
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

@Composable private fun Dim(text: String) = Text(text, color = Sea.dim, style = MaterialTheme.typography.bodySmall)
