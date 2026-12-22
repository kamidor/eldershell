package dev.eldershell.app.update

/**
 * The side effects the [Updater] needs. Every method may throw; the updater turns that into a recorded failure.
 * Files are the one candidate APK in app-private, credential-encrypted storage.
 */
interface UpdateOps {
    fun installedVersionCode(): Long

    /**
     * The requests. [meteredAllowed]: the admin allowed this one run over a metered network; without it, while "Only
     * over Wi-Fi" holds, every connection stays on the unmetered network (`net.SystemNetwork.route`), and a request
     * its rule stops fails with [UpdateHttp.NETWORK_STOPPED] plus the reason.
     */
    fun fetch(etag: String?, meteredAllowed: Boolean): UpdateHttp.ListResult
    fun download(release: Release, meteredAllowed: Boolean, cancelled: () -> Boolean): UpdateHttp.DownloadResult
    fun fetchChecksum(asset: ReleaseAsset, meteredAllowed: Boolean): UpdateHttp.SmallResult

    /** Null if the downloaded candidate may replace this app, else the reason id. */
    fun verify(expectedVersionCode: Long): String?
    fun prepareSession(): Int
    fun commitSession(sessionId: Int)
    fun sessionActive(sessionId: Int): Boolean
    fun abandonSession(sessionId: Int)

    /** The ids of every install session this app owns (committed or not). */
    fun ownSessions(): List<Int>

    /** Deletes the candidate and partial downloads; false if storage is locked (before the first unlock). */
    fun deleteFiles(): Boolean

    /** Whether the downloaded candidate is on disk; null if that cannot be told (storage locked). */
    fun candidatePresent(): Boolean? = null
}

/** Per-device settings and build facts the updater reads at every step. */
data class UpdateConfig(
    /** False without a repository in this build: no check, no install. */
    val configured: Boolean,
    val channel: UpdateChannel,
    val delayDays: Int,
    /** The repository (`owner/name`) the releases come from; a change starts the version bookkeeping afresh. */
    val repository: String = "",
)

/** What a run did; [reason] is an id for the admin area and the logs. */
data class UpdateOutcome(val kind: Kind, val reason: String = "") {
    enum class Kind { OFF, BUSY, CHECK_FAILED, NOTHING, WAITING, BLOCKED, REFUSED, FAILED, COMMITTED }
}

/** Everything the admin area shows; read-only snapshot of the stored state. */
data class UpdateStatus(
    val configured: Boolean,
    val channel: UpdateChannel,
    val delayDays: Int,
    val lastCheckAt: Long?,
    val lastCheckResult: String?,
    val nextCheckAt: Long?,
    val install: Release?,
    val waiting: Release?,
    val waitingUntil: Long?,
    val phase: String,
    val phaseCode: Long?,
    val lastResult: String?,
    val lastResultAt: Long?,
    val lastError: String?,
    val lastErrorAt: Long?,
    val lastBlocked: String?,
    val badVersions: List<Long>,
    /**
     * Versions above the installed one given up after [Updater.MAX_ATTEMPTS] failures of their own or
     * [Updater.MAX_GENERIC_FAILURES] generic install failures; ascending.
     */
    val givenUp: List<Long>,
    /** The version on trial; only ever the installed one. */
    val probationCode: Long?,
    /**
     * The stored end of the trial, by the wall clock of its start (the server's where there was one): off by as much
     * as the device clock was wrong then (also while the trial is measured by the uptime clock).
     */
    val probationUntil: Long?,
    /** The installed versionCode (0 if unreadable). */
    val installed: Long,
    /** A release list from a successful check is stored (none after a new version or repository until one). */
    val releasesKnown: Boolean,
    /** This app is Device Owner: without it nothing is checked, downloaded or installed. Null: the check failed. */
    val deviceOwner: Boolean?,
    /** A given-up version "Update now" may try again by hand, while nothing else is to install ([install] null). */
    val retry: Release? = null,
) {
    /** The installed version itself is marked faulty: a deviation until a newer version replaces it. */
    val installedFaulty: Boolean get() = installed in badVersions

    /** Faulty versions that are no longer installed: history, never installed again. */
    val earlierFaulty: List<Long> get() = badVersions.filter { it != installed }
}
