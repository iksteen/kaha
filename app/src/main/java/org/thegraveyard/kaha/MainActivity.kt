package org.thegraveyard.kaha

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import android.app.SearchManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.thegraveyard.kaha.ui.App
import org.thegraveyard.kaha.ui.KahaTheme
import org.thegraveyard.kaha.ui.LocalKaha
import org.thegraveyard.kaha.ui.LocalRemote
import org.thegraveyard.kaha.ui.Remote

class MainActivity : ComponentActivity() {
    private val app get() = application as Kaha
    private val remote by lazy { Remote(applicationContext) }

    /** A screen a notification asked for, until it has been shown. */
    private val wanted = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(clear, clear)
        if (savedInstanceState == null) follow(intent)
        setContent {
            KahaTheme {
                CompositionLocalProvider(LocalKaha provides app, LocalRemote provides remote) { App(wanted) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        intent.getStringExtra(SCREEN)?.let { wanted.value = it }
        if (intent.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            val said = intent.getStringExtra(SearchManager.QUERY).orEmpty()
            lifecycleScope.launch {
                try {
                    val request = app.tree.spoken(said)
                    remote.whenReady { play(request) }
                } catch (e: java.io.IOException) {
                    app.problem.value = e.message
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        remote.connect()
        app.scope.launch {
            if (app.session.home != null) app.wifi.look()
            if (app.stale) app.sync()
        }
    }

    override fun onStop() {
        remote.disconnect()
        super.onStop()
    }

    companion object {
        private const val SCREEN = "screen"

        fun intent(context: Context, screen: String): PendingIntent = PendingIntent.getActivity(
            context, screen.hashCode(), Intent(context, MainActivity::class.java).putExtra(SCREEN, screen),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
