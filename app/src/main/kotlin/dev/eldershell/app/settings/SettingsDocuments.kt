package dev.eldershell.app.settings

import android.content.ContentResolver
import android.net.Uri
import dev.eldershell.app.BuildConfig
import dev.eldershell.app.policy.logWarning

/**
 * Reads and writes a settings file at a document [Uri] (from the system file picker, or a file Uri from the debug
 * hook). Blocking: off the main thread. Never throws.
 */
object SettingsDocuments {
    /** "1.4 (12)": the app version for the header line. */
    fun appVersion(): String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    /** Writes [text], replacing what the document held. False if it could not be written completely. */
    fun write(resolver: ContentResolver, uri: Uri, text: String): Boolean = try {
        val stream = resolver.openOutputStream(uri, "wt") ?: throw NoStream()
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        true
    } catch (t: Throwable) {
        logWarning("settings: export to the document failed (${reason(t, "no output stream")})")
        false
    }

    /**
     * At most [SettingsTransfer.MAX_BYTES] + 1 bytes, so a larger file is recognised as too large without reading it
     * all; null if it could not be read.
     */
    fun read(resolver: ContentResolver, uri: Uri): ByteArray? = try {
        val stream = resolver.openInputStream(uri) ?: throw NoStream()
        stream.use { it.readNBytes(SettingsTransfer.MAX_BYTES + 1) }
    } catch (t: Throwable) {
        logWarning("settings: reading the document failed (${reason(t, "no input stream")})")
        null
    }

    /** The resolver gave no stream. */
    private class NoStream : IllegalStateException()

    /** A fixed token for [NoStream], else only the class: the message can name the document's Uri or path. */
    private fun reason(t: Throwable, noStream: String): String = if (t is NoStream) noStream else t.javaClass.simpleName
}
