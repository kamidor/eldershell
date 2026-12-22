package dev.eldershell.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log

/**
 * Status of an install session committed by [SessionInstaller]. Not exported: only the own PendingIntent sends it.
 * On a self-update it usually reaches the new version's process after the restart. Never throws.
 */
class UpdateStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            // No status at all reads as the generic STATUS_FAILURE, which never counts against the version itself.
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val session = intent.getIntExtra(EXTRA_SESSION, -1)
            Log.i(UPDATE_TAG, "install status session=$session status=$status")
            val pending = goAsync()
            UpdateWork.onInstallStatus(context, session, status, pending::finish)
        } catch (t: Throwable) {
            Log.w(UPDATE_TAG, "install status not handled", t)
        }
    }

    companion object {
        const val EXTRA_SESSION = "dev.eldershell.app.update.SESSION"
    }
}

const val UPDATE_TAG = "ElderShellUpdate"
