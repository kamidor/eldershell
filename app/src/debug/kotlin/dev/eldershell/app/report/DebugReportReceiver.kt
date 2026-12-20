package dev.eldershell.app.report

import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.admin.SystemAdminBackend
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.policy.ReceiverWork
import dev.eldershell.app.policy.finishSafely
import dev.eldershell.app.report.telegram.CredentialsStatus
import dev.eldershell.app.report.telegram.TelegramCredentials
import dev.eldershell.app.report.telegram.TelegramWiring
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.work.RunControl
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors

/**
 * Debug builds only. Drives the automatic report (Telegram) from adb, for the acceptance check 12r with the local
 * test server `scripts/TelegramTestServer.java`:
 *
 *     adb shell am broadcast -n dev.eldershell.app/.report.DebugReportReceiver -a <action> [extras]
 *
 * Actions: `report_base_url --es url http://127.0.0.1:<port>` points the target at the test server (loopback only,
 * through `DebugHooks.setTelegramBaseUrl`), `report_base_url_reset` back to the Bot API after clearing the credentials
 * (the URL stays if they cannot be cleared); `report_credentials --es
 * token <token> --es chat <chat id>` saves test credentials through the app's credential store (refused while no test
 * base URL is set, so this hook never sets up sends to the real Bot API), `report_credentials_clear`; both then tell
 * the report (`ReportWork.credentialsChanged`); `report_switch --ez on true|false` writes the per-device setting
 * `telegram_auto_send` through the admin backend, like the admin area (its follow-up runs the report's hook);
 * `report_event` records a `GUARD_SETUP_FAILED` event (an important one) through `Events`; `report_check` asks for a
 * check; `report_run` starts a run on the report workers as a job would (id [DEBUG_RUN_ID]; `ReportWork` logs `report
 * run 3799: <KIND> <reason> <next run ms> <applied>` when it ends); `report_test [--ez metered true]` sends a test
 * message through the target in a manual session, like the admin area's test button, and on success lifts a setup
 * stop (`ReportWork.manualSendSucceeded`); `report_run` and `report_test` are refused while no test base URL is set;
 * `report_state` prints the runner's state (no secrets: the credentials only
 * as their status); `report_reset` switches off, cancels both jobs, clears the credentials and then (only if they
 * were cleared) the test base URL, and forgets the report state (file and runner).
 *
 * Every action logs one line `debug <action>: <result>` under `ElderShellReport`. The token and the chat id are never
 * logged, not even test values. Nothing thrown reaches the crash handler; only class names are logged.
 */
class DebugReportReceiver : BroadcastReceiver() {
    // Everything guarded, the pending result included: finished here unless [ReceiverWork.run] took it over.
    override fun onReceive(context: Context, intent: Intent) {
        var pending: PendingResult? = null
        var handedOver = false
        try {
            val result = goAsync().also { pending = it }
            val app = context.applicationContext ?: context
            val action = intent.action.orEmpty()
            val worker = executor
            handedOver = true
            ReceiverWork.run("debug report", result::finish, worker) {
                try {
                    handle(app, action, intent)
                } catch (t: Throwable) {
                    log(action, "failed (${t.javaClass.simpleName})")
                }
            }
        } catch (t: Throwable) {
            log("receive", "failed (${t.javaClass.simpleName})")
            val result = pending
            if (!handedOver && result != null) finishSafely("debug report", result::finish)
        }
    }

    private fun handle(context: Context, action: String, intent: Intent) {
        when (action) {
            "report_base_url" -> {
                val ok = DebugHooks.setTelegramBaseUrl(context, intent.getStringExtra("url").orEmpty())
                log(action, "ok=$ok test_url=${DebugHooks.telegramBaseUrl(context) != null}")
            }
            // Credentials saved here are for the test URL only: they go first, and the URL stays if they cannot.
            "report_base_url_reset" -> {
                val cleared = TelegramWiring.credentials(context).clear()
                ReportWork.credentialsChanged(context)
                val ok = cleared && DebugHooks.setTelegramBaseUrl(context, null)
                val testUrl = DebugHooks.telegramBaseUrl(context) != null
                log(action, "ok=$ok test_url=$testUrl credentials_cleared=$cleared")
            }
            "report_credentials" -> {
                val credentials = TelegramCredentials.of(
                    intent.getStringExtra("token").orEmpty(),
                    intent.getStringExtra("chat").orEmpty(),
                )
                val result = when {
                    DebugHooks.telegramBaseUrl(context) == null -> "refused no test base URL"
                    credentials == null -> "refused invalid"
                    else -> "saved=${TelegramWiring.credentials(context).save(credentials)}"
                }
                ReportWork.credentialsChanged(context)
                log(action, result)
            }
            "report_credentials_clear" -> {
                val cleared = TelegramWiring.credentials(context).clear()
                ReportWork.credentialsChanged(context)
                log(action, "cleared=$cleared")
            }
            "report_switch" -> {
                val on = intent.getBooleanExtra("on", false)
                log(action, "on=$on stored=${switch(context, on)}")
            }
            "report_event" -> {
                Events.record(EventKind.GUARD_SETUP_FAILED, "debug_report_event")
                log(action, "recorded GUARD_SETUP_FAILED")
            }
            "report_check" -> {
                ReportWork.onProcessStart(context)
                log(action, "requested")
            }
            // This hook's own sends go to a test URL only, never to the Bot API.
            "report_run" -> if (DebugHooks.telegramBaseUrl(context) == null) {
                log(action, "refused no test base URL")
            } else {
                ReportWork.runJob(context, DEBUG_RUN_ID, RunControl()) {}
                log(action, "started id=$DEBUG_RUN_ID")
            }
            // On a thread of its own: the send may take a minute, and the broadcast is finished at once.
            "report_test" -> if (DebugHooks.telegramBaseUrl(context) == null) {
                log(action, "refused no test base URL")
            } else {
                val metered = intent.getBooleanExtra("metered", false)
                sends.execute {
                    try {
                        log(action, "${testSend(context, metered)} metered=$metered")
                    } catch (t: Throwable) {
                        log(action, "failed (${t.javaClass.simpleName})")
                    }
                }
            }
            "report_state" -> log(action, state(context))
            "report_reset" -> log(action, reset(context))
            else -> log(action, "unknown action")
        }
    }

