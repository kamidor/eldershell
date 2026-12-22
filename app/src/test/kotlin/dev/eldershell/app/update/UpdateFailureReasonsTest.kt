package dev.eldershell.app.update

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every way an attempt can fail: its stored id (never to change: a newer version reads it), whether it counts towards
 * giving the version up, and what the admin area says it was about. A new failure type fails [everyTypeIsListed] until
 * it is added here.
 */
class UpdateFailureReasonsTest {
    private class Row(val failure: UpdateFailure, val id: String, val weight: FailureWeight, val kind: FailureKind)

    private val rows: List<Row> = buildList {
        fun row(failure: UpdateFailure, id: String, weight: FailureWeight, kind: FailureKind) =
            add(Row(failure, id, weight, kind))

        // The asset (APK or checksum file): gone or not what the release says counts; the network never does.
        val requests = listOf(
            Triple(RequestFailure.Http(403), "http_403", NONE),
            Triple(RequestFailure.Http(404), "http_404", ATTEMPT),
            Triple(RequestFailure.Http(410), "http_410", ATTEMPT),
            Triple(RequestFailure.Http(429), "http_429", NONE),
            Triple(RequestFailure.Http(500), "http_500", NONE),
            Triple(RequestFailure.Http(503), "http_503", NONE),
            Triple(RequestFailure.TooLarge, "too_large", ATTEMPT),
            Triple(RequestFailure.RefusedRedirect, "refused_redirect", NONE),
            Triple(RequestFailure.Threw("IOException"), "io:IOException", NONE),
        )
        for ((cause, id, weight) in requests) {
            row(UpdateFailure.Download(cause), "download_$id", weight, FailureKind.DOWNLOAD)
            row(UpdateFailure.Checksum(cause), "checksum_$id", weight, FailureKind.DOWNLOAD)
        }
        // Only the APK download fails in these ways.
        for ((cause, id, weight) in listOf(
            Triple(RequestFailure.Size, "size", ATTEMPT),
            Triple(RequestFailure.SizeMismatch, "size_mismatch", ATTEMPT),
            Triple(RequestFailure.Truncated, "truncated", NONE),
            Triple(RequestFailure.Cancelled, "cancelled", NONE),
            Triple(RequestFailure.Rename, "rename", NONE),
        )) {
            row(UpdateFailure.Download(cause), "download_$id", weight, FailureKind.DOWNLOAD)
        }
        row(UpdateFailure.ChecksumUnreadable, "checksum_unreadable", ATTEMPT, FailureKind.VERIFY)
        row(UpdateFailure.ChecksumMismatch, "checksum_mismatch", ATTEMPT, FailureKind.VERIFY)
        row(UpdateFailure.DigestMismatch, "digest_mismatch", ATTEMPT, FailureKind.VERIFY)
        for ((problem, id) in listOf(
            ApkProblem.UNPARSEABLE to "unparseable",
            ApkProblem.PACKAGE to "package",
            ApkProblem.VERSION_MISMATCH to "version_mismatch",
            ApkProblem.NOT_NEWER to "not_newer",
            ApkProblem.UNSIGNED to "unsigned",
            ApkProblem.SIGNER to "signer",
            ApkProblem.SIGNER_LINEAGE to "signer_lineage",
            ApkProblem.DEBUGGABLE to "debuggable",
            ApkProblem.TEST_ONLY to "test_only",
            ApkProblem.REPOSITORY to "repository",
        )) {
            row(UpdateFailure.Verify(problem), "verify_$id", ATTEMPT, FailureKind.VERIFY)
        }
        // The phone's own errors say nothing about the candidate.
        row(
            UpdateFailure.Verify(VerifyFailure.InstalledUnreadable),
            "verify_installed_unreadable",
            NONE,
            FailureKind.PHONE,
        )
        row(
            UpdateFailure.Verify(VerifyFailure.Threw("IOException")),
            "verify_error:IOException",
            NONE,
            FailureKind.PHONE,
        )
        row(UpdateFailure.Interrupted(Updater.DOWNLOADING), "interrupted_downloading", NONE, FailureKind.DOWNLOAD)
        row(UpdateFailure.Interrupted(Updater.VERIFYING), "interrupted_verifying", ATTEMPT, FailureKind.VERIFY)
        for (status in 1..8) {
            val weight = when (status) {
                PackageInstaller.STATUS_FAILURE -> GENERIC
                4, 5, 7 -> ATTEMPT
                else -> NONE
            }
            row(UpdateFailure.Install(status), "install_status_$status", weight, FailureKind.INSTALL)
        }
        row(UpdateFailure.Install(null), "install_status_missing", GENERIC, FailureKind.INSTALL)
        row(UpdateFailure.UserAction, "user_action", NONE, FailureKind.INSTALL)
        row(UpdateFailure.NoResult, "no_result", NONE, FailureKind.INSTALL)
        row(
            UpdateFailure.Threw(UpdateFailure.Step.SESSION, "IOException"),
            "session:IOException",
            NONE,
            FailureKind.INSTALL,
        )
        row(
            UpdateFailure.Threw(UpdateFailure.Step.COMMIT, "IOException"),
            "commit:IOException",
            NONE,
            FailureKind.INSTALL,
        )
        row(UpdateFailure.Threw(UpdateFailure.Step.RUN, "IOException"), "run:IOException", NONE, FailureKind.PHONE)
        row(UpdateFailure.Threw(UpdateFailure.Step.CHECK, "IOException"), "check:IOException", NONE, FailureKind.PHONE)
        row(UpdateFailure.StateNotWritten, "state_not_written", NONE, FailureKind.PHONE)
    }

    @Test
    fun everyFailureKeepsItsIdWeightAndKind() {
        for (r in rows) {
            assertEquals(r.id, r.failure.id)
            assertEquals(r.id, r.weight, r.failure.weight)
            assertEquals(r.id, r.kind, UpdateView.failureKind(r.failure.id))
        }
    }

    /** From the compiled sealed types, so a new one cannot be forgotten. */
    @Test
    fun everyTypeIsListed() {
        fun types(sealed: Class<*>): Set<Class<*>> = sealed.permittedSubclasses.orEmpty().toSet()
        val failures = types(UpdateFailure::class.java)
        assertTrue("$failures", failures.size >= 10)
        assertEquals(failures, rows.map { it.failure.javaClass }.toSet<Class<*>>())
        val causes = rows.mapNotNull {
            when (val f = it.failure) {
                is UpdateFailure.Download -> f.cause
                is UpdateFailure.Checksum -> f.cause
                else -> null
            }
        }
        // A refused URL is the release list's only, and a stop by the network rule never becomes a failed attempt.
        assertEquals(
            types(RequestFailure::class.java) -
                setOf(RequestFailure.RefusedUrl::class.java, RequestFailure.NetworkStopped::class.java),
            causes.map { it.javaClass }.toSet<Class<*>>(),
        )
        val refusals = rows.mapNotNull { (it.failure as? UpdateFailure.Verify)?.cause }
        assertEquals(types(VerifyFailure::class.java), refusals.map { it.javaClass }.toSet<Class<*>>())
        assertEquals(ApkProblem.entries.toSet(), refusals.filterIsInstance<ApkProblem>().toSet())
        val steps = rows.mapNotNull { (it.failure as? UpdateFailure.Threw)?.step }
        assertEquals(UpdateFailure.Step.entries.toSet(), steps.toSet())
    }

    private companion object {
        val ATTEMPT = FailureWeight.ATTEMPT
        val GENERIC = FailureWeight.GENERIC
        val NONE = FailureWeight.NONE
    }
}
