package dev.eldershell.app

import android.content.Intent
import android.provider.MediaStore
import dev.eldershell.app.apps.AppButton
import dev.eldershell.app.apps.AppTarget

/**
 * All tunables in one place. Values that are per-device settings (see `settings.DeviceSettings`) are only the
 * defaults here: a phone uses them until the value is changed in its admin area.
 */
object Config {
    const val MIN_RING_VOLUME_PERCENT = 70
    const val MIN_NOTIFICATION_VOLUME_PERCENT = 70
    const val CONFIRM_BEFORE_CALL = true

    /**
     * Call volume guard: at the start of every call the call volume is raised to the target, and during the
     * call it never stays below the floor (percent of the stream's range). Never lowered. Defaults of per-device
     * settings: the floor never below 30 %, the target never below the floor.
     */
    const val GUARD_CALL_VOLUME = true
    const val CALL_VOLUME_TARGET_PERCENT = 80
    const val CALL_VOLUME_FLOOR_PERCENT = 60

    /** Contacts stored on the SIM card are not shown: carriers preload service and premium-rate numbers there. */
    const val HIDE_SIM_CONTACTS = true

    /**
     * After every phone call (once the call has fully ended) the home screen is brought to the front, so the person
     * does not land in the Phone app's call log. Only as Device Owner; see `guard.ReturnHome`.
     */
    const val RETURN_HOME_AFTER_CALL = true

    /**
     * The app's own network traffic (the self-update) waits for a network Android does not count as metered (in
     * practice Wi-Fi; not mobile data): the person has no data flat rate. Default of a per-device setting; see
     * `net.NetworkUse`.
     */
    const val ONLY_UNMETERED_NETWORK = true

    /**
     * Device values (docs/administration.md, "Device values"): system settings the app keeps at their wanted value with
     * the grants `scripts/provision.sh` gives. Defaults of per-device settings: true means managed (the app sets the
     * value and sets it again when it changes), false leaves the phone's value alone. Kept: the emergency SOS gesture
     * (five presses of the power button) off, so no emergency call starts by accident (emergency numbers stay
     * dialable); the power button ends a call; the screen does not rotate.
     */
    const val KEEP_EMERGENCY_GESTURE_OFF = true
    const val KEEP_POWER_BUTTON_ENDS_CALL = true
    const val KEEP_AUTO_ROTATE_OFF = true

    /**
     * System font size in percent that the app keeps; 0: not managed (the phone's own value stays). Not managed by
     * default: the font size changes how every screen looks, the home screen included. Otherwise one of
     * `DeviceSettings.FONT_SCALE_CHOICES`.
     */
    const val FONT_SCALE_PERCENT = 0

    /**
     * A device value whose write threw or did not hold is not written again for this long. A value is set at most
     * [DEVICE_VALUE_MAX_RESTORES] times within this long; then it is left alone until the oldest of them is older: a
     * ROM that keeps resetting it would otherwise be fought on every 30-second tick (for the font size a system-wide
     * configuration change each time). Both per process.
     */
    const val DEVICE_VALUE_RETRY_MINUTES = 60
    const val DEVICE_VALUE_MAX_RESTORES = 5
    val EMERGENCY_NUMBERS = setOf("112", "110", "911")

    /** How long maintenance mode lifts the settings restrictions. */
    const val MAINTENANCE_MINUTES = 30
    const val ADMIN_LONG_PRESS_MILLIS = 3000L

    /** The default app of the home page's app button (a per-device setting, see `DeviceSettings.homeAppPackage`). */
    const val SIGNAL_PACKAGE = "org.thoughtcrime.securesms"

    /**
     * After the home page's app button opened a conversation through its notification: if the home screen is still in
     * front this long after the tap, the opening was dropped (some ROMs block it without an error) and the app starts
     * as from the Apps page.
     */
    const val CONVERSATION_OPEN_FALLBACK_MILLIS = 750L

