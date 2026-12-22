# Device Owner

What the app does as the phone's Device Owner: the restrictions, the volume guard, the home screen after a call,
the crash-loop escape, maintenance mode, and how to remove the Device Owner again.

## Restrictions (Device Owner only)

These eight settings restrictions are set (Android user restrictions; maintenance mode lifts exactly these):

| Restriction | Key |
| --- | --- |
| Airplane mode | `no_airplane_mode` |
| Mobile network settings | `no_config_mobile_networks` |
| Wi-Fi settings | `no_config_wifi` |
| Turning Wi-Fi on and off | `no_change_wifi_state` |
| Factory reset | `no_factory_reset` |
| Safe mode | `no_safe_boot` |
| Adding users | `no_add_user` |
| Changing the language | `no_config_locale` |

In addition:

- The app is set as the fixed home screen.
- Uninstalling, "Force stop" and "Clear storage" are blocked for the app itself and for the app on the home page
  (Signal unless another is chosen, see [Administration](administration.md#home-page-and-admin-area)). Android
  greys out these buttons for a Device Owner's own app anyway (observed on the emulator); the explicit block also
  covers manufacturer settings and cleaner apps that do not. On HyperOS this is not checked.
- The app grants itself the contacts, phone, notifications and call state permissions, and the call log permission
  while the missed-call marker is on. A Device Owner gets "Do Not Disturb" access automatically, but not the
  notification access the app button marker needs (see
  [Markers](user-guide.md#markers-missed-calls-and-new-signal-messages)).
- Restrictions, permission grants and uninstall blocks that an earlier version set and this one no longer wants are
  undone automatically. Restrictions that a vendor ROM or a later Android version attaches to the Device Owner are
  cleared best effort; a failure there is logged but does not block anything.
- The app does **not hide apps** and does **not block other apps' notifications**. The home screen already keeps
  other apps out of sight (only the Apps page opens apps, and only the ones put there), and hiding a preinstalled
  package can break calls or alerts if it is the wrong one. Switch off the notifications of unwanted apps by hand
  during setup (Settings, Notifications). An earlier version did hide apps and deny notifications; the app shows
  those apps again and sets their notification permission back to "default" (a denied one stays denied until it is
  allowed in Settings). "Remove Device Owner" does this once more; a removal with `dpm remove-active-admin` leaves
  such a denial fixed.
- The app needs `QUERY_ALL_PACKAGES` to block and unblock the uninstall of any package, also one without a launcher
  icon, and to find the hidden apps above. It is set up via adb, not distributed through Google Play, so the Play
  rules for this permission do not concern it.

Without a Device Owner the app runs normally but sets no restrictions; the admin area then reports "No Device Owner:
the restrictions are not enforced.". If a permission is missing, a large "Allow access" button appears on the home
page.

Nothing from the app is backed up or transferred when moving to a new phone. Only that the backup rules are in the
APK is checked, not a real move.

## Volume guard

A foreground service (notification "Volume guard running"). The minimum volumes are per-device settings; the
defaults are in `Config.kt`.

- Ringtone and notification volume are raised to at least their minimum (default 70 % of the maximum, never below
  30 %), never lowered.
- Silent or vibrate mode is reset to "normal".
- "Do Not Disturb" is lifted where possible (on the Android 15 emulator it is, when set by the user).
- On the real phone (HyperOS, Android 15, as Device Owner), a "Do Not Disturb" set to "Priority" was not lifted. The
  admin area reports this in the "Device status" card as a failed correction. The remedy is to remove the "Do Not
  Disturb" tile from the quick settings. Ringer mode and volumes are still corrected.
- During a call (ringing, conversation, VoIP) the volume guard does nothing except guard the call volume (below).
  Afterwards it checks again at once.
- It reacts to volume, ringer and "Do Not Disturb" changes at once and also checks every 30 seconds. It starts by
  itself after a reboot (also before the first unlock) and after app updates. If the system ended it and did not
  restart it, it comes back with the home page or, as Device Owner and outside the crash-loop escape, when the
  app's report or update job runs (not after a failed start of the guard in the same phone start).
- Media and alarm volume are never touched.

**Call volume:** so that an accidental "volume down" during a call does not mute it, the volume guard raises the call
volume to 80 % at the start of every call (phone and Signal) if it is below that, and keeps it at 60 % or more during
the call. Louder is always possible; it never lowers. The volume applies per output device (earpiece, speaker,
headphones, Bluetooth); the guard acts on the device in use, which is open for Bluetooth. If the correction does not
hold, for example because the phone app resets the volume itself, the guard gives up for this call and the admin area
shows a failed call volume correction under "Volume" and in "Device status". On/off, the start value and the minimum
are per-device settings (admin area -> Volume).
**Untested on a real call:** this must be checked on the phone with the Google Phone app and with the Samsung Phone
app, each with earpiece, speaker, headphones and Bluetooth, plus a Signal call.

## Home screen after a call

After hanging up, the person should land on ElderShell's home page, not in the Phone app's call log (HyperOS shows
the call log after a call). So after every phone call, incoming or outgoing, the app brings its home page to the
front about 2.5 seconds after the call has fully ended. Per-device setting "Home screen after a call"
(Configuration, default on).

- **What counts:** a phone call that was actually under way, also one not started from ElderShell. A call that only
  rang (missed or declined) and VoIP calls such as Signal do not count.
- **When in doubt, nothing:** if the call state cannot be read, the call is forgotten. The admin area's Diagnostics
  show "Home screen after a call" with what stops it (setting off, no Device Owner, guard not running, permission
  missing and similar) and what the last call led to.
- **Cancelled by:** anything the person starts from ElderShell (a call, an app, a file picker) and opening the PIN
  pad or the admin area.
- **Never when:** the setting is off; the admin area or a file picker is open; ElderShell is already in front; the
  crash-loop escape or maintenance mode is active; the app is not Device Owner or not the home app; a call rings or
  runs; the phone has not been unlocked since it started; the phone is in emergency callback mode (detected best
  effort); the screen is off; or the lock screen is showing.
- **Deferred to the next unlock:** if the call ended with the screen off or on the lock screen, the return waits
  until the person unlocks the phone, for at most 10 minutes after the call. It is dropped by a new call, by anything
  started in ElderShell, and if anything else speaks against it at that moment. It is kept in memory only. The app
  never turns the screen on and never starts anything while the screen is off or the lock screen shows.
- **Remaining risk on a phone without a lock screen** (lock set to "None"): there every wake-up counts as an unlock.
  A full-screen alarm or a VoIP call that wakes the screen within those 10 minutes may then get the home screen in
  front of it once. With a lock screen, even a swipe, this cannot happen.
- **Emergency calls:** an emergency call is not distinguished from other calls. During it nothing happens;
  afterwards the only effect is showing the home page once, and not at all while emergency callback mode is detected
  or the lock screen is showing.
- **Background start:** since Android 10 a service may not start a screen from the background. The app relies on
  the documented exemption for a Device Owner and does not try without it. The event log records whether the home
  page was shown after a call or not.
- **Tested:** on the Android 15 emulator as Device Owner (acceptance check 11d, also with the screen off during the
  call and with a swipe lock screen). Tried by hand on the Redmi Note 13: the home screen comes back after an answered
  call. **Not tested** on Android 13, 14 and 16 and on One UI; on HyperOS the deferred return (a call that ended
  with the screen off or on the lock screen) is not tested. Check the event log on the real phone after a test
  call.

## Crash-loop escape

If the app crashed repeatedly at start while it is the fixed home screen and safe mode is blocked, the phone would be
unusable. Therefore 3 crashes of the same app version within 2 minutes, without a restart between them, lift the
settings restrictions and the fixed home screen, already on the third crash. Crashes of an older version do not count
against a new one. Only crashes from an uncaught Kotlin/Java exception count; native crashes, "App not responding" (ANR)
and being killed for low memory do not. Native crashes and ANRs are recorded in the event log at the next start of
the app (and alert over Telegram, see [Reports](reports.md#what-is-sent-and-when)), but never count here.

Device Owner, the uninstall and "Force stop" blocks and the granted permissions stay in place. The device values (see
[Device values](administration.md#device-values)) are neither written nor reset during the escape. The admin area
shows a notice (the UI calls it "crash escape"); "Turn restrictions back on" ends the escape and any maintenance mode
with it. The "Maintenance mode" switch is greyed out during the escape. If ending the escape cannot be stored,
nothing changes and the admin area says so. Updates keep running during the escape (see
[Updates](updates.md#updates)), so a fixed release can arrive.

The escape also ends by itself, as "Turn restrictions back on" does, when all of this holds:

- a strictly higher version than the one that crashed was installed by the self-update;
- that version passed its 48-hour trial within one phone start without a crash, has never crashed since and is not
  marked faulty;
- the app is Device Owner, its settings can be read, and no maintenance mode is on;
- nobody is using the phone: no call in the last 5 minutes, the screen is off, and it is within the night-time
  installation window of the updates.

Anything that cannot be read leaves the escape on. The event log records "Crash escape ended by itself", and the
admin area shows when and which versions. If the new version crashes into the escape again, only a still higher
version can end it, so the escape cannot switch on and off in a loop.

Limits: during the escape another launcher is in front and the restrictions are off, so the 48 hours exercise only
what runs in the background, not the home screen and not the restrictions. A bug there shows only after the
automatic end and makes the escape fire again, at most once per release. A native crash, an ANR or a home screen
that starts but shows nothing are not caught: the phone then stays on the faulty home screen until someone ends it
on the phone. On the emulator this was checked with forced crashes; on the real phone it was not.

## Maintenance mode

In the admin area, the "Maintenance mode" switch lifts the 8 settings restrictions for 30 minutes, so that for
example Wi-Fi can be set up. The fixed home screen, the uninstall and "Force stop" blocks and the permissions stay,
and the volume guard keeps running.

Maintenance mode ends when the time is up, on a reboot of the phone, or when the switch is turned off. None of these
ends a crash-loop escape; during one the switch is greyed out. If switching it on or off cannot be stored, nothing
changes and the admin area says so. The device values (see [Device values](administration.md#device-values)) are not
written during maintenance mode either: a value changed by hand then is shown as paused and is set again when
maintenance mode ends.

The restrictions come back through an alarm, the volume guard's 30-second check and the return to the home page.
Android may delay the alarm by several minutes, or until the phone wakes from deep sleep, so the end is not
guaranteed to the minute. On the emulator the end of a shortened maintenance mode was checked, not the behaviour in
deep sleep.

## Getting out again

1. Open the admin area and tap "Remove Device Owner" under "Danger zone". Enter the PIN again if asked and
   confirm. That lifts all restrictions, the fixed home screen and the uninstall blocks; afterwards the app can be
   uninstalled like any other. If a step fails, the app names it; check the Device Owner row before trying again.
   - The per-device settings stay (export them first if the phone is reset).
   - The device values (Emergency SOS, power button, auto-rotate, font size) stay as the app set them: it does not
     know the earlier values; change them in the phone's settings if needed.
   - Telegram reports go on without Device Owner: switch them off first, and remove the bot token and chat ID, if
     they should end (see [Reports over Telegram](reports.md#reports-over-telegram)).
2. Only with testOnly debug builds, additionally possible:
   `adb shell dpm remove-active-admin dev.eldershell.app/.policy.AdminReceiver`.
3. If the app crashes repeatedly, the crash-loop escape takes effect on the third crash within 2 minutes (see
   [Crash-loop escape](#crash-loop-escape)).
