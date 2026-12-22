package dev.eldershell.app

import android.app.Application
import android.util.Log
import dev.eldershell.app.diag.Events
import dev.eldershell.app.markers.SignalNotificationListener
import dev.eldershell.app.policy.OldAppPolicyCleanup
import dev.eldershell.app.policy.PolicyApplier
import dev.eldershell.app.policy.crashGuard
import dev.eldershell.app.policy.installCrashRecorder
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.settings.SettingsApplied
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ElderShellApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // First, so the crash-loop escape below and every later hook can record; installing cannot throw.
        Events.install(this)
        // Also first: the crash handler counts crashes of a freshly installed update (probation) through it.
        dev.eldershell.app.update.UpdateWork.installProbation(this)
        // Before anything else: if the last starts crashed in a loop, lift the lock-in first.
        try {
            val crashes = crashGuard(this)
            // The crash history is only cleared once the escape went through; a failed one is retried next start.
            // escapeCrashLoop() records the escape in the event log.
            if (crashes.isEscapeDue()) {
                // A crash loop right after an update marks that version as bad (never offered again).
                dev.eldershell.app.update.UpdateWork.escaped()
                if (PolicyApplier(this).escapeCrashLoop()) crashes.clear()
            }
        } catch (t: Throwable) {
            Log.w("ElderShellPolicy", "crash-loop check failed", t)
        }
        // Before any background work starts: a crash on one of its threads is counted (crash loop, probation, the
        // version's crash record) like any other.
        try {
            installCrashRecorder(this)
        } catch (t: Throwable) {
            Log.w("ElderShellPolicy", "crash recorder not installed", t)
        }
        // The log into its archive, in the background (until this first transfer, records schedule none).
        Events.startArchive()
        // Undoes what an earlier version did to other apps (hidden, notifications denied), on a thread of its own;
        // nothing waits for it.
        OldAppPolicyCleanup.request(this)
        // After the crash check, which must not depend on them: main-thread readers find the settings in the cache.
        DeviceSettingsStore.preload(this)
        afterSettingsLoaded()
        DebugHooks.install(this)
        // Calls are watched for the updater's quiet time from the start of every process, guard or not.
        dev.eldershell.app.update.CallQuietObserver.ensure(this)
        // A report file of an earlier "Share events" is not kept (once unlocked, after a grace period: the receiving
        // app may be what started this process); background thread, never throws.
        dev.eldershell.app.report.CacheReportFiles.deleteLater(this, Config.REPORT_FILE_GRACE_MILLIS)
        // Resolves an update the previous process left (also the restart after a self-update); background only.
        dev.eldershell.app.update.UpdateWork.onProcessStart(this)
        // The automatic report's jobs follow the switch; an important event a crashed process left is picked up.
        // Background only; before the first unlock it does nothing (the unlock broadcast follows).
        dev.eldershell.app.report.ReportWork.onProcessStart(this)
        // ANRs and native crashes of earlier processes into the event log (recorded and reported, never counted as
        // crashes); after the report's start hook, which an important entry asks for a check. Background only.
        dev.eldershell.app.diag.ProcessExitWork.recordLater(this)
    }

    /**
     * What ran before the settings were loaded (`HomeActivity.onCreate` and the guard start apply the core policy
     * without the setting-dependent parts; the app marker stays off) runs once more with them, in the background.
     */
    private fun afterSettingsLoaded() {
        try {
            val store = DeviceSettingsStore.get(this)
            if (store.peek() != null) return
            CoroutineScope(Dispatchers.Default).launch {
                store.flow.first { it != null }
                try {
                    PolicyApplier(this@ElderShellApp).enforceCore()
                } catch (t: Throwable) {
                    Log.w("ElderShellPolicy", "enforce after the settings were loaded failed", t)
                }
                SignalNotificationListener.refresh()
                // The update job follows the loaded settings ("Only over Wi-Fi": its network requirement); a start
                // that could not read them left the job as it was.
                try {
                    dev.eldershell.app.update.UpdateWork.sync(this@ElderShellApp)
                } catch (t: Throwable) {
                    Log.w("ElderShellUpdate", "update job not synced after the settings were loaded", t)
                }
                dev.eldershell.app.report.ReportWork.settingsChanged(this@ElderShellApp)
                SettingsApplied.signal()
            }
        } catch (t: Throwable) {
            Log.w("ElderShellPolicy", "settings watch not started", t)
        }
    }
}