    /**
     * Apps besides this one that cannot be uninstalled, force-stopped or have their data cleared, with the default
     * home app. On a phone with another home app that app takes Signal's place (`DeviceSettings.uninstallBlocked`).
     */
    val UNINSTALL_BLOCKED_PACKAGES = listOf(SIGNAL_PACKAGE)
    const val MAX_DIAL_DIGITS = 20
    const val CONFIRM_ARM_DELAY_MILLIS = 700L
    const val DOUBLE_CALL_GUARD_MILLIS = 1500L

    /** Marks the tile, the list row and "All contacts" of a contact whose call was missed. False switches it off. */
    const val SHOW_MISSED_CALLS = true

    /** A missed-call marker ends this long after the missed call, or earlier with a newer call with the contact. */
    const val MISSED_CALL_MARKER_HOURS = 48

    /**
     * Marks the home page's app button while that app has a notification (needs notification access). False switches
     * it off.
     */
    const val SHOW_SIGNAL_MARKER = true

    /**
     * Below this battery level, while not charging, the date line under the clock shows the charge hint ("Please
     * charge"). It goes when the charger is plugged in or the level is a few points above again. Default of a
     * per-device setting (10 to 50 %).
     */
    const val LOW_BATTERY_PERCENT = 20

    /**
     * Favourite tiles show the contact's photo as a round picture in place of the phone icon above the name, when it
     * has one. Off until the owner has decided; the layout of the tiles does not change either way.
     */
    const val SHOW_CONTACT_PHOTOS = false

    /** Entries the event archive keeps (docs/administration.md, "Event log"); the log itself keeps the newest 50. */
    const val EVENT_ARCHIVE_CAPACITY = 2000

    /** New log entries after which they are taken into the archive at the latest (besides every app start). */
    const val EVENT_ARCHIVE_TRANSFER_EVERY = 25

    /**
     * After a failed write of the event log (storage full), entries kept only in memory are not written again by the
     * guard tick or the admin refresh until this time has passed (monotonic clock). A new entry and the archive
     * transfer still write at once.
     */
    const val EVENT_LOG_RETRY_COOLDOWN_MILLIS = 5L * 60 * 1000

    /**
     * "Share events" sends the report as a file; only if the file cannot be written (storage full) it sends the report
     * as text, at most this many characters (the text passes Binder, about 1 MB, two bytes per character). Beyond it
     * the oldest events are left out, with a note in the report.
     */
    const val REPORT_SHARE_MAX_CHARS = 150_000

    /**
     * A shared report file younger than this survives an app start: the app it was shared to may read it only later,
     * through a restarted process. A reboot or the next share removes it anyway.
     */
    const val REPORT_FILE_GRACE_MILLIS = 10 * 60_000L

    /** Telegram report target: timeouts of one connection, as the updater's. */
    const val TELEGRAM_CONNECT_TIMEOUT_MILLIS = 15_000
    const val TELEGRAM_READ_TIMEOUT_MILLIS = 30_000

    /** Telegram: the whole request (upload and answer) of a message, and of a report file, ends by then. */
    const val TELEGRAM_MESSAGE_DEADLINE_MILLIS = 60_000L
    const val TELEGRAM_DOCUMENT_DEADLINE_MILLIS = 90_000L

    /** Telegram: the admin area's test message is given up after this (the message's deadline plus a margin). */
    const val TELEGRAM_TEST_TIMEOUT_MILLIS = 90_000L

    /**
     * Telegram: after a test message went through, the admin area waits at most this long for the automatic report
     * to lift its stop, so the status shown next to the result already shows it.
     */
    const val TELEGRAM_TEST_APPLY_WAIT_MILLIS = 2_000L

    /** Telegram: largest request body sent (the report file is cut to fit), and largest answer read. */
    const val TELEGRAM_MAX_UPLOAD_BYTES = 1 shl 20
    const val TELEGRAM_MAX_RESPONSE_BYTES = 64 * 1024L

    /** Telegram: longest message text and file caption (Telegram allows 4096 and 1024). */
    const val TELEGRAM_MAX_MESSAGE_CHARS = 3_800
    const val TELEGRAM_MAX_CAPTION_CHARS = 1_000

