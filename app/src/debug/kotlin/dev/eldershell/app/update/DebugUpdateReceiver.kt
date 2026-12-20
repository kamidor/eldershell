package dev.eldershell.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.policy.ReceiverWork
import dev.eldershell.app.work.RunControl
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Debug builds only. Drives the updater from adb and logs under the tag `ElderShellUpdate`:
 *
 *     adb shell am broadcast -n dev.eldershell.app/.update.DebugUpdateReceiver -a <action>
 *
 * Actions: `update_base_url --es url http://127.0.0.1:<port>` points the updater at a local test server (reached
 * through `adb reverse`; only loopback URLs are accepted), `update_base_url_reset` back to the build's repository on
 * GitHub; `update_status`; `update_check [--ez metered true]` ("Check now"); `update_now --el code <versionCode>
 * [--ez metered true]` ("Update now" after the confirmation, same conditions as the admin area); `metered`: the
 * confirmation allowed this one run over a metered network although "Only over Wi-Fi" is on; `update_network` (the
 * kind of active network and what the network rule says now); `update_run` (the scheduled run, with every condition);
 * `update_reset` drops the stored state and files (only while no install is pending).
 * Every action runs on a background thread; the updater's own steps run on its thread.
 */
class DebugUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext ?: context
        ReceiverWork.run("debug update ${intent.action}", pending::finish, executor) { handle(app, intent) }
    }

    private fun handle(context: Context, intent: Intent) {
        when (val action = intent.action) {
            "update_base_url", "update_base_url_reset" -> {
                val url = if (action == "update_base_url") intent.getStringExtra("url").orEmpty() else null
                val ok = DebugHooks.setUpdateBaseUrl(context, url)
                UpdateWork.endpointChanged()
                Log.i(UPDATE_TAG, "$action: ok=$ok endpoint=${UpdateWork.endpoint(context)?.releasesUrl}")
            }
            "update_status" -> status(context)
            "update_check" -> {
                val metered = intent.getBooleanExtra("metered", false)
                Log.i(UPDATE_TAG, "update_check: ${UpdateWork.checkNow(context, metered)}")
            }
            "update_now" -> {
                val code = intent.getLongExtra("code", -1)
                val metered = intent.getBooleanExtra("metered", false)
                Log.i(UPDATE_TAG, "update_now: code=$code ${UpdateWork.updateNow(context, code, metered)}")
            }
            "update_network" -> {
                val view = UpdateWork.networkView(context)
                Log.i(UPDATE_TAG, "update_network: problem=${view.problem} state=${view.state}")
            }
            "update_run" -> {
                val done = CountDownLatch(1)
                UpdateWork.runScheduled(context, RunControl()) { done.countDown() }
                done.await(RUN_WAIT_MINUTES, TimeUnit.MINUTES)
                Log.i(UPDATE_TAG, "update_run: done")
                status(context)
            }
            "update_reset" -> {
                if (UpdateWork.status(context)?.phase == Updater.INSTALLING) {
                    Log.i(UPDATE_TAG, "update_reset: refused, an install is pending")
                } else {
                    UpdateWork.reset(context)
                    Log.i(UPDATE_TAG, "update_reset: done")
                }
            }
            else -> Log.w(UPDATE_TAG, "unknown action $action")
        }
    }

    private fun status(context: Context) {
        val s = UpdateWork.status(context)
        if (s == null) {
            Log.i(UPDATE_TAG, "update_status: unavailable")
            return
        }
        Log.i(
            UPDATE_TAG,
            "update_status: configured=${s.configured} channel=${s.channel.id} delay=${s.delayDays} phase=${s.phase} " +
                "install=${s.install?.versionCode} waiting=${s.waiting?.versionCode} " +
                "lastCheck=${s.lastCheckResult} lastResult=${s.lastResult} lastError=${s.lastError} " +
                "blocked=${s.lastBlocked} bad=${s.badVersions} givenUp=${s.givenUp} probation=${s.probationCode}",
        )
    }

    private companion object {
        const val RUN_WAIT_MINUTES = 15L

        val executor by lazy {
            Executors.newSingleThreadExecutor { r -> Thread(r, "eldershell-debug-update").apply { isDaemon = true } }
        }
    }
}
