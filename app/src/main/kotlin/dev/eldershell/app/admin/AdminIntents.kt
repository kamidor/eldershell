package dev.eldershell.app.admin

import android.content.Intent
import android.provider.ContactsContract
import android.provider.Settings

/** Intents for the system apps the admin screen opens. Starting them may fail; the caller must catch. */
object AdminIntents {
    fun settings() = Intent(Settings.ACTION_SETTINGS)
    fun phone() = Intent(Intent.ACTION_DIAL)
    const val PLAY_STORE_PACKAGE = "com.android.vending"

    /** Launch intent of the Play Store. Fails with ActivityNotFoundException when it is not installed. */
    fun playStore() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setPackage(PLAY_STORE_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun contacts() = Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)

    /** The system list of apps with notification access (app button marker). */
    fun notificationListenerSettings() = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
}