    /** Automatic reports to the Telegram chat (daily, after important events): off until the caretaker sets it up. */
    const val TELEGRAM_REPORTS_ENABLED = false

    /** Automatic reports: an alert waits this long after the newest important event, so a burst becomes one alert. */
    const val REPORT_COALESCE_MILLIS = 30_000L

    /** Automatic reports: at least this long between two alerts (later events are bundled into the next one). */
    const val REPORT_ALERT_COOLDOWN_MILLIS = 15 * 60_000L

    /** Automatic reports: at most this many alerts within [REPORT_ALERT_WINDOW_MILLIS]; then alerts pause. */
    const val REPORT_MAX_ALERTS = 10
    const val REPORT_ALERT_WINDOW_MILLIS = 24 * 60 * 60_000L

    /**
     * Automatic reports: the alive notice (a daily sign of life) is due this long after the last one: 24 hours less one
     * hour of slack, so the periodic job (every 6 h, flex 1 h) does not push it a whole run later each day.
     */
    const val REPORT_ALIVE_PERIOD_MILLIS = (24 - 1) * 60 * 60_000L

    /**
     * Automatic reports: at least this long between two attempts (accepted or refused) of a report document sent only
     * because the device status deviations changed; documents after an alert or an unreadable status keep their own
     * schedule. Shorter than the periodic report job's rhythm (6 h, 1 h flex), so each of its runs may attempt one.
     */
    const val REPORT_DEVIATION_SPACING_MILLIS = 4 * 60 * 60_000L

    /** Automatic reports: waits after the 1st, 2nd, ... failed send in a row (the last one repeats), plus jitter. */
    val REPORT_BACKOFF_MILLIS = listOf(2L, 5L, 15L, 30L, 60L, 180L, 360L).map { it * 60_000L }
    const val REPORT_BACKOFF_JITTER = 0.10

    /** Automatic reports: longest wait a server may ask for (`retry_after`); a longer one is cut to this. */
    const val REPORT_RETRY_AFTER_MAX_MILLIS = 24 * 60 * 60_000L

    /** Automatic reports: after this many failed sends in a row only the periodic job tries again. */
    const val REPORT_MAX_URGENT_FAILURES = 10

    /** Automatic reports: during a call a run waits this long (no failure). */
    const val REPORT_CALL_DEFER_MILLIS = 5 * 60_000L

    /**
     * Automatic reports: a send held back (no allowed network, credentials locked before the first unlock) is looked
     * at again after this long; the unlock sends no second signal.
     */
    const val REPORT_HELD_BACK_RECHECK_MILLIS = 15 * 60_000L

    /** Automatic reports: one send is given up after this long (longer than the target's own deadlines). */
    const val REPORT_SEND_TIMEOUT_MILLIS = 150_000L

    /** Automatic reports: stored times more than this far ahead of the wall clock mean the clock went back. */
    const val REPORT_CLOCK_TOLERANCE_MILLIS = 2 * 60 * 60_000L

    /** Automatic reports: this many rejected sends in a row are shown in the admin area (a wrong chat id). */
    const val REPORT_REJECTED_WARN_COUNT = 3

    /**
     * Automatic reports: a run still active after this long (monotonic clock, far beyond [REPORT_SEND_TIMEOUT_MILLIS])
     * counts as abandoned; the next run takes over and the old one's results are dropped.
     */
    const val REPORT_RUN_LEASE_MILLIS = 10 * 60_000L

    /** Automatic reports: a run that found another one active asks to be looked at again after this long. */
    const val REPORT_BUSY_RECHECK_MILLIS = 5 * 60_000L

    /** Automatic reports: the state store could not be read; nothing is sent, looked at again after this long. */
    const val REPORT_STATE_RECHECK_MILLIS = 15 * 60_000L

    /** Automatic reports: switched on with the crash-loop escape state unknown: asked again after this long. */
    const val REPORT_ESCAPE_RECHECK_MILLIS = 15 * 60_000L

