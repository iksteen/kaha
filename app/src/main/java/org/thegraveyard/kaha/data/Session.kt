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
    /** Where to ask now. */
    val baseUrl: String?
    /** Everywhere this hub answers, and so may be shown the tokens. */
    val addresses: List<String> get() = listOfNotNull(baseUrl)
    /** Whether the hub there has ever accepted this sign-in, or the address is just what somebody typed. */
    fun proven(address: String): Boolean = true
    /** It has now, and [settled] is where it really is. */
    fun prove(address: String, settled: String = address) = Unit
    var tokens: Tokens?
}

/** Another address of the same hub, for while the phone is on this Wi-Fi network. */
data class Home(val url: String, val wifi: String)

/** Tokens rest encrypted under a key that never leaves the Android keystore. */
class StoredSession(context: Context, private val wifi: () -> Set<String>) : Session {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val _signedIn = MutableStateFlow(false)

    val signedIn: StateFlow<Boolean> get() = _signedIn
    /** The address that works anywhere, and says which hub this is. */
    val mainUrl: String? get() = prefs.getString("url", null)
    val home: Home? get() = Home(prefs.getString("home_url", null) ?: return null, prefs.getString("home_wifi", null) ?: return null)
    val atHome get() = home?.let { it.wifi in wifi() } == true
    override val baseUrl: String? get() = home?.takeIf { it.wifi in wifi() }?.url ?: mainUrl
    override val addresses: List<String> get() = listOfNotNull(mainUrl, home?.url)
    val username: String? get() = prefs.getString("user", null)

    @Volatile private var held: Tokens? = load()

    init {
        _signedIn.value = held != null && mainUrl != null
    }

    override var tokens: Tokens?
        get() = held
        set(value) {
            held = value
            prefs.edit(commit = true) {
                if (value == null) remove("tokens")
                else putString("tokens", seal("${value.access}\n${value.refresh}"))
            }
            _signedIn.value = value != null && mainUrl != null
        }

    fun signIn(url: String, user: String, tokens: Tokens) {
        // Another hub is not at the old one's address at home.
        if (url !in addresses) move(url, null)
        prove(url)
        prefs.edit(commit = true) { putString("user", user) }
        this.tokens = tokens
    }

    /** The same hub, reached differently. Who is signed in stays. */
    @Synchronized fun move(main: String, home: Home?) {
        val still = proofs.intersect(setOfNotNull(main, home?.url))
        prefs.edit(commit = true) {
            putString("url", main)
            putString("home_url", home?.url)
            putString("home_wifi", home?.wifi)
            putStringSet("proven", still)
        }
    }

    // Before anything could be typed freely, every address had been tried.
    private val proofs: Set<String> get() = prefs.getStringSet("proven", null) ?: addresses.toSet()

    override fun proven(address: String) = address in proofs

    @Synchronized override fun prove(address: String, settled: String) {
        if (address !in addresses || (address == settled && proven(address))) return
        val now = proofs + settled
        if (address != settled) move(if (mainUrl == address) settled else mainUrl!!, home?.let { if (it.url == address) it.copy(url = settled) else it })
        prefs.edit(commit = true) { putStringSet("proven", now) }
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