    /** The switch through the admin backend (stored, then the same follow-up as the admin area). */
    private fun switch(context: Context, on: Boolean): Boolean =
        SystemAdminBackend(context).updateSettings("debug") { it.copy(telegramReportsEnabled = on) } != null

    /** A test message as the admin area sends it: manual session; a success lifts a stop for those credentials. */
    private fun testSend(context: Context, metered: Boolean): String {
        val target = TelegramWiring.target(context)
        val notice = ReportNotice(ReportNotice.Kind.TEST, TEST_TEXT)
        val attempt = runBlocking {
            withTimeoutOrNull(TEST_TIMEOUT_MILLIS) {
                target.sendNoticeTracked(notice, NetworkSendSession.manual(meteredAllowed = metered))
            }
        } ?: return "timeout"
        if (attempt.result == SendResult.Ok) ReportWork.manualSendSucceeded(context, attempt.identity)
        val kind = attempt.result.javaClass.simpleName
        return "${attempt.result.reason} result=$kind identity_known=${attempt.identity != null}"
    }

    private fun state(context: Context): String {
        val switch = try {
            DeviceSettingsStore.get(context).currentOrNull()?.telegramReportsEnabled?.toString()
        } catch (t: Throwable) {
            null
        } ?: "unreadable"
        val credentials = when (TelegramWiring.credentials(context).status()) {
            is CredentialsStatus.Configured -> "configured"
            CredentialsStatus.NotConfigured -> "not_configured"
            CredentialsStatus.Locked -> "locked"
            CredentialsStatus.Unreadable -> "unreadable"
            CredentialsStatus.Malformed -> "malformed"
        }
        val jobs = pendingJobs(context)
        val s = ReportWork.stateForDebug(context)
        val runner = if (s == null) {
            "state=unavailable"
        } else {
            val now = System.currentTimeMillis()
            "state_switch_on=${s.switchOn} alive_sent=${s.lastAliveAt > 0} report_sent=${s.lastReportAt > 0} " +
                "alerts=${s.alertTimes.size} setup_needed=${s.setupNeeded.ifEmpty { "-" }} fail_level=${s.failLevel} " +
                "retry_in_s=${((s.nextRetryAt - now) / 1000).coerceAtLeast(0)} " +
                "last_error=${s.lastError.ifEmpty { "-" }} held_back=${s.heldBack.ifEmpty { "-" }} " +
                "document_owed=${s.documentOwed} owed_alert=${s.owedAlert} baseline_owed=${s.baselineOwed}"
        }
        return "switch=$switch credentials=$credentials test_url=${DebugHooks.telegramBaseUrl(context) != null} " +
            "jobs=$jobs $runner"
    }

    private fun reset(context: Context): String {
        val off = switch(context, false)
        val scheduler = context.getSystemService(JobScheduler::class.java)
        var cancelled = true
        for (id in listOf(ReportSchedule.PERIODIC_JOB_ID, ReportSchedule.URGENT_JOB_ID)) {
            try {
                scheduler?.cancel(id)
            } catch (t: Throwable) {
                cancelled = false
            }
        }
        // The credentials before the URL; the URL stays if they could not be cleared.
        val cleared = TelegramWiring.credentials(context).clear()
        val urlReset = cleared && DebugHooks.setTelegramBaseUrl(context, null)
        // The runner dropped and the state file cleared in one step: a new runner loads the empty file.
        val stateCleared = ReportWork.resetForDebug(context)
        return "switch_off=$off jobs_cancelled=$cancelled credentials_cleared=$cleared url_reset=$urlReset " +
            "state_cleared=$stateCleared jobs=${pendingJobs(context)}"
    }

    /** The report jobs pending now, e.g. `[3703, 3704]`. */
    private fun pendingJobs(context: Context): String = try {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        listOf(ReportSchedule.PERIODIC_JOB_ID, ReportSchedule.URGENT_JOB_ID)
            .filter { scheduler?.getPendingJob(it) != null }
            .toString()
    } catch (t: Throwable) {
        "unknown"
    }

    private fun log(action: String, result: String) {
        try {
            Log.i(TAG, "debug $action: $result")
        } catch (t: Throwable) {
            // No log.
        }
    }

    private companion object {
        const val TAG = "ElderShellReport"

        /** The job id `report_run` runs under: neither report job, so it never takes over a real job's ticket. */
        const val DEBUG_RUN_ID = 3799
        const val TEST_TEXT = "ElderShell test message (debug hook)"
        const val TEST_TIMEOUT_MILLIS = 120_000L

        val executor by lazy {
            Executors.newSingleThreadExecutor { r -> Thread(r, "eldershell-debug-report").apply { isDaemon = true } }
        }

        val sends by lazy {
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "eldershell-debug-report-send").apply { isDaemon = true }
            }
        }
    }
}
