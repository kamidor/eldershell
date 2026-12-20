package dev.eldershell.app.admin

import dev.eldershell.app.net.HttpSupport
import dev.eldershell.app.net.NetworkState
import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.report.ReportState
import dev.eldershell.app.report.SendResult
import dev.eldershell.app.report.telegram.CredentialsStatus
import dev.eldershell.app.report.telegram.TelegramTarget

/**
 * What the admin area knows about the Telegram report target: the credentials only masked ([credentials]), the
 * credentials identity (a random number, not a secret; null: unknown) and the automatic report's state ([state]; null:
 * the state store could not be read). Never the raw token or chat id.
 */
data class TelegramView(
    val credentials: CredentialsStatus = CredentialsStatus.NotConfigured,
    val identity: Long? = null,
    val state: ReportState? = ReportState(),
)

/** What the row "Telegram status" says. */
enum class TelegramStatusKind {
    /** The switch is off. */
    OFF,

    /** Switched on, no credentials stored. */
    NOT_SET_UP,

    /** Stopped until someone sets the target up again; [TelegramStatus.reason] says why. */
    SETUP_NEEDED,

    /** Several sends in a row were rejected; [TelegramStatus.reason] is the last one's id. */
    REJECTIONS,

    /** The last send failed and is tried again later; [TelegramStatus.reason] and [TelegramStatus.at]. */
    FAILED,

    /** Waits for a condition (network, unlock); [TelegramStatus.reason] is the technical id. */
    WAITING,

    /** The credentials could not be read this time. */
    CREDENTIALS_UNREADABLE,

    /** The automatic report's state could not be read. */
    STATE_UNREADABLE,

    /** Set up, nothing sent yet. */
    READY,

    /** Set up, last sent at [TelegramStatus.at]. */
    SENT,
}

/** One state of the row "Telegram status": [kind], its technical [reason] id (or empty), a wall time [at] (or 0). */
data class TelegramStatus(
    val kind: TelegramStatusKind,
    val indicator: Indicator,
    val reason: String = "",
    val at: Long = 0,
)

/** The status entry of the Telegram target in [StatusArea.REPORT]. */
const val REPORT_TELEGRAM = "telegram"

/**
 * The row "Telegram status" and the status entry from one derivation, so they cannot disagree. Precedence: switched
 * off (no problem), not set up, stored values broken, state unreadable, a stop that still holds, rejections in a row,
 * an unresolved failure (all [Indicator.DRIFT]: deviations), then the waits (locked, credentials unreadable, the
 * network now [networkProblem], a stored wait for another reason), then sent or ready.
 *
 * A stop and a back-off hold only for the credentials they came with, as in `ReportRunner`: a stop with an unknown
 * identity (0) never holds a run, one of other credentials is lifted by the next run; with the identity unknown now
 * ([TelegramView.identity] null) both are taken as holding. A stored network wait is not shown: the jobs wait for
 * their network without running, so only the network now ([networkProblem], see [NetworkUse.problem]) says it.
 */
fun telegramStatus(enabled: Boolean, view: TelegramView, networkProblem: String?): TelegramStatus {
    val credentials = view.credentials
    val state = view.state
    val identity = view.identity
    return when {
        !enabled -> TelegramStatus(TelegramStatusKind.OFF, Indicator.NOT_MANAGED)
        credentials is CredentialsStatus.NotConfigured -> TelegramStatus(TelegramStatusKind.NOT_SET_UP, Indicator.DRIFT)
        credentials is CredentialsStatus.Malformed ->
            TelegramStatus(TelegramStatusKind.SETUP_NEEDED, Indicator.DRIFT, TelegramTarget.CREDENTIALS_MALFORMED)
        state == null -> TelegramStatus(TelegramStatusKind.STATE_UNREADABLE, Indicator.DRIFT)
        state.stopped && state.stopIdentity != 0L && (identity == null || identity == state.stopIdentity) ->
            TelegramStatus(TelegramStatusKind.SETUP_NEEDED, Indicator.DRIFT, state.setupNeeded, state.setupNeededAt)
        state.rejectionsInRowWarning ->
            TelegramStatus(TelegramStatusKind.REJECTIONS, Indicator.DRIFT, state.lastRejected)
        state.failLevel > 0 && (state.failIdentity == 0L || identity == null || identity == state.failIdentity) ->
            TelegramStatus(TelegramStatusKind.FAILED, Indicator.DRIFT, state.lastError, state.lastErrorAt)
        credentials is CredentialsStatus.Locked ->
            TelegramStatus(TelegramStatusKind.WAITING, Indicator.OK, TelegramTarget.CREDENTIALS_LOCKED)
        credentials is CredentialsStatus.Unreadable ->
            TelegramStatus(TelegramStatusKind.CREDENTIALS_UNREADABLE, Indicator.UNKNOWN)
        networkProblem != null ->
            TelegramStatus(TelegramStatusKind.WAITING, Indicator.OK, HttpSupport.NETWORK_STOPPED + networkProblem)
        state.heldBack.isNotEmpty() && !state.heldBack.startsWith(HttpSupport.NETWORK_STOPPED) &&
            state.heldBackAt >= state.lastOkAt ->
            TelegramStatus(TelegramStatusKind.WAITING, Indicator.OK, state.heldBack, state.heldBackAt)
        state.lastOkAt > 0 -> TelegramStatus(TelegramStatusKind.SENT, Indicator.OK, at = state.lastOkAt)
        else -> TelegramStatus(TelegramStatusKind.READY, Indicator.OK)
    }
}

