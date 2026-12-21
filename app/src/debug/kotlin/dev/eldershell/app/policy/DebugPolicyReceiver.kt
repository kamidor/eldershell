package dev.eldershell.app.policy

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.admin.SystemAdminBackend
import dev.eldershell.app.admin.deviceValueIndicator
import dev.eldershell.app.admin.policyRows
import dev.eldershell.app.admin.statusEntries
import dev.eldershell.app.admin.statusSummary
import dev.eldershell.app.diag.ClearOutcome
import dev.eldershell.app.diag.EventArchive
import dev.eldershell.app.diag.Events
import dev.eldershell.app.guard.GUARD_TAG
import dev.eldershell.app.guard.VolumeGuardService
import dev.eldershell.app.guard.guardStatus
import dev.eldershell.app.markers.SignalNotificationListener
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.DeviceSettingsStore
import dev.eldershell.app.settings.SettingsCodec
import dev.eldershell.app.settings.SettingsDocuments
import dev.eldershell.app.settings.SettingsTransfer
import java.time.ZoneId

/**
 * Debug builds only. Drives [PolicyApplier] from adb and logs the result under the tag `ElderShellPolicy`:
 *
 *     adb shell am broadcast -n dev.eldershell.app/.policy.DebugPolicyReceiver -a <action> [--el millis <n>]
 *
 * Actions: `status`, `apply`, `enforce`, `start_maintenance` (optional `millis` shortens the window),
 * `end_maintenance` (the admin area's switch: maintenance mode only), `end_escape` ("Turn restrictions back on": the
 * crash-loop escape and maintenance mode), `release`, `crash_on_start` (the next `--ei count <n>` activity starts crash, default 12),
 * `no_crash`.
 *
 * Guard actions (logged under `ElderShellGuard`): `guard_status`, `guard_start`, `guard_stop`,
 * `guard_fail_foreground` / `guard_fail_foreground_off` (simulate a failing `startForeground`).
 *
 * Marker actions (logged under `ElderShellMarker`): `marker_package --es package <pkg>` makes the app button marker
 * watch `<pkg>` instead of the home app (e.g. `com.android.shell` for `cmd notification post`),
 * `marker_package_reset`.
 *
 * Event log actions (logged under `ElderShellEvents`): `events` takes the log into the archive and prints
 * the archive, oldest first; `events_clear` empties log and archive (like "Clear all events").
 *
 * The one-way clean-up of what an earlier version did to other apps ([OldAppPolicyCleanup], logged under
 * `ElderShellPolicy`): `old_app_policies_stage --es package <pkg>` does what such a version did, as Device Owner:
 * denies the package's POST_NOTIFICATIONS, hides it and records it in the old record file (only for
 * `com.android.chrome`, the acceptance test's package; anything else is refused)
 * (`old_app_policies_stage: package=<pkg> hidden=<b> denied=<b> recorded=<b>`); `old_app_policies_cleanup --es
 * package <pkg>` runs the clean-up and prints `old_app_policies_cleanup: complete=<b> package=<pkg> hidden=<b>
 * denied=<b> records=<b>`. `enforce_timing` logs how long the parts of the app-start enforce take.
 *
 * Per-device settings (logged under `ElderShellPolicy`), written through the admin backend like a change in the admin
 * area, with the same follow-up (enforce, guard check, marker listener, update job):
 * `settings_set --es key <key> --es value <value>` (codec text form, e.g. `managed.no_add_user` `false`; an empty
 * value resets the key), `settings_reset` (all known keys to their defaults), `settings_show`.
 * Export and import without the file picker, through the same text, parser and document code as the admin area, on
 * a file in the app's external files directory (`/sdcard/Android/data/<package>/files/<name>`, reachable with
 * `adb push` / `adb pull`): `settings_export --es file <name>` writes it (`settings_export: ok=<bool> file=<path>`);
 * `settings_import --es file <name>` parses it and prints `settings_import: ok changes=[...] lowers=[...]
 * adjusted=[...] unknown=[...]` or `settings_import: refused <REASON> <detail>` or `settings_import: unreadable`;
 * with `--ez apply true` an accepted file is then applied like the admin area's confirmation (one write recorded as
 * `import`, one enforce): `settings_import: applied result=<DONE|CHANGED_MEANWHILE|FAILED> settings=[...]`.
 * `uninstall_blocked_list` prints every package whose uninstall is blocked, as the release's sweep reads it (also
 * without Device Owner), after `user_control_disabled_list: [...]` (force stop and clear data blocked).
 * `admin_status` prints what the admin screen derives from its snapshot: `admin_row: <id> <Indicator>` per policy
 * row and `admin_device_value: <id> <Indicator>` per device value, then `admin_status: drift=<n> [<area>:<key>, ...]`
 * (the status card's deviations). `device_values` prints `device_value: <id> <STATE> actual=<text,...>
 * problem=<PROBLEM|none> written=<bool>` per device value as the admin area reads it (docs/administration.md, "Device
 * values"), then `device_values: done`.
 *
 * Every action runs on a background thread of its own (the broadcast is finished afterwards), and nothing it throws
 * reaches the crash handler.
 */
class DebugPolicyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext ?: context
        ReceiverWork.run("debug ${intent.action}", pending::finish, executor) { handle(app, intent) }
    }

    private fun handle(context: Context, intent: Intent) {
        val applier = PolicyApplier(context)
        val action = intent.action
        val results = when (action) {
            "status" -> applier.status()
            "apply" -> applier.apply()
            "enforce" -> {
                val start = SystemClock.elapsedRealtime()
                val failed = applier.enforce()
                Log.i(TAG, "enforce: failed=$failed took ${SystemClock.elapsedRealtime() - start} ms")
                applier.status()
            }
            // Through the admin backend, so these are recorded in the event log like the admin screen's actions.
            "start_maintenance" -> {
                val millis = intent.getLongExtra("millis", 0)
                SystemAdminBackend(context).startMaintenance(millis.takeIf { it > 0 })
                applier.status()
            }
            "end_maintenance" -> {
                val ended = SystemAdminBackend(context).endMaintenance()
                Log.i(TAG, "end_maintenance: stored=$ended")
                applier.status()
            }
            "end_escape" -> {
                val ended = SystemAdminBackend(context).endEscape()
                Log.i(TAG, "end_escape: stored=$ended")
                applier.status()
            }
            "settings_set", "settings_reset" -> {
                val key = intent.getStringExtra("key").orEmpty()
                val value = intent.getStringExtra("value").orEmpty()
                val change: (DeviceSettings) -> DeviceSettings = if (action == "settings_reset") {
                    { DeviceSettings.DEFAULTS }
                } else {
                    { SettingsCodec.decode(SettingsCodec.encode(it) + (key to value)).settings }
                }
                val followed = SystemAdminBackend(context).updateSettings("debug", change)
                // Nothing stored: enforced anyway, so a clean-up run still leaves the policy as the stored settings say.
                val failed = followed ?: applier.enforce()
                val line = settingsLine(DeviceSettingsStore.get(context))
                Log.i(TAG, "$action: stored=${followed != null} settings=[$line] enforce failed=$failed")
                applier.status()
            }
            "admin_status" -> {
                val snap = SystemAdminBackend(context).snapshot()
                for ((item, indicator) in policyRows(snap)) Log.i(TAG, "admin_row: ${item.id} ${indicator.name}")
                for (value in snap.deviceValues) {
                    Log.i(TAG, "admin_device_value: ${value.value.id} ${deviceValueIndicator(snap, value).name}")
                }
                val summary = statusSummary(statusEntries(snap))
                Log.i(
                    TAG,
                    "admin_status: drift=${summary.driftCount} ${summary.drifting.map { "${it.area}:${it.key}" }}",
                )
                return
            }
            "settings_export", "settings_import" -> {
                transfer(context, intent, export = action == "settings_export")
                return
            }
            "device_values" -> {
                for (v in applier.deviceValues()) {
                    val actual = v.actual.joinToString(",") { it ?: "null" }
                    Log.i(
                        TAG,
                        "device_value: ${v.value.id} ${v.state} actual=$actual problem=${v.problem ?: "none"} " +
                            "written=${v.written}",
                    )
                }
                Log.i(TAG, "device_values: done")
                return
            }
            "settings_show" -> {
                Log.i(TAG, "settings_show: [${settingsLine(DeviceSettingsStore.get(context))}]")
                return
            }
            "uninstall_blocked_list" -> {
                val dpm = context.getSystemService(DevicePolicyManager::class.java)
                val admin = ComponentName(context, AdminReceiver::class.java)
                // Once Device Owner is gone the app is no admin: the query then runs without one (any caller may).
                val asAdmin = try {
                    if (dpm.isAdminActive(admin)) admin else null
                } catch (e: Exception) {
                    null
                }
                val line = try {
                    context.packageManager.getInstalledApplications(
                        android.content.pm.PackageManager.ApplicationInfoFlags.of(
                            android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong(),
                        ),
                    ).map { it.packageName }.filter { dpm.isUninstallBlocked(asAdmin, it) }.sorted().toString()
                } catch (e: Exception) {
                    "failed: $e"
                }
                // Force stop and clear data: only the Device Owner can read the list.
                val userControl = try {
                    dpm.getUserControlDisabledPackages(admin).sorted().toString()
                } catch (e: Exception) {
                    "failed: $e"
                }
                Log.i(TAG, "user_control_disabled_list: $userControl")
                Log.i(TAG, "uninstall_blocked_list: $line")
                return
            }
            "release" -> {
                val result = SystemAdminBackend(context).release()
                Log.i(TAG, "release: released=${result.released} failed=${result.failedSteps.map { it.id }}")
                applier.status()
            }
            "crash_on_start", "no_crash" -> {
                val count = if (action == "crash_on_start") intent.getIntExtra("count", DEFAULT_CRASH_COUNT) else 0
                val ok = DebugHooks.setCrashOnStart(context, count)
                Log.i(TAG, "$action set (count=$count, stored=$ok)")
                return
            }
            "guard_status" -> {
                val s = guardStatus(context)
                Log.i(
                    GUARD_TAG,
                    "guard_status at=${SystemClock.elapsedRealtime()} running=${s.running} " +
                        "checks=${VolumeGuardService.checks} " +
                        "deferredForCall=${s.deferredForCall} policyAccess=${s.policyAccess} " +
                        "notificationsAllowed=${s.notificationsAllowed} record=${s.record}",
                )
                return
            }
            "guard_start" -> {
                VolumeGuardService.start(context, "debug", force = true)
                Log.i(GUARD_TAG, "guard_start requested")
                return
            }
            "guard_stop" -> {
                VolumeGuardService.stop(context)
                Log.i(GUARD_TAG, "guard_stop requested")
                return
            }
            "guard_fail_foreground", "guard_fail_foreground_off" -> {
                DebugHooks.setFailForegroundStart(context, action == "guard_fail_foreground")
                Log.i(GUARD_TAG, "$action set")
                return
            }
            "marker_package", "marker_package_reset" -> {
                val pkg = if (action == "marker_package") intent.getStringExtra("package") else null
                DebugHooks.setMarkerPackage(context, pkg)
                SignalNotificationListener.refresh()
                Log.i("ElderShellMarker", "$action: watching ${SignalNotificationListener.markerPackage(context)}")
                return
            }
            "old_app_policies_stage" -> {
                Log.i(TAG, "old_app_policies_stage: ${stageOldAppPolicies(context, intent.getStringExtra("package"))}")
                return
            }
            "old_app_policies_cleanup" -> {
                val complete = OldAppPolicyCleanup.run(context)
                val pkg = intent.getStringExtra("package").orEmpty()
                Log.i(TAG, "old_app_policies_cleanup: complete=$complete ${oldAppPolicyState(context, pkg)}")
                return
            }
            "enforce_timing" -> {
                val t0 = SystemClock.elapsedRealtime()
                val fresh = PolicyApplier(context)
                val t1 = SystemClock.elapsedRealtime()
                fresh.enforceCore()
                val t2 = SystemClock.elapsedRealtime()
                fresh.sweepUninstallBlocks()
                val t3 = SystemClock.elapsedRealtime()
                Log.i(
                    TAG,
                    "enforce_timing: constructor=${t1 - t0} ms enforceCore=${t2 - t1} ms sweep=${t3 - t2} ms " +
                        "deviceOwner=${fresh.isDeviceOwner()}",
                )
                return
            }
            "events" -> {
                val entries = Events.archive()
                if (entries == null) {
                    Log.w(EVENTS_TAG, "events: archive not available")
                    return
                }
                Log.i(EVENTS_TAG, "events: ${entries.size} archive entries, build ${Events.buildVersion()}")
                for (e in entries) Log.i(EVENTS_TAG, EventArchive.describe(e, ZoneId.systemDefault()))
                return
            }
            "events_clear" -> {
                val outcome = Events.clear()
                Log.i(EVENTS_TAG, if (outcome == ClearOutcome.CLEARED) "events_clear done" else "events_clear $outcome")
                return
            }
            else -> {
                Log.w(TAG, "unknown action $action")
                return
            }
        }
        Log.i(
            TAG,
            "$action: deviceOwner=${applier.isDeviceOwner()} escaped=${applier.isEscaped()} " +
                "maintenanceRemainingMillis=${applier.maintenanceRemainingMillis()}",
        )
        for (r in results) {
            val managed = if (r.managed) "" else " managed=false"
            val label = r.labelArg?.let { context.getString(r.labelRes, it) } ?: context.getString(r.labelRes)
            Log.i(TAG, "$action: ${r.id} ${r.state} \"$label\"$managed")
        }
    }

    /**
     * What an earlier version did to [pkg]: notifications denied, then hidden (a hidden app refuses grant changes),
     * and recorded in its record file and mark. As Device Owner only, and only on [OLD_POLICY_TEST_PACKAGE] (the
     * acceptance test's): this hook must never hide anything else, also not on a phone with a debug build.
     */
    private fun stageOldAppPolicies(context: Context, pkg: String?): String = try {
        require(pkg == OLD_POLICY_TEST_PACKAGE) { "only $OLD_POLICY_TEST_PACKAGE may be staged" }
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(context, AdminReceiver::class.java)
        check(dpm.isDeviceOwnerApp(context.packageName)) { "not Device Owner" }
        dpm.setPermissionGrantState(
            admin,
            pkg,
            Restrictions.POST_NOTIFICATIONS,
            DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED,
        )
        dpm.setApplicationHidden(admin, pkg, true)
        val recorded = DeviceProtectedStore(context, DpmOldAppPolicyOps.RECORD_FILE).putAll(
            mapOf("hidden_packages" to pkg, "notifications_denied_packages" to pkg),
        ) && DeviceProtectedStore(context).putLong(DpmOldAppPolicyOps.OLD_MARK, 1L)
        "${oldAppPolicyState(context, pkg).substringBefore(" records=")} recorded=$recorded"
    } catch (e: Exception) {
        "package=$pkg failed: ${e.javaClass.simpleName}"
    }

    /** `package=<pkg> hidden=<b> denied=<b> records=<b>` as this admin reads it. */
    private fun oldAppPolicyState(context: Context, pkg: String): String = try {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(context, AdminReceiver::class.java)
        val hidden = dpm.isApplicationHidden(admin, pkg)
        val denied = dpm.getPermissionGrantState(admin, pkg, Restrictions.POST_NOTIFICATIONS) ==
            DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
        val prefs = java.io.File(context.createDeviceProtectedStorageContext().dataDir, "shared_prefs")
        val records = recordFileExists(prefs, DpmOldAppPolicyOps.RECORD_FILE) ||
            DeviceProtectedStore(context).getLong(DpmOldAppPolicyOps.OLD_MARK) != null
        "package=$pkg hidden=$hidden denied=$denied records=$records"
    } catch (e: Exception) {
        "package=$pkg failed: ${e.javaClass.simpleName}"
    }

    private fun transfer(context: Context, intent: Intent, export: Boolean) {
        val name = intent.getStringExtra("file").orEmpty()
        val dir = context.getExternalFilesDir(null)
        if (dir == null || name.isEmpty() || '/' in name) {
            Log.i(TAG, "settings_${if (export) "export" else "import"}: failed no file name or no external files dir")
            return
        }
        val file = java.io.File(dir, name)
        val uri = android.net.Uri.fromFile(file)
        val store = DeviceSettingsStore.get(context)
        if (export) {
            val source = store.exportSource()
            if (source == null) {
                Log.i(TAG, "settings_export: unreadable file=$file")
                return
            }
            val text = SettingsTransfer.exportText(
                source.settings,
                SettingsDocuments.appVersion(),
                source.newerVersion,
                source.unknownKeys,
            )
            val partial = source.newerVersion != null || source.unknownKeys.isNotEmpty()
            Log.i(
                TAG,
                "settings_export: ok=${SettingsDocuments.write(context.contentResolver, uri, text)} partial=$partial file=$file",
            )
            return
        }
        val bytes = SettingsDocuments.read(context.contentResolver, uri)
        val parsed = if (bytes == null) null else SettingsTransfer.parse(bytes)
        when (parsed) {
            null -> Log.i(TAG, "settings_import: unreadable")
            is SettingsTransfer.Parsed.Refused -> Log.i(
                TAG,
                "settings_import: refused ${parsed.reason} ${parsed.detail.orEmpty()}",
            )
            is SettingsTransfer.Parsed.Ok -> {
                val before = store.currentOrNull()
                if (before == null) {
                    Log.i(TAG, "settings_import: blocked settings unreadable")
                    return
                }
                val changes = SettingsCodec.diff(before, parsed.settings)
                Log.i(
                    TAG,
                    "settings_import: ok changes=[${SettingsCodec.describe(changes)}] " +
                        "lowers=${SettingsCodec.lowersProtection(changes).map { it.key }} " +
                        "adjusted=${parsed.adjusted.map { "${it.key}:${it.inFile}->${it.used}" }} unknown=${parsed.unknownKeys}",
                )
                if (intent.getBooleanExtra("apply", false)) {
                    val result = SystemAdminBackend(context).importSettings(before, parsed.settings)
                    Log.i(TAG, "settings_import: applied result=$result settings=[${settingsLine(store)}]")
                }
            }
        }
    }

    /** The stored deviations and the schema version as one line of the codec's text form. */
    private fun settingsLine(store: DeviceSettingsStore): String {
        val decoded = store.decoded()
        val values = SettingsCodec.encode(decoded.settings) + (SettingsCodec.KEY_VERSION to decoded.version.toString())
        return SettingsCodec.toText(values).replace('\n', ' ') +
            if (decoded.problems.isEmpty()) "" else " problems=${decoded.problems}"
    }

    private companion object {
        const val TAG = "ElderShellPolicy"
        const val DEFAULT_CRASH_COUNT = 12
        const val EVENTS_TAG = "ElderShellEvents"

        /** The only package `old_app_policies_stage` may hide (the acceptance test's CLEANUP_TEST_PACKAGE). */
        const val OLD_POLICY_TEST_PACKAGE = "com.android.chrome"

        val executor: java.util.concurrent.Executor by lazy {
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "eldershell-debug").apply {
                    isDaemon =
                        true
                }
            }
        }
    }
}
