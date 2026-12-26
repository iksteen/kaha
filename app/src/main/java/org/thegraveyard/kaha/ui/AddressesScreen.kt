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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
    // What a test or a failed save has to say about each field, until it is edited.
    var mainSaid by remember { mutableStateOf<Said?>(null) }
    var homeSaid by remember { mutableStateOf<Said?>(null) }
    var nameSaid by remember { mutableStateOf<Said?>(null) }
    val snackbar = remember { SnackbarHostState() }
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
        if (filling) wifi.names.firstOrNull()?.let { name = it; nameSaid = null; filling = false }
    }

    fun save() {
        val url = Hub.address(main)
        val at = Hub.address(home)?.takeIf { name.isNotBlank() }?.let { Home(it, name.trim()) }
        mainSaid = Said("Not a web address", false).takeIf { url == null }
        homeSaid = when {
            home.isBlank() && name.isNotBlank() -> Said("Needed as well, or clear the network", false)
            home.isNotBlank() && Hub.address(home) == null -> Said("Not a web address", false)
            else -> null
        }
        nameSaid = Said("Needed as well, to know when you are home", false).takeIf { home.isNotBlank() && name.isBlank() }
        if (url == null || homeSaid != null || nameSaid != null) return
        focus.clearFocus()
        session.move(url, at)
        saved = at
        main = url
        home = at?.url.orEmpty()
        name = at?.wifi.orEmpty()
        app.deliver()
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(if (at != null && telling == Telling.NEVER) "Saved, but without location Kaha cannot tell when you are home" else "Saved")
        }
    }

    /** What came of trying one address from where the phone is now. */
    suspend fun tried(address: String): Said = coroutineScope {
        // An answer can come back within a blink, and look like none.
        val seen = launch { delay(600) }
        val answer = try {
            app.hub.sameHub(address)
            Said("Works from here", true)
        } catch (e: IOException) {
            Said(Library.readable(e).let { if (it == "Can't reach the hub") "Can't reach the hub from here" else it }, false)
        }
        seen.join()
        answer
    }

    fun test() {
        focus.clearFocus() // The keyboard would cover the answer.
        busy = true
        nameSaid = null
        mainSaid = TESTING
        homeSaid = TESTING.takeIf { home.isNotBlank() }
        scope.launch {
            launch { mainSaid = tried(main) }
            if (home.isNotBlank()) launch { homeSaid = tried(home) }
        }.invokeOnCompletion { busy = false }
    }

    val atHome = saved?.let { it.wifi in wifi.names } == true
    Box(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Row(Modifier.padding(4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text("Hub address", style = MaterialTheme.typography.headlineMedium)
            }
            Column(Modifier.padding(horizontal = 16.dp)) {
                Dim("An address can work in one place and not in another: many routers do not let a phone at home use the public one. Give the hub a second address for your own Wi-Fi, and Kaha uses it there.")
                Heading("Everywhere")
                Field(
                    main, { main = it; mainSaid = null }, "Hub address", KeyboardType.Uri,
                    mainSaid ?: if (!atHome && main == session.mainUrl) IN_USE else Said("Used when you are not at home"),
                )
                Heading("At home") {
                    if (saved != null) TextButton({ home = ""; name = ""; save() }) { Text("Stop using") }
                }
                Field(
                    home, { home = it; homeSaid = null }, "Address at home", KeyboardType.Uri,
                    homeSaid ?: if (atHome && home == saved?.url) IN_USE else Said("Like 192.168.1.20:8420"),
                )
                Field(
                    name, { name = it; nameSaid = null }, "Home Wi-Fi network", KeyboardType.Text,
                    nameSaid ?: Said(
                        when {
                            wifi.names.isNotEmpty() -> "Connected to ${wifi.names.joinToString()}"
                            !wifi.connected -> "Not connected to Wi-Fi"
                            telling == Telling.NEVER -> "Android names it only to apps with location"
                            else -> "Connected, but Android is not saying to which"
                        },
                    ),
                ) { TextButton({ filling = true; if (telling == Telling.NEVER) ask(Telling.OPEN) }) { Text("Use current") } }
                Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
                    Button(::save) { Text("Save") }
                    OutlinedButton(::test, enabled = !busy) { Text("Test") }
                }
                // Below the buttons, as none of it waits for them.
                val useful = home.isNotBlank() && name.isNotBlank()
                if (useful || telling != Telling.NEVER) Heading("Location")
                if (useful) {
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
                        Dim("Location is switched off on this phone, so Android hides the name of the Wi-Fi, and Kaha does not use the address at home.")
                        TextButton({ context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text("Location settings") }
                    }
                } else if (telling != Telling.NEVER) {
                    Dim("Without an address at home, Kaha has no use for your location.")
                }
                if (telling != Telling.NEVER) {
                    Dim("You can take location access back in Android's settings for Kaha: choose Permissions, then Location. A change there closes Kaha, and stops the music.", Modifier.padding(top = 8.dp))
                    TextButton(::openSettings) { Text("Take back location access") }
                }
            }
        }
        // Over the page, so that nothing on it moves.
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)) { Snackbar(it, containerColor = Sea.raised, contentColor = Sea.text) }
    }
}

/** A line about a field: good, bad, or null for neither. */
private data class Said(val text: String, val good: Boolean? = null)

private val TESTING = Said("Testing…")
private val IN_USE = Said("In use now", true)

/** There is always something [below], as a line that comes and goes would move the rest of the page. */
@Composable
private fun Field(value: String, change: (String) -> Unit, label: String, keyboard: KeyboardType, below: Said, button: @Composable (() -> Unit)? = null) = OutlinedTextField(
    value, change, Modifier.fillMaxWidth().padding(bottom = 4.dp), label = { Text(label) }, trailingIcon = button,
    supportingText = { Text(below.text, color = when (below.good) { true -> Sea.teal; false -> Sea.warn; null -> Sea.dim }) },
    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
)

/** As high with a button as without. */
@Composable
private fun Heading(name: String, button: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(name, Modifier.weight(1f), Sea.teal, style = MaterialTheme.typography.titleSmall)
    button()
}

@Composable private fun Option(telling: Telling, on: Boolean, choose: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = choose).padding(vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    val (name, effect) = when (telling) {
        Telling.NEVER -> "Off" to "Kaha never uses the address at home."
        Telling.OPEN -> "While Kaha is open" to "Come home with Kaha in the background, and it uses the address at home once you open it."
        Telling.ALWAYS -> "All the time" to "Kaha switches by itself when you come home, also in the background."
    }
    RadioButton(on, null)
    Column {
        Text(name)
        Dim(effect)
    }
}

@Composable private fun Dim(text: String, modifier: Modifier = Modifier) = Text(text, modifier, Sea.dim, style = MaterialTheme.typography.bodySmall)