    /** Automatic reports: the report document could not be built; it stays owed and is tried again after this long. */
    const val REPORT_BUILD_RETRY_MILLIS = 30 * 60_000L

    /**
     * Automatic reports: no run asks for its next one sooner than this (only a hook's "due now" is 0), and no job
     * runs sooner than this after a run was given up (job stopped, or its time was over).
     */
    const val REPORT_MIN_DELAY_MILLIS = 30_000L

    /**
     * Automatic reports: after `jobFinished` a run waits at most this long for the main thread to pass the finish
     * before it changes the jobs; a main thread stuck longer does not hold the outcome back.
     */
    const val REPORT_FINISH_BARRIER_MILLIS = 5_000L

    /**
     * Automatic reports: JobScheduler refused a report job (or threw) while the reports are on: a check is tried again
     * after these delays, one after the other, then after the last one again and again until the jobs are set up or
     * the reports are switched off.
     */
    val REPORT_SCHEDULE_RETRY_MILLIS = listOf(1L, 5L, 15L, 30L).map { it * 60_000L }

    /** Automatic reports: the periodic job's period and flex (a backstop; the alive notice is decided in the run). */
    const val REPORT_PERIOD_MILLIS = 6 * 60 * 60_000L
    const val REPORT_FLEX_MILLIS = 60 * 60_000L

    /**
     * Automatic reports: a job finishes on its own after this long even if its run has not returned (a send can
     * outlive its timeout); the run's late outcome then changes no schedule. Above three sends of
     * [REPORT_SEND_TIMEOUT_MILLIS] (alert, notice, document), below Android's job execution limit (10 min) and
     * [REPORT_RUN_LEASE_MILLIS].
     */
    const val REPORT_JOB_MAX_MILLIS = 8 * 60_000L

    /** Automatic reports: a check still running after this long no longer holds back the next one. */
    const val REPORT_CHECK_STUCK_MILLIS = 2 * 60_000L

    /** Automatic reports: at most this many worker threads (they end when idle). */
    const val REPORT_WORKER_THREADS = 3

    /** Self-update (docs/updates.md, "Updates"): no install within this long after a boot (automatic installs only). */
    const val UPDATE_BOOT_DELAY_MINUTES = 10

    /** Self-update channel of a new phone ("stable": releases only, after the delay); a per-device setting. */
    val UPDATE_CHANNEL = dev.eldershell.app.update.UpdateChannel.STABLE

    /** Days a stable release must be published before it is installed (per-device, 1 to 30). */
    const val UPDATE_DELAY_DAYS = 7

    /** Default night window of the self-update (local hours; a per-device setting). */
    const val UPDATE_WINDOW_START_HOUR = 2
    const val UPDATE_WINDOW_END_HOUR = 5

    /** No install during a call or within this long after one (also not with "Update now"). */
    const val UPDATE_CALL_QUIET_MINUTES = 5

    /** Battery level every install needs, automatic or "Update now", charging or not. */
    const val UPDATE_BATTERY_MIN_PERCENT = 30

    /**
     * The installer's generic error (STATUS_FAILURE, or no status at all) gives a version up after this many failures.
     * It is the phone's error as often as the APK's, so it is counted apart from the failures of the candidate itself
     * and with a higher bound; each failure needs a new check first, so this takes several nights.
     */
    const val UPDATE_MAX_GENERIC_INSTALL_FAILURES = 5L

    /**
     * The one app button on the home page with its default app. Its layout is fixed: never add further buttons there.
     * Another app can be chosen per device (`DeviceSettings.homeAppPackage`).
     */
    val HOME_APP_BUTTON = AppButton(R.string.app_signal, AppTarget.Package(SIGNAL_PACKAGE))

    /**
     * Buttons of the Apps page, in display order. Append new apps at the END so that existing buttons never move.
     */
    val APP_BUTTONS = listOf(
        AppButton(R.string.app_camera, AppTarget.Action(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)),
        AppButton(R.string.app_gallery, AppTarget.Action(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)),
    )
}
