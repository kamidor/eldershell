package dev.eldershell.app.report

/** The one file the share sheet hands over. */
interface ReportFileStore {
    /**
     * Writes [text] as the share file, replacing the previous one; returns its content URI as text, or null if it
     * could not be written (storage full). May throw.
     */
    fun write(text: String): String?
}

/** When a left-over share file may go. */
object ReportFileAge {
    /**
     * Whether a file last written at [modifiedMillis] is at least [graceMillis] away from [nowMillis], either way
     * (the clock may have moved); 0 or less: always.
     */
    fun isStale(modifiedMillis: Long, nowMillis: Long, graceMillis: Long): Boolean =
        graceMillis <= 0 || nowMillis - modifiedMillis >= graceMillis || modifiedMillis - nowMillis >= graceMillis

    /**
     * The grace period for the cleanup after a boot, [sinceBootMillis] after it: a file older than the boot was shared
     * before it (no app holds a grant any more) and goes; one shared since keeps up to [graceMillis].
     */
    fun afterBoot(sinceBootMillis: Long, graceMillis: Long): Long = minOf(sinceBootMillis.coerceAtLeast(0), graceMillis)
}

/** What the share sheet sends: [text] as the message, [attachmentUri] the report file if there is one. */
data class ShareRequest(val subject: String, val text: String, val attachmentUri: String?)

/** Pure decision of the share sheet target: the report as a file, or the capped text if no file can be written. */
object SharePlanner {
    fun plan(report: Report, files: ReportFileStore, maxTextChars: Int): ShareRequest {
        val uri = try {
            files.write(report.text())
        } catch (t: Throwable) {
            null
        }
        // With the file the message carries only the status: the events are in the file.
        return if (uri != null) {
            ShareRequest(report.subject, report.status, uri)
        } else {
            ShareRequest(report.subject, report.text(maxTextChars), null)
        }
    }
}
