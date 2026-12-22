package dev.eldershell.app.update

import android.content.pm.PackageInstaller
import java.net.HttpURLConnection

/** Why a request of [UpdateHttp] failed. [id] is the technical text for the stored state and the event log. */
sealed interface RequestFailure {
    val id: String

    /**
     * The asset itself is gone or not what the release announces (another length header, more bytes): the next try
     * would fail the same way. Never the network (exceptions, 5xx, rate limits, refused redirects, a stream that ends
     * early).
     */
    val isAssetFault: Boolean get() = false

    data class Http(val code: Int) : RequestFailure {
        override val id get() = "http_$code"
        override val isAssetFault get() = code == HttpURLConnection.HTTP_NOT_FOUND ||
            code == HttpURLConnection.HTTP_GONE
    }

    /** The size the release announces is impossible. */
    data object Size : RequestFailure {
        override val id get() = "size"
        override val isAssetFault get() = true
    }

    /** The length header differs from the announced size. */
    data object SizeMismatch : RequestFailure {
        override val id get() = "size_mismatch"
        override val isAssetFault get() = true
    }

    data object TooLarge : RequestFailure {
        override val id get() = "too_large"
        override val isAssetFault get() = true
    }

    data object Truncated : RequestFailure {
        override val id get() = "truncated"
    }

    data object RefusedUrl : RequestFailure {
        override val id get() = "refused_url"
    }

    data object RefusedRedirect : RequestFailure {
        override val id get() = "refused_redirect"
    }

    data object Cancelled : RequestFailure {
        override val id get() = "cancelled"
    }

    /** The finished download could not be moved into place. */
    data object Rename : RequestFailure {
        override val id get() = "rename"
    }

    data class Threw(val exception: String) : RequestFailure {
        constructor(t: Throwable) : this(t.javaClass.simpleName)

        override val id get() = "io:$exception"
    }

    /** The network route's rule stopped the request; [reason] is its id (`net.NetworkUse`). Never a failed attempt. */
    data class NetworkStopped(val reason: String) : RequestFailure {
        override val id get() = UpdateHttp.NETWORK_STOPPED + reason
    }
}

/** Why the [ApkVerifier] did not accept a candidate. */
sealed interface VerifyFailure {
    val id: String

    /** The installed app could not be read: nothing is known about the candidate. */
    data object InstalledUnreadable : VerifyFailure {
        override val id get() = "installed_unreadable"
    }

    /** The verifier itself failed. */
    data class Threw(val exception: String) : VerifyFailure {
        constructor(t: Throwable) : this(t.javaClass.simpleName)

        override val id get() = "error:$exception"
    }
}

/** What [ApkCheck] refuses a candidate for. */
enum class ApkProblem(override val id: String) : VerifyFailure {
    UNPARSEABLE("unparseable"),
    PACKAGE("package"),
    VERSION_MISMATCH("version_mismatch"),
    NOT_NEWER("not_newer"),
    UNSIGNED("unsigned"),
    SIGNER("signer"),
    SIGNER_LINEAGE("signer_lineage"),
    DEBUGGABLE("debuggable"),
    TEST_ONLY("test_only"),
    REPOSITORY("repository"),
}

/** What a failed attempt means for the version it tried. */
enum class FailureWeight {
    /**
     * The candidate itself failed (the same bytes would fail again on a healthy phone and network): an attempt; after
     * [Updater.MAX_ATTEMPTS] the version is given up.
     */
    ATTEMPT,

    /**
     * The installer's generic error. Android reports it for errors of the phone itself as well as of the APK, so it is
     * no attempt; a version is given up only after [Updater.MAX_GENERIC_FAILURES] of them, so a release that always
     * fails this way is not downloaded every night forever.
     */
    GENERIC,

    /** Network, storage, process death or the phone's own error: it only waits for the next check. */
    NONE,
}

/**
 * Why an attempt failed. [weight] decides whether it counts towards giving the version up; [id] is what the store, the
 * event log and the admin area keep of it. Never change an id: a newer version reads what an older one stored
 * ([UpdateView.failureKind]).
 */
sealed interface UpdateFailure {
    val id: String
    val weight: FailureWeight get() = FailureWeight.NONE

    data class Download(val cause: RequestFailure) : UpdateFailure {
        override val id get() = "download_${cause.id}"
        override val weight get() = attemptIf(cause.isAssetFault)
    }

    /** The checksum file could not be fetched. */
    data class Checksum(val cause: RequestFailure) : UpdateFailure {
        override val id get() = "checksum_${cause.id}"
        override val weight get() = attemptIf(cause.isAssetFault)
    }

    data object ChecksumUnreadable : UpdateFailure {
        override val id get() = "checksum_unreadable"
        override val weight get() = FailureWeight.ATTEMPT
    }

    data object ChecksumMismatch : UpdateFailure {
        override val id get() = "checksum_mismatch"
        override val weight get() = FailureWeight.ATTEMPT
    }

    /** The download does not match the digest the API names. */
    data object DigestMismatch : UpdateFailure {
        override val id get() = "digest_mismatch"
        override val weight get() = FailureWeight.ATTEMPT
    }

    data class Verify(val cause: VerifyFailure) : UpdateFailure {
        override val id get() = "verify_${cause.id}"
        override val weight get() = attemptIf(cause is ApkProblem)
    }

    /**
     * The process died in [phase]. In a verification that counts: the verifier itself may have been killed by a hostile
     * APK.
     */
    data class Interrupted(val phase: String) : UpdateFailure {
        override val id get() = "interrupted_$phase"
        override val weight get() = attemptIf(phase == Updater.VERIFYING)
    }

    /** [status]: a [PackageInstaller] status; null if the broadcast carried none (counts like `STATUS_FAILURE`). */
    data class Install(val status: Int?) : UpdateFailure {
        override val id get() = "install_status_${status ?: "missing"}"
        override val weight get() = when (status) {
            null, PackageInstaller.STATUS_FAILURE -> FailureWeight.GENERIC
            PackageInstaller.STATUS_FAILURE_INVALID,
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            -> FailureWeight.ATTEMPT
            else -> FailureWeight.NONE
        }
    }

    /** Android asked for a confirmation, which the app never shows. */
    data object UserAction : UpdateFailure {
        override val id get() = "user_action"
    }

    /** The version is not installed and its session is gone or timed out. */
    data object NoResult : UpdateFailure {
        override val id get() = "no_result"
    }

    data object StateNotWritten : UpdateFailure {
        override val id get() = "state_not_written"
    }

    /** Something threw in [step]. */
    data class Threw(val step: Step, val exception: String) : UpdateFailure {
        constructor(step: Step, t: Throwable) : this(step, t.javaClass.simpleName)

        override val id get() = "${step.id}:$exception"
    }

    /** Where [Threw] happened: preparing or committing the session, or anywhere else in a run or a manual check. */
    enum class Step(val id: String) { SESSION("session"), COMMIT("commit"), RUN("run"), CHECK("check") }
}

private fun attemptIf(candidateFault: Boolean) = if (candidateFault) FailureWeight.ATTEMPT else FailureWeight.NONE
