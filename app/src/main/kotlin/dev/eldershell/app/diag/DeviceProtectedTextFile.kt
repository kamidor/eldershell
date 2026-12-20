package dev.eldershell.app.diag

import android.content.Context
import android.util.AtomicFile
import dev.eldershell.app.policy.logWarning
import java.io.File
import java.io.FileOutputStream

/**
 * A [TextFile] in device-protected storage (like the event log's prefs, readable before the first unlock), written
 * through [AtomicFile]: a write that breaks off leaves the previous content. The directory is resolved on first use,
 * not when this is created. A file larger than [maxBytes] reads as missing (it cannot be the archive).
 */
class DeviceProtectedTextFile(context: Context, private val name: String, private val maxBytes: Long = MAX_BYTES) :
    TextFile {
    private val context = context.applicationContext ?: context

    @Volatile private var opened: AtomicFile? = null

    private fun file(): AtomicFile = opened ?: AtomicFile(
        File(context.createDeviceProtectedStorageContext().filesDir, name),
    ).also { opened = it }

    override fun read(): String? {
        val atomic = file()
        // AtomicFile reads the backup if a write broke off; neither may be oversized.
        val base = atomic.baseFile
        val backup = File(base.path + ".bak")
        if (!base.exists() && !backup.exists()) return null
        if (base.length() > maxBytes || backup.length() > maxBytes) {
            logWarning("archive: file too large, ignored")
            return null
        }
        return String(atomic.readFully(), Charsets.UTF_8)
    }

    /** False on any failure (storage full, no directory); never throws. */
    override fun write(text: String): Boolean {
        var out: FileOutputStream? = null
        return try {
            val atomic = file()
            atomic.baseFile.parentFile?.mkdirs()
            out = atomic.startWrite()
            out.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
            true
        } catch (e: Exception) {
            logWarning("archive: file write failed", e)
            try {
                if (out != null) opened?.failWrite(out)
            } catch (ignored: Exception) {
            }
            false
        }
    }

    override fun delete(): Boolean {
        val atomic = file()
        atomic.delete()
        return !atomic.baseFile.exists()
    }

    private companion object {
        // 2000 entries of at most 600 characters, in UTF-8, fit well below.
        const val MAX_BYTES = 8L * 1024 * 1024
    }
}
