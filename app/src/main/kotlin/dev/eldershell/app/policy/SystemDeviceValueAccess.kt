package dev.eldershell.app.policy

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * [DeviceValueAccess] on the phone: `Settings.Secure` / `Settings.System` by key name. WRITE_SECURE_SETTINGS is a
 * permission granted with `pm grant`; WRITE_SETTINGS an app-op ([Settings.System.canWrite]). Reading a hidden key
 * that is not `@Readable` throws a SecurityException in a release build (see [DeviceValueKeys]).
 */
class SystemDeviceValueAccess(context: Context) : DeviceValueAccess {
    private val context: Context = context.applicationContext ?: context

    override fun granted(grant: DeviceValueGrant): Boolean = when (grant) {
        DeviceValueGrant.WRITE_SECURE_SETTINGS ->
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        DeviceValueGrant.WRITE_SETTINGS -> Settings.System.canWrite(context)
    }

    override fun read(table: SettingsTable, key: String): String? = when (table) {
        SettingsTable.SECURE -> Settings.Secure.getString(context.contentResolver, key)
        SettingsTable.SYSTEM -> Settings.System.getString(context.contentResolver, key)
    }

    override fun write(table: SettingsTable, key: String, value: String): Boolean = when (table) {
        SettingsTable.SECURE -> Settings.Secure.putString(context.contentResolver, key, value)
        SettingsTable.SYSTEM -> Settings.System.putString(context.contentResolver, key, value)
    }
}
