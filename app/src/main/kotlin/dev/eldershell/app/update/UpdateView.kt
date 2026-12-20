package dev.eldershell.app.update

/** What the admin area's "Available version" can say truthfully (see [UpdateView.availability]). */
enum class Availability {
    /** Updates are off on this phone (or this build has no repository). */
    OFF,

    /** [UpdateStatus.install] may be installed. */
    INSTALL,

    /** [UpdateStatus.waiting] waits for its waiting time. */
    WAITING,

    /** Nothing to show and the last check failed: unknown. */
    CHECK_FAILED,

    /** No list from a successful check is stored (never checked, or not since a new version): unknown. */
    NOT_CHECKED,

    /** A successful check found newer versions, but each is given up or faulty. */
    SKIPPED,

    /** A successful check found nothing newer. */
    NEWEST,
}

/** A refusal or a check held back for "Check now" / "Update now", in words of its own (no technical id). */
enum class Refusal { NEEDS_CHECK, CHANGED, GIVEN_UP, TOO_SOON, RATE_LIMITED }

/** What a failed attempt's reason id (see [Updater.countsAsAttempt]) was about, for a plain sentence. */
enum class FailureKind { DOWNLOAD, VERIFY, INSTALL, PHONE }

/** The admin area's reading of [UpdateStatus] and of reason ids. Plain Kotlin. */
object UpdateView {
    /** "This is the newest" only after a successful check of the stored list said so. */
    fun availability(status: UpdateStatus, channel: UpdateChannel): Availability = when {
        !status.configured || channel == UpdateChannel.OFF -> Availability.OFF
        status.install != null -> Availability.INSTALL
        status.waiting != null -> Availability.WAITING
        status.lastCheckAt != null && !checkSucceeded(status.lastCheckResult) -> Availability.CHECK_FAILED
        status.lastCheckAt == null || !status.releasesKnown -> Availability.NOT_CHECKED
        status.givenUp.isNotEmpty() || status.badVersions.any { it > status.installed } -> Availability.SKIPPED
        else -> Availability.NEWEST
    }

    /** Whether a stored check result (`ok`, `ok skipped=…`, `not_modified`) is a successful check. */
    fun checkSucceeded(result: String?): Boolean =
        result != null && result != Updater.RATE_LIMITED && !result.startsWith("error:")

    /** The refusals [Updater] returns as REFUSED or CHECK_FAILED without a request; null for a failed request. */
    fun refusal(reason: String): Refusal? = when (reason) {
        "needs_check" -> Refusal.NEEDS_CHECK
        "changed" -> Refusal.CHANGED
        "given_up" -> Refusal.GIVEN_UP
        "too_soon" -> Refusal.TOO_SOON
        Updater.RATE_LIMITED -> Refusal.RATE_LIMITED
        else -> null
    }

    /** Total: an id that names no step of the candidate is the phone's own error. */
    fun failureKind(reason: String): FailureKind = when {
        // The verifier could not read the installed app, or failed itself: not the candidate's fault.
        reason == "verify_installed_unreadable" || reason.startsWith("verify_error:") -> FailureKind.PHONE
        reason == "interrupted_downloading" || reason.startsWith("download_") ||
            reason.startsWith("checksum_http_") || reason.startsWith("checksum_io:") ||
            reason == "checksum_refused_redirect" || reason == "checksum_too_large" -> FailureKind.DOWNLOAD
        reason == "interrupted_verifying" || reason.startsWith("verify_") || reason == "digest_mismatch" ||
            reason == "checksum_mismatch" || reason == "checksum_unreadable" -> FailureKind.VERIFY
        reason.startsWith("install_status_") || reason == "user_action" || reason == "no_result" ||
            reason.startsWith("session:") || reason.startsWith("commit:") -> FailureKind.INSTALL
        else -> FailureKind.PHONE
    }
}
