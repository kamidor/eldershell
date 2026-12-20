package dev.eldershell.app

import android.app.Application
import android.content.Context

/** Release builds have no debug hooks; the debug source set has the real one. */
object DebugHooks {
    /** Release builds can never point the updater anywhere but the GitHub API (see `update.UpdateWork.endpoint`). */
    const val UPDATE_TEST_SEAM = false

    /** Release builds can never point the Telegram target anywhere but `api.telegram.org` (`TelegramWiring.endpoint`). */
    const val TELEGRAM_TEST_SEAM = false

    @Suppress("UNUSED_PARAMETER")
    fun install(app: Application) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun failForegroundStart(context: Context) = false

    @Suppress("UNUSED_PARAMETER")
    fun markerPackage(context: Context): String? = null

    @Suppress("UNUSED_PARAMETER")
    fun updateBaseUrl(context: Context): String? = null

    @Suppress("UNUSED_PARAMETER")
    fun telegramBaseUrl(context: Context): String? = null
}
