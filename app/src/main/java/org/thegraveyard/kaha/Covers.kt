package org.thegraveyard.kaha

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/**
 * Album covers as content URIs. The hub wants a token for them, which a car or
 * a lock screen cannot send, so everything asks here, the app's own screens
 * included. Files live in the cache directory for Android to reclaim.
 */
class Covers : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/*"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val path = uri.pathSegments
        if (mode != "r" || path.size != 3) throw FileNotFoundException()
        val (size, library, album) = path
        val file = File(directory(), sha(uri.path!!))
        val none = File(directory(), "${file.name}.none")
        synchronized(locks[(file.name.hashCode() and 0xff) % locks.size]) {
            if (!file.exists()) {
                if (System.currentTimeMillis() - none.lastModified() < NONE_FOR_MS) throw FileNotFoundException("no cover")
                try {
                    val bytes = (context!!.applicationContext as Kaha).hub.cover(library, album, size.takeIf { it != FULL })
                    if (bytes == null) {
                        none.writeBytes(ByteArray(0))
                        none.setLastModified(System.currentTimeMillis())
                        throw FileNotFoundException("no cover")
                    }
                    val part = File(directory(), "${file.name}.part")
                    part.writeBytes(bytes)
                    if (!part.renameTo(file)) throw IOException("could not keep the cover")
                } catch (e: FileNotFoundException) {
                    throw e
                } catch (e: IOException) {
                    throw FileNotFoundException(e.message)
                }
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun directory() = File(context!!.cacheDir, "covers").apply { mkdirs() }
    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        private const val FULL = "full"
        private const val NONE_FOR_MS = 24 * 3600 * 1000L
        private val locks = Array(16) { Any() }

        fun uri(library: String, album: String, full: Boolean = false): Uri =
            Uri.Builder().scheme("content").authority(BuildConfig.APPLICATION_ID + ".covers")
                .appendPath(if (full) FULL else "card").appendPath(library).appendPath(album).build()
    }
}
