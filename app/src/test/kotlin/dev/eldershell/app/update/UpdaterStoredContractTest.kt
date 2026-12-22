package dev.eldershell.app.update

import dev.eldershell.app.net.NetworkUse
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * What one app version stores in the updater's file and the next version reads back after the update: an update in
 * progress, the given-up and bad versions, the attempt counts, the probation. The names and values are literals on
 * purpose: every other test uses the constants on both sides, so a renamed constant value would pass them all while
 * the newly installed version no longer finds the state (for example its probation never starts).
 */
class UpdaterStoredContractTest {
    private val keys = mapOf(
        "PHASE" to "phase",
        "TARGET" to "target_code",
        "SESSION" to "session_id",
        "PHASE_AT" to "phase_at",
        "PHASE_ELAPSED" to "phase_elapsed",
        "PHASE_BOOT" to "phase_boot",
        "LEGACY_ATTEMPTS_CODE" to "attempts_code",
        "LEGACY_ATTEMPTS" to "attempts",
        "CHECKED_SINCE_ATTEMPT" to "checked_since_attempt",
        "ETAG" to "etag",
        "RELEASES" to "releases",
        "LAST_CHECK_AT" to "last_check_at",
        "LAST_CHECK_RESULT" to "last_check_result",
        "LAST_CHECK_LOGGED" to "last_check_logged",
        "LAST_CHECK_BOOT" to "last_check_boot",
        "NEXT_CHECK_AT" to "next_check_at",
        "FAIL_LEVEL" to "fail_level",
        "SERVER_DATE" to "server_date",
        "SERVER_ELAPSED" to "server_elapsed",
        "SERVER_BOOT" to "server_boot",
        "LAST_RESULT" to "last_result",
        "LAST_RESULT_AT" to "last_result_at",
        "LAST_ERROR" to "last_error",
        "LAST_ERROR_AT" to "last_error_at",
        "LAST_BLOCKED" to "last_blocked",
        "PROBATION_CODE" to "probation_code",
        "PROBATION_UNTIL" to "probation_until",
        "PROBATION_CRASHES" to "probation_crashes",
        "PROBATION_ELAPSED" to "probation_elapsed",
        "PROBATION_BOOT" to "probation_boot",
        "PROBATION_DONE" to "probation_done",
        "BAD" to "bad_versions",
        "CRASHED_VERSION" to "crashed_version",
        "LEGACY_GIVEN_UP" to "given_up_through",
        "GIVEN_UP_VERSIONS" to "given_up_versions",
        "ATTEMPT_COUNTS" to "attempt_counts",
        "GENERIC_FAILURE_COUNTS" to "generic_failure_counts",
        "FILES_PENDING" to "files_pending",
        "STATE_IDENTITY" to "state_identity",
    )

    // Values stored under PHASE and LAST_CHECK_RESULT and compared after reading; CANCELLED only as a blocked reason.
    private val values = mapOf(
        "IDLE" to "idle",
        "DOWNLOADING" to "downloading",
        "VERIFYING" to "verifying",
        "INSTALLING" to "installing",
        "OK" to "ok",
        "NOT_MODIFIED" to "not_modified",
        "RATE_LIMITED" to "rate_limited",
        "CANCELLED" to "cancelled",
        // Stored under LAST_BLOCKED and in LAST_RESULT (`superseded:<target>:<installed>`).
        "NOT_DEVICE_OWNER" to "not_device_owner",
        "SUPERSEDED" to "superseded",
        // In the event log's stored entries (`<code> install_not_started <reason> not_counted`), read by its labels.
        "INSTALL_NOT_STARTED" to "install_not_started",
    )

