package dev.eldershell.app.report

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.UserManager
import android.util.Log
import androidx.core.content.FileProvider
import dev.eldershell.app.Config
import dev.eldershell.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** A manual send from the admin area: [start] starts an activity in front of it, false if that failed. */
class ManualSession(val start: (Intent) -> Boolean) : SendSession {
    override val manual = true
}

/**
 * The share file in the app's cache (`cache/reports/`, the only directory the FileProvider exposes), handed out
 * through `${applicationId}.report`. One fixed name: every share replaces it, older files are deleted first. Writing
 * and every cleanup run under one lock, so a cleanup never deletes a file that was just written.
 */
class CacheReportFiles(context: Context) : ReportFileStore {
    private val context = context.applicationContext ?: context

    override fun write(text: String): String? = synchronized(filesLock) {
        val dir = directory(context)
        deleteAll(context)
        if (!dir.isDirectory && !dir.mkdirs()) return@synchronized null
        val file = File(dir, FILE_NAME)
        try {
            file.writeText(text, Charsets.UTF_8)
            FileProvider.getUriForFile(context, authority(context), file).toString()
        } catch (t: Throwable) {
            // Storage full: no half file stays behind.
            Log.w(TAG, "report file not written", t)
            file.delete()
            null
        }
    }

    companion object {
        const val FILE_NAME = "eldershell-report.txt"
        private const val TAG = "ElderShellReport"

        // Writing the share file and deleting old ones, never at the same time.
        private val filesLock = Any()

        fun authority(context: Context) = context.packageName + ".report"

        private fun directory(context: Context) = File(context.cacheDir, "reports")

        /** Deletes every share file; never throws. */
        fun deleteAll(context: Context) = deleteOlderThan(context, 0)

        /**
         * Deletes the share files last written at least [graceMillis] ago (or that far in the future: the clock
         * moved); never throws. A younger file may still be read by the app it was shared to, also after this process
         * was restarted to serve it.
         */
        fun deleteOlderThan(context: Context, graceMillis: Long) {
            try {
                synchronized(filesLock) {
                    val now = System.currentTimeMillis()
                    directory(context).listFiles()?.forEach {
                        if (ReportFileAge.isStale(it.lastModified(), now, graceMillis)) it.delete()
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "report files not deleted", t)
            }
        }

        /**
         * In the background: what an earlier share left behind, older than [graceMillis] (0: all). Nothing before the
         * user unlocked the phone: the cache is credential-encrypted until then; `BOOT_COMPLETED` comes after the
         * unlock and cleans up what was shared before the reboot. Never throws.
         */
        fun deleteLater(context: Context, graceMillis: Long) {
            try {
                val app = context.applicationContext ?: context
                if (app.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
                Thread({ deleteOlderThan(app, graceMillis) }, "ElderShellReportCleanup").apply { isDaemon = true }
                    .start()
            } catch (t: Throwable) {
                Log.w(TAG, "report cleanup not started", t)
            }
        }
    }
}

/**
 * The Android share sheet (mail, messenger): the whole report as a `.txt` attachment, the status as the message. If
 * the file cannot be written, the report as text, capped at [Config.REPORT_SHARE_MAX_CHARS] (it passes Binder). Needs
 * nobody to set it up, but a person at the phone: manual only, and it sends only in a [ManualSession].
 */
class ShareSheetTarget(
    // For the chooser's title in the language of the texts; the application context does as well.
    private val context: Context,
    private val files: ReportFileStore = CacheReportFiles(context),
) : ReportTarget {
    override val id = ID
    override val needsNetwork = false
    override val manualOnly = true
    override val storesLocally =
        listOf("the last shared report file in the app cache, until the next share, reboot or a start 10 min later")

    override suspend fun isConfigured() = true

    override suspend fun send(report: Report, session: SendSession): SendResult {
        val manual = session as? ManualSession ?: return SendResult.HeldBack("needs_person")
        return try {
            val request =
                withContext(Dispatchers.IO) { SharePlanner.plan(report, files, Config.REPORT_SHARE_MAX_CHARS) }
            val chooser = chooser(request, context.getString(R.string.admin_events_share))
            val started = withContext(Dispatchers.Main) { manual.start(chooser) }
            if (started) SendResult.Ok else SendResult.RetryLater("start_failed")
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.w("ElderShellReport", "share failed", t)
            SendResult.RetryLater("error")
        }
    }

    companion object {
        const val ID = "share_sheet"

        /** The chooser for [request]: the attachment readable by the picked app only. */
        fun chooser(request: ShareRequest, title: String): Intent {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, request.subject)
                .putExtra(Intent.EXTRA_TEXT, request.text)
            val uri = request.attachmentUri?.let(Uri::parse)
            if (uri != null) {
                send.putExtra(Intent.EXTRA_STREAM, uri)
                send.clipData = ClipData.newRawUri(CacheReportFiles.FILE_NAME, uri)
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return Intent.createChooser(send, title).apply {
                if (uri != null) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}

/**
 * Every report target, in one place, built from a context alone; the application context is enough (a background
 * trigger has no activity). A trigger iterates [all] and sends to those that are configured and fit it: an automatic one skips
 * [ReportTarget.manualOnly]. A new target is one more entry here.
 */
object ReportTargets {
    fun all(context: Context): List<ReportTarget> = listOf(ShareSheetTarget(context))

    /** The target behind "Share events": the first manual one. */
    fun forShareButton(targets: List<ReportTarget>): ReportTarget? = targets.firstOrNull { it.manualOnly }
}
