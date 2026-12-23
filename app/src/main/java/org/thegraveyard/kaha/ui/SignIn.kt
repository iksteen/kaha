package org.thegraveyard.kaha.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.R
import org.thegraveyard.kaha.data.Library

@Composable
fun SignIn() {
    val app = LocalKaha.current
    val scope = rememberCoroutineScope()
    var address by rememberSaveable { mutableStateOf(app.session.mainUrl.orEmpty()) }
    var user by rememberSaveable { mutableStateOf(app.session.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    val ready = !busy && address.isNotBlank() && user.isNotBlank() && password.isNotEmpty()

    fun submit() {
        if (!ready) return
        busy = true
        wrong = null
        scope.launch {
            try {
                val (url, tokens) = app.hub.signIn(address, user.trim(), password)
                val another = app.session.mainUrl != null && (url !in app.session.addresses || app.session.username != user.trim())
                if (another) app.forget()
                app.session.signIn(url, user.trim(), tokens)
                app.scope.launch { app.sync() }
            } catch (e: IOException) {
                wrong = Library.readable(e)
            } finally {
                busy = false
            }
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(28.dp),
            Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            Image(painterResource(R.drawable.mark), null, Modifier.size(96.dp))
            Text("Kaha", style = MaterialTheme.typography.headlineLarge)
            Text("Your music, from your Kahawai hub", Modifier.padding(bottom = 14.dp), Sea.dim)
            val wide = Modifier.widthIn(max = 420.dp).fillMaxWidth()
            OutlinedTextField(
                address, { address = it }, wide, label = { Text("Hub address") }, placeholder = { Text("music.example.org") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                user, { user = it }, wide.semantics { contentType = ContentType.Username }, label = { Text("Username") }, singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                password, { password = it }, wide.semantics { contentType = ContentType.Password }, label = { Text("Password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            )
            wrong?.let { Text(it, wide, Sea.warn) }
            Button(::submit, wide, ready) { Text(if (busy) "Signing in…" else "Sign in") }
        }
    }
}
