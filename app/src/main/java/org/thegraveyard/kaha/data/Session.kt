package org.thegraveyard.kaha.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Tokens(val access: String, val refresh: String)

/** Which hub this is and who is signed in. */
interface Session {
    val baseUrl: String?
    var tokens: Tokens?
}

/** Tokens rest encrypted under a key that never leaves the Android keystore. */
class StoredSession(context: Context) : Session {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val _signedIn = MutableStateFlow(false)

    val signedIn: StateFlow<Boolean> get() = _signedIn
    override val baseUrl: String? get() = prefs.getString("url", null)
    val username: String? get() = prefs.getString("user", null)

    @Volatile private var held: Tokens? = load()

    init {
        _signedIn.value = held != null && baseUrl != null
    }

    override var tokens: Tokens?
        get() = held
        set(value) {
            held = value
            prefs.edit(commit = true) {
                if (value == null) remove("tokens")
                else putString("tokens", seal("${value.access}\n${value.refresh}"))
            }
            _signedIn.value = value != null && baseUrl != null
        }

    fun signIn(url: String, user: String, tokens: Tokens) {
        prefs.edit(commit = true) { putString("url", url).putString("user", user) }
        this.tokens = tokens
    }

    private fun load(): Tokens? = prefs.getString("tokens", null)?.let { sealed ->
        // A restored or damaged key cannot open them: that is signed out.
        runCatching { open(sealed).split('\n') }.getOrNull()
            ?.takeIf { it.size == 2 }?.let { Tokens(it[0], it[1]) }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private fun seal(text: String): String = Cipher.getInstance(CIPHER).run {
        init(Cipher.ENCRYPT_MODE, key())
        Base64.encodeToString(iv + doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun open(sealed: String): String = Cipher.getInstance(CIPHER).run {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
        String(doFinal(bytes, IV, bytes.size - IV))
    }

    private companion object {
        const val KEY = "session"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
