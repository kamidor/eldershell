package dev.eldershell.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import java.io.File

/**
 * Silent install of the own package through a [PackageInstaller] session (Device Owner only: otherwise Android asks
 * the user, and the app never shows that prompt). [prepare] writes the APK into a new session; the caller persists the
 * pending install and then calls [commit]. The result comes to [UpdateStatusReceiver]; on a self-update Android kills
 * the process and the new version resolves the result (see `UpdateMachine.recover`). Every method may throw.
 */
class SessionInstaller(private val context: Context) {
    private val installer: PackageInstaller get() = context.packageManager.packageInstaller

    /** A new session bound to the own package with [apk] written and synced; returns its id. */
    fun prepare(apk: File): Int {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            // Android refuses the session if the APK is another package: never a silent install of anything else.
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            setInstallReason(PackageManager.INSTALL_REASON_POLICY)
            setSize(apk.length())
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, BUFFER_BYTES) }
                    session.fsync(out)
                }
            }
        } catch (t: Throwable) {
            abandon(id)
            throw t
        }
        return id
    }

    fun commit(sessionId: Int) {
        installer.openSession(sessionId).use { it.commit(statusSender(sessionId).intentSender) }
    }

    /** Whether [sessionId] still exists and is active (not yet finished by the system). */
    fun isActive(sessionId: Int): Boolean = installer.getSessionInfo(sessionId)?.isActive == true

    /** Every session this app created that still exists. */
    fun ownSessions(): List<Int> = installer.mySessions.map { it.sessionId }

    /** Never throws. */
    fun abandon(sessionId: Int) {
        try {
            installer.abandonSession(sessionId)
        } catch (t: Throwable) {
            // Gone already, or not ours: nothing left to abandon.
        }
    }

    // Mutable: the installer adds the status extras. Explicit component, so only this app's receiver gets it.
    private fun statusSender(sessionId: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        sessionId,
        Intent(context, UpdateStatusReceiver::class.java).setPackage(context.packageName)
            .putExtra(UpdateStatusReceiver.EXTRA_SESSION, sessionId),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