/**
 * Why "Only over Wi-Fi" holds the app's traffic back now ([NetworkUse.problem]); null: it may go now. The same rule
 * for updates and Telegram reports.
 */
val AdminSnapshot.networkProblem: String?
    get() = when {
        !updateWaitsForWifi -> null
        networkState == NetworkState.NONE -> NetworkUse.NO_NETWORK
        else -> NetworkUse.WAITS_FOR_UNMETERED
    }

/**
 * Why a Telegram report cannot go now for the network: no network at all ([NetworkUse.NO_NETWORK]) whatever "Only over
 * Wi-Fi" says (both report jobs need a network), else [networkProblem] (an unmetered network needed). Null: it may go.
 */
val AdminSnapshot.telegramNetworkProblem: String?
    get() = if (networkState == NetworkState.NONE) NetworkUse.NO_NETWORK else networkProblem

/** [telegramStatus] for [snap]: the switch as loaded; the network now ([telegramNetworkProblem]). */
fun telegramStatus(snap: AdminSnapshot): TelegramStatus = telegramStatus(
    snap.settings.telegramReportsEnabled,
    snap.telegram,
    snap.telegramNetworkProblem,
)

/**
 * The status entry of the Telegram target: only while the switch is on and the settings could be read (otherwise
 * the switch shown is only the default); null otherwise.
 */
fun telegramStatusEntry(snap: AdminSnapshot): StatusEntry? {
    if (!snap.settings.telegramReportsEnabled || snap.settingsFile.unreadable) return null
    return StatusEntry(StatusArea.REPORT, REPORT_TELEGRAM, telegramStatus(snap).indicator)
}

/** The row "Telegram status" is shown while the switch is on or credentials are stored (or may be). */
fun showsTelegramStatus(snap: AdminSnapshot): Boolean =
    snap.settings.telegramReportsEnabled || snap.telegram.credentials !is CredentialsStatus.NotConfigured

/** A setup error in plain words; [OTHER]: only its technical id is shown. */
enum class TelegramSetupCause {
    TOKEN_INVALID,
    BOT_BLOCKED,
    TOKEN_NOT_FOUND,
    CHAT_NOT_FOUND,
    CHAT_MIGRATED,
    NOT_CONFIGURED,
    CREDENTIALS_MALFORMED,
    OTHER,
}

/** The plain cause of a setup reason id ([SendResult.SetupNeeded.reason]); total. */
fun telegramSetupCause(id: String): TelegramSetupCause = when (id) {
    "http_401" -> TelegramSetupCause.TOKEN_INVALID
    "http_403" -> TelegramSetupCause.BOT_BLOCKED
    "http_404" -> TelegramSetupCause.TOKEN_NOT_FOUND
    "chat_not_found" -> TelegramSetupCause.CHAT_NOT_FOUND
    "chat_migrated" -> TelegramSetupCause.CHAT_MIGRATED
    TelegramTarget.NOT_CONFIGURED -> TelegramSetupCause.NOT_CONFIGURED
    TelegramTarget.CREDENTIALS_MALFORMED -> TelegramSetupCause.CREDENTIALS_MALFORMED
    else -> TelegramSetupCause.OTHER
}

/** Why a send waits, in plain words; [OTHER]: only its technical id is shown. */
enum class TelegramWaitCause { NEEDS_UNMETERED, NO_NETWORK, LOCKED, OTHER }

/** The plain cause of a held-back reason id (`network:no_unmetered_network`, `credentials_locked`); total. */
fun telegramWaitCause(id: String): TelegramWaitCause = when (id.removePrefix(HttpSupport.NETWORK_STOPPED)) {
    NetworkUse.WAITS_FOR_UNMETERED -> TelegramWaitCause.NEEDS_UNMETERED
    NetworkUse.NO_NETWORK -> TelegramWaitCause.NO_NETWORK
    TelegramTarget.CREDENTIALS_LOCKED -> TelegramWaitCause.LOCKED
    else -> TelegramWaitCause.OTHER
}

/** What "Send test message" came to, for its inline text. */
sealed interface TelegramTestOutcome {
    data object Sent : TelegramTestOutcome

    /** Not sent, nothing failed: it waits for [reason] (an unmetered network, a network, the unlock). */
    data class NotNow(val reason: String) : TelegramTestOutcome

    /** The setup is wrong: [reason] (see [telegramSetupCause]). */
    data class SetupNeeded(val reason: String) : TelegramTestOutcome

    /** Failed with [reason]; [waitSeconds]: the wait Telegram asked for (`http_429`), else null. */
    data class Failed(val reason: String, val waitSeconds: Long? = null) : TelegramTestOutcome
}

/** Maps the result of a test send; total. */
fun telegramTestOutcome(result: SendResult): TelegramTestOutcome = when (result) {
    SendResult.Ok -> TelegramTestOutcome.Sent
    is SendResult.HeldBack -> TelegramTestOutcome.NotNow(result.reason)
    is SendResult.SetupNeeded -> TelegramTestOutcome.SetupNeeded(result.reason)
    is SendResult.RetryLater -> TelegramTestOutcome.Failed(result.reason, result.retryAfterSeconds)
    is SendResult.Rejected -> TelegramTestOutcome.Failed(result.reason)
}