    @Test
    fun storedKeysAndValuesNeverChange() {
        // A constant renamed in Kotlin fails to compile here; one whose value changed fails the comparison.
        val actual = mapOf(
            "PHASE" to Updater.PHASE,
            "TARGET" to Updater.TARGET,
            "SESSION" to Updater.SESSION,
            "PHASE_AT" to Updater.PHASE_AT,
            "PHASE_ELAPSED" to Updater.PHASE_ELAPSED,
            "PHASE_BOOT" to Updater.PHASE_BOOT,
            "LEGACY_ATTEMPTS_CODE" to Updater.LEGACY_ATTEMPTS_CODE,
            "LEGACY_ATTEMPTS" to Updater.LEGACY_ATTEMPTS,
            "CHECKED_SINCE_ATTEMPT" to Updater.CHECKED_SINCE_ATTEMPT,
            "ETAG" to Updater.ETAG,
            "RELEASES" to Updater.RELEASES,
            "LAST_CHECK_AT" to Updater.LAST_CHECK_AT,
            "LAST_CHECK_RESULT" to Updater.LAST_CHECK_RESULT,
            "LAST_CHECK_LOGGED" to Updater.LAST_CHECK_LOGGED,
            "LAST_CHECK_BOOT" to Updater.LAST_CHECK_BOOT,
            "NEXT_CHECK_AT" to Updater.NEXT_CHECK_AT,
            "FAIL_LEVEL" to Updater.FAIL_LEVEL,
            "SERVER_DATE" to Updater.SERVER_DATE,
            "SERVER_ELAPSED" to Updater.SERVER_ELAPSED,
            "SERVER_BOOT" to Updater.SERVER_BOOT,
            "LAST_RESULT" to Updater.LAST_RESULT,
            "LAST_RESULT_AT" to Updater.LAST_RESULT_AT,
            "LAST_ERROR" to Updater.LAST_ERROR,
            "LAST_ERROR_AT" to Updater.LAST_ERROR_AT,
            "LAST_BLOCKED" to Updater.LAST_BLOCKED,
            "PROBATION_CODE" to Updater.PROBATION_CODE,
            "PROBATION_UNTIL" to Updater.PROBATION_UNTIL,
            "PROBATION_CRASHES" to Updater.PROBATION_CRASHES,
            "PROBATION_ELAPSED" to Updater.PROBATION_ELAPSED,
            "PROBATION_BOOT" to Updater.PROBATION_BOOT,
            "PROBATION_DONE" to Updater.PROBATION_DONE,
            "BAD" to Updater.BAD,
            "CRASHED_VERSION" to Updater.CRASHED_VERSION,
            "LEGACY_GIVEN_UP" to Updater.LEGACY_GIVEN_UP,
            "GIVEN_UP_VERSIONS" to Updater.GIVEN_UP_VERSIONS,
            "ATTEMPT_COUNTS" to Updater.ATTEMPT_COUNTS,
            "GENERIC_FAILURE_COUNTS" to Updater.GENERIC_FAILURE_COUNTS,
            "FILES_PENDING" to Updater.FILES_PENDING,
            "STATE_IDENTITY" to Updater.STATE_IDENTITY,
            "IDLE" to Updater.IDLE,
            "DOWNLOADING" to Updater.DOWNLOADING,
            "VERIFYING" to Updater.VERIFYING,
            "INSTALLING" to Updater.INSTALLING,
            "OK" to Updater.OK,
            "NOT_MODIFIED" to Updater.NOT_MODIFIED,
            "RATE_LIMITED" to Updater.RATE_LIMITED,
            "CANCELLED" to Updater.CANCELLED,
            "NOT_DEVICE_OWNER" to Updater.NOT_DEVICE_OWNER,
            "SUPERSEDED" to Updater.SUPERSEDED,
            "INSTALL_NOT_STARTED" to Updater.INSTALL_NOT_STARTED,
        )
        assertEquals(keys + values, actual)
        assertEquals("two stored keys share a name", keys.size, keys.values.toSet().size)
        assertEquals(
            setOf(
                "probation_code",
                "probation_until",
                "probation_crashes",
                "probation_elapsed",
                "probation_boot",
                "probation_done",
            ),
            UpdateProbation.KEYS.toSet(),
        )
        // Stored under LAST_BLOCKED like CANCELLED, from the network rule; the admin area maps it to words.
        assertEquals("no_unmetered_network", NetworkUse.WAITS_FOR_UNMETERED)
        assertEquals("no_network", NetworkUse.NO_NETWORK)
    }

    @Test
    fun everyStringConstantOfTheUpdaterIsPinned() {
        // A new stored key (or value) added to Updater without a line above fails here: decide whether it is part of
        // what a newer version reads, and pin it.
        val constants = Updater::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .associate {
                it.isAccessible = true
                it.name to it.get(null) as String
            }
        assertEquals(keys + values, constants)
    }

    @Test
    fun storedListFormatsNeverChange() {
        // "code:count" pairs and plain versionCodes, comma-separated, as an older version wrote them.
        assertEquals(linkedMapOf(5L to 2L, 7L to 1L), Updater.parseCounts("5:2,7:1"))
        assertEquals("5:2,7:1", Updater.encodeCounts(linkedMapOf(5L to 2L, 7L to 1L)))
        assertEquals(listOf(3L, 4L), UpdateProbation.parseBad("3,4"))
    }
}
