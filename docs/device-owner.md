# Device Owner

What the app does as the phone's Device Owner: the restrictions, the volume guard, the home screen after a call,
the crash-loop escape, maintenance mode, and how to remove the Device Owner again.

## Restrictions (Device Owner only)

Settings restrictions (Android user restrictions; maintenance mode lifts exactly these 8):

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

- The app is set as the fixed home screen (HOME).
- Uninstalling is blocked for the app itself and for Signal. "Force stop" and "Clear storage" are blocked for the app
  itself and for Signal (`setUserControlDisabledPackages`). For its own app, Android greys out these buttons for a
  Device Owner anyway (observed in the emulator); the explicit block also applies to a manufacturer's settings and
  cleaner apps that do not do that. On HyperOS this is not checked.
- The app grants itself contacts, phone, notifications, call state (`READ_PHONE_STATE`, for the home screen after a
  call) and (as long as the missed-call marker is on) call log.
  A Device Owner gets "Do Not Disturb" access automatically. Not so the notification access for the Signal marker
  (see [Markers](user-guide.md#markers-missed-calls-and-new-signal-messages)).
- What an earlier version set and this one no longer lists is undone as well: a restriction dropped from the table
  above moves to `Restrictions.FORMER_USER_RESTRICTIONS` (empty today) and is cleared by every enforce, the crash-loop
  escape and "Remove Device Owner" like the others, and a fixed grant of any runtime permission the manifest requests
  that this version does not grant is set back to "default".
- Any other restriction on the app's admin (one a vendor ROM or a later Android version may attach to the Device
  Owner) is cleared best effort only: enforce tries each once per process and records one warning event per process
  if one refuses or comes back, the crash-loop escape tries and logs, and "Remove Device Owner" tries and logs. None
  of them counts as a failure: enforce stays green, the escape counts as complete, and the removal goes through
  (removing the Device Owner drops its restrictions anyway). The removal keeps the Device Owner only while one of the
  app's own restrictions is still active.
- The app does **not hide apps** and does **not block other apps' notifications**. The home screen already keeps
  every other app out of sight (only the Apps page opens apps, and only the ones put there), and hiding preinstalled
  packages risked the phone's function: a hidden package does not run at all, and a wrong one (an in-call screen, an
  emergency or system service) can break calls or alerts. Notifications of unwanted apps are switched off by hand
  during setup (Settings, Notifications).
- One-way clean-up of what an earlier version did to other apps: it hid a list of preinstalled apps, denied
  `POST_NOTIFICATIONS` to a few more (`setPermissionGrantState` DENIED) and kept a record file of them. As Device
  Owner, in the background at every app start, home screen start, boot and when the app becomes Device Owner, the
  app shows every package of those former lists and of the record file again and sets its denied notification grant
  back to "default" (shown first: a hidden app refuses grant changes), each package on its own, then deletes the record
  file and the old mark. Once a run went through, the process does not run it again; the next app start does (a few
  dozen quick system calls, nothing to do any more). "Remove Device Owner" runs it once more before it gives up the
  owner (only an owner can undo either) and waits at most 5 seconds for it; a failure there is logged and does not
  stop the removal. The former package names are kept in `policy/OldAppPolicyCleanup.kt` for this only; there is no
  scan of all installed packages for it.
- Uninstall-block sweep: only a Device Owner can block an uninstall, so every blocked package is one this app
  blocked. In the background when the home screen starts, after a reboot (once unlocked), after an app update and when
  the app becomes Device Owner, and in every settings change (`AdminBackend` runs the full enforce), the
  app looks at every installed package and lifts each block the settings no longer want; "Remove Device Owner" looks
  the same way and lifts all of them. A package that cannot be read is skipped with a warning in logcat. If the look
  cannot be made at all, the removal lifts the blocks of the configured packages, goes on and records a warning
  event (see [Event log](administration.md#event-log)): a removal that could never go through would be worse than a block left on an app that is
  in no list.
- The app needs `QUERY_ALL_PACKAGES`: enforce blocks any package a per-device setting adds (`uninstall_blocked.add`),
  launcher icon or not; the uninstall-block sweep looks at every installed package, also one without a launcher icon
  or no longer in `Config`; and the clean-up must see a hidden package to show it again.
  The app is set up as Device Owner via adb, not distributed through Google Play; the Play rules for this permission
  do not concern it.
- "Default" gives the decision about notifications back to the person: a denied one stays denied at first, but can
  be allowed again in Settings (observed so in the emulator). A denial outlives a Device Owner that is removed with
  `dpm remove-active-admin` (the permission stays `POLICY_FIXED`): only the app's own removal undoes it.

Without a Device Owner the app runs normally but sets no restrictions; the admin area then reports "No Device Owner:
the restrictions are not enforced.". If a permission is missing, a large "Allow access" button appears on the home
page.

Nothing from the app is backed up or transferred when moving to a new phone (`allowBackup="false"` and
`dataExtractionRules` that exclude every storage area). Only that the rules are in the APK is checked, not a real
move.

## Volume guard

A foreground service (notification "Volume guard running") with the following rules. The minimum volumes are
per-device settings (default in `Config.kt`), tick and debounce time in `VolumeGuardService.kt`.

- Ringtone and notification volume are raised to at least their minimum (default 70 % of the maximum, never below
  30 %), never lowered.
- Silent or vibrate mode is reset to "normal".
- "Do Not Disturb" is lifted where possible. In the emulator (Android 15), `setRingerMode(NORMAL)` lifts a "Do Not
  Disturb" set by the user, `setInterruptionFilter(ALL)` alone does not; the volume guard tries both.
- On the real phone (HyperOS, Android 15, app as Device Owner, targetSdk 36), a "Do Not Disturb" set to "Priority"
  was not lifted even after 40 seconds. The admin area reports this in the "Device status" card as a failed
  correction. This stays as it is (no change of targetSdk); the remedy is to remove the "Do Not Disturb" tile from
  the quick settings. Ringer mode and volumes are corrected and logged independently, even if lifting "Do Not
  Disturb" fails.
- During a call (ringing, conversation, VoIP) the volume guard does nothing, except for the call volume (see below).
  Afterwards it checks again at once.
- It is triggered by system broadcasts (volume, ringer mode, Do Not Disturb filter), an observer on the system
  settings and a 30-second tick. After a quiet phase it checks a broadcast at once (without a waiting time in which
  the phone could fall asleep); if more broadcasts follow in quick succession (slider), it checks once more
  afterwards. It starts by itself after a reboot (also before the first unlock) and after app updates.
- Media and alarm volume are never touched.

**Call volume:** so that an accidental "volume down" during a call does not mute it, the volume guard raises the call
volume (`STREAM_VOICE_CALL`) to 80 % at every call start (audio mode "call" or "communication", i.e. phone and
Signal) if it is below that. During the call it keeps a floor of 60 %: if the volume falls below it, it sets it back
to 60 % at once. Louder is always possible; it never lowers. The percentages refer to the range between the
phone's smallest and largest step. The volume applies per output device (earpiece, speaker, headphones, Bluetooth);
the intent is that the volume guard always reads and sets that of the device currently in use (whether that holds
for Bluetooth is open). More than 8 corrections in 10 seconds (e.g. a held volume-down key) make it pause for
10 seconds. If a correction does not hold (3 failed attempts in a row or the third such pause in one call, e.g.
because the phone app resets the volume itself), it gives up for this call. Only then is the correction recorded as
failed (a set that is retried after a second is not), and this is shown in the admin area under "Volume" at "Call
volume" (Expected, Actual, last and failed call volume correction) and counted in "Device status". A later correction
that works clears it, and so does a later call that runs cleanly (with the protection on, the call volume at the
start value at least once, no correction left failed and no giving up).
On/off, the start value and the minimum are per-device settings (admin area -> Volume; defaults in `Config.kt`:
`GUARD_CALL_VOLUME`, `CALL_VOLUME_TARGET_PERCENT`, `CALL_VOLUME_FLOOR_PERCENT`); a change applies to a running call at
the next check.
**Untested on a real call:** this must be checked on the phone with the Google Phone app and with the Samsung Phone
app, each with earpiece, speaker, headphones and Bluetooth, plus a Signal call.

## Home screen after a call

The owner's decision: after hanging up, the person must land on ElderShell's home page, not in the Phone app's call
log (HyperOS shows the call log after a call). So after every phone call (incoming or outgoing, started from
ElderShell or not), once it has fully ended, the app brings its home page to the front. Per-device setting
"Home screen after a call" (Configuration, default on; key `return_home_after_call`, since settings schema 2).

- **Call state:** two sources, read together. The audio mode the volume guard follows (`AudioManager.getMode()`),
  delivered straight by its mode listener; and Telecom's "a call exists" (`TelecomManager.isInCall`, plus the
  telephony call state of every active SIM), which needs `READ_PHONE_STATE`: the app grants it to itself as Device
  Owner, always (not tied to the setting). A call rings or runs while the mode is not "normal" or Telecom has a call; that also covers
  a ringing call whose ringtone is suppressed (Do Not Disturb), the SIM choice and a dialling outgoing call, which do
  not change the mode. Not covered: typing a number in a dialer (no call exists yet) and Telecom's brief
  NEW/CONNECTING phase before dialling (not among the states `isInCall` reports, checked in AOSP `CallsManager`). A
  call counts once the mode "in call" was seen, which Android's Telecom sets for every SIM call. A call that only
  rang (missed or declined) does not count: the in-call screen just closes. VoIP calls such as Signal (mode
  "communication") do not count either. A call that comes back after the audio ended starts uncounted: a later
  ring-only call never inherits an earlier call's count.
- **When in doubt, nothing:** if the mode or Telecom's state cannot be read (also without `READ_PHONE_STATE`), the
  call is forgotten. Only the mode listener feeds it, not the guard's volume events or its 30-second check, so a call
  end is acted on only when it is seen as it happens; if the listener cannot be registered, the feature is off. The
  admin area's Diagnostics show "Home screen after a call" with what stops it (setting off, no Device Owner, guard
  not running, no mode listener, permission missing), or "could not be checked" / "could not be read" when the owner
  check failed or the per-device settings are unreadable (then the feature does nothing).
- **Debounce:** after a counted call the mode must stay "normal" and Telecom must have no call for 2.5 seconds; a
  waiting second call or a hand-over from one call to the next puts it back into a call. If Telecom still holds the
  call after the audio ended, it is asked again every 0.5 seconds for up to 5.5 seconds. One clock throughout
  (`elapsedRealtime`, which counts deep sleep): a follow-up later than 5.5 seconds after the end (the phone slept)
  does nothing. Logic in `guard/ReturnHome.kt` (unit tests), wiring in `guard/ReturnHomeAfterCall.kt`.
- **Cancelled by:** anything the person starts from ElderShell (a call, an app, a file picker) and opening the PIN
  pad or the admin area. These forget the call, also while it still runs, and drop a deferred return (below). The
  screen going off does not: it defers the return.
- **Deferred to the next unlock:** if, when the quiet period ends, the only reasons against the start are that the
  screen is off and/or the lock screen is showing (every other condition below allows it), the return is remembered
  instead, in memory only (gone with a restart of the app or the volume guard). This covers a call that ended on the
  lock screen and a call during which the screen went off (if the screen came back on before the call ended, that
  screen-off no longer counts). It fires at `ACTION_USER_PRESENT`, the only signal taken as the person's presence:
  Android sends it when the lock screen is dismissed and, on a phone whose lock screen is set to "None", on every
  wake-up (AOSP `KeyguardViewMediator.onStartedWakingUp`, checked in the Android 15 source). The screen merely coming
  on does not count. At that moment every condition is checked again; if any says no (also "a call rings or runs"
  or "the lock screen still shows"), the deferred return is dropped, not retried; a new call is then handled as
  usual. Only the first presence after the call's end can act, whatever state the return is in: if the person was
  already present since the end (for example unlocked during the quiet period), nothing waits and no later
  presence acts. It is also dropped by any new call (ringing, dialling, VoIP or answered; an answered call brings
  its own return when it ends), by anything the person starts in ElderShell, by opening the PIN pad or the admin
  area, by an unreadable call state, and 10 minutes after the call ended (same clock). If the phone slept so long
  that the quiet period's follow-up came late, it is never started directly: a late follow-up is considered only if
  the screen went off during the call or its quiet period, and then deferred only while the screen is still off or
  the lock screen shows; if the person is already using the phone it does nothing. The first presence after the
  quiet period stands in for a follow-up that is still delayed. The same holds when the phone slept while Telecom
  still held the call after the audio ended (its 0.5-second re-reads were delayed): the end then counts from when the
  audio ended, and the call state is read again before anything is started. If the screen receiver cannot be registered,
  nothing is deferred (the diagnostics say so). The app never turns the screen on and never starts anything while
  the screen is off or the lock screen shows. The screen receiver (off, on, user present) stays registered while
  the volume guard runs and does nothing unless a call is followed. The event log marks such a start as
  `after_call_deferred` (failed: `deferred_not_arrived`, `deferred_start:<error>`); the diagnostics row shows a
  waiting deferred return, or otherwise what the last call led to in plain words (as opening the PIN pad drops a
  waiting return, this usually reads "not shown, the admin area was open"; internally `deferred_dropped:admin_open`).
- **Remaining risk on a phone without a lock screen:** there `ACTION_USER_PRESENT` comes with every wake-up,
  whatever woke the phone. A full-screen alarm, or an incoming VoIP call that does not go through Telecom (so the
  audio mode and Telecom show no call yet), that wakes the screen within the 10 minutes cannot be told from the
  person picking up the phone, and the home screen may come to the front over it once. With a lock screen (even a
  swipe) this cannot happen: the wake-up alone sends nothing. **Not tested** on a real phone: whether HyperOS sends
  `ACTION_USER_PRESENT` on unlock, and whether the proximity sensor during a call sends `ACTION_SCREEN_OFF`
  (expected not to: the proximity sensor darkens the display, the phone stays interactive).
- **Never when:** the setting is off or the settings are not loaded; the admin area, "Manage apps" or an export or
  import file picker is open; ElderShell is already in front; the crash-loop escape or maintenance mode is active;
  the app is not Device Owner or not the HOME app; a call rings or runs (read again at the moment of acting); the
  user's storage is still locked (before the first unlock); the phone is in emergency callback mode (read from the
  platform's sticky broadcast, best effort: there is no public API for it); the screen is off; or the lock screen is
  showing (also while the emergency dialer is open over it). The last two defer the return (above) when they are
  the only reasons. The in-memory reasons are checked first, the system queries only when needed, the presence last.
- **Emergency calls:** an emergency call is not distinguished from other calls. During it the mode is "in call", so
  nothing happens; afterwards the only effect is showing the home page once, 2.5 seconds after the call has fully
  ended (or at the first unlock after it), and not at all while emergency callback mode is detected or the lock
  screen is showing.
- **Background start:** the start comes from the volume guard, a foreground service, which on its own is not allowed
  to start activities from the background (Android 10 and later). It relies on the exemption for "a device policy
  controller running in device owner mode", which the Android documentation listed among the allowed cases
  (developer.android.com, "Restrictions on starting activities from the background", as of 2024); without Device
  Owner the app does not try. Being the HOME app is not a documented exemption. Whether the start arrived is
  checked: each start carries a random token, and HomeActivity records "Home screen shown after a call" in the event
  log only when the start with that token reaches it (a HOME key press does not count); if it did not arrive within
  5 seconds (start blocked), "Home screen after a call: not shown" is recorded.
- **Tested:** on the Android 15 emulator as Device Owner (acceptance check 11d, also with the screen off during the
  call and once with the swipe lock screen). **Not tested** on Android 13, 14 and
  16, on HyperOS (which has its own permission for "display pop-up windows while running in the background" that may
  block the start despite Device Owner) and on One UI. Check the event log on the real phone after a test call.

## Crash-loop escape

If the app crashes repeatedly at start while it is the fixed home screen and safe mode is blocked, the phone would be
unusable. Therefore: 3 crashes of the same app version within 2 minutes (time since the phone started) lift the
settings restrictions and the fixed home screen, already on the third crash itself. A crash of another version starts
the count afresh, so crashes of the version before an update never count against the new one (and never mark it
faulty through the escape); an escape of the old version that had not gone through by then is dropped, and the new
version escapes after 3 crashes of its own. If that does not succeed there, the next start of the app makes
up for it, as long as it comes within the 2 minutes and without a reboot of the phone. Only crashes from an uncaught exception in Kotlin/Java count; crashes in
native code, "App not responding" (ANR) and being killed for low memory do not. Device Owner, the uninstall blocks,
the "Force stop" blocks and the granted permissions stay in place. The device values (see [Device values](administration.md#device-values)) are
neither written nor reset during the escape. The admin area shows a notice (the UI calls it
"crash escape"); "Turn restrictions back on" ends the crash-loop escape, and a maintenance mode that runs with it. The
"Maintenance mode" switch is greyed out during the escape (the restrictions are off anyway) and never ends it. An end
that cannot be stored changes nothing: the escape stays, nothing is re-applied and the admin area says so. Updates keep running during the escape (see
[Updates](updates.md#updates)), so a fixed release can arrive.

What the crash handler does and may wait for, on the thread that crashed first, in this order: first it counts the
crash (no lock), then the steps below (its lock waits are bounded; each waits only if another thread holds the
lock):

| Step | Bounded waits | Only on the escaping crash |
|---|---|---|
| Crash event (event log, synchronous) | up to 3 lock waits of 0.3 s | |
| Update trial counts the crash | 0.3 s lock, plus a synchronous event (3 x 0.3 s) if it marks the version faulty | |
| Update trial marks the version faulty | 0.3 s lock, plus a synchronous event (3 x 0.3 s) | yes |
| Restrictions and home screen lifted | 2 s policy lock | yes |
| "Crash escape" event, after the policy lock is released | 3 x 0.3 s | yes |

At most 0.9 + 1.2 = 2.1 s on an ordinary crash and 6.2 s on the escaping one. Not bounded: the writes to the
app's preference files (`commit`), the first load of such a file in the process, and the calls to the Device Owner
service. The phone's boot count is read once at process start and kept, so the handler does not ask the settings
provider for it. Another thread that crashes meanwhile waits at most 7.2 s (the 6.2 s + 1 s) for the first one and
then ends the process, so it does not cut off an escape that waited for every lock.

The escape also ends by itself, with what "Turn restrictions back on" does, when all of this holds: the escape
recorded the version that crashed when it fired (an escape from a build without that record never ends by itself); a
strictly higher version is installed, by the self-update; that version's 48-hour trial ran within one phone start (a
restart during the trial means it does not count here) without a single counted crash, it is not marked faulty, and
it has never crashed at all, also not after its trial (every uncaught crash records the version, outside the trial
and its lock); the app is Device Owner, "Remove Device Owner" is not under way, and the per-device settings can be
read; no maintenance mode is on (an
unreadable maintenance state counts as on); nobody is using the phone: no call is going on and none ended within the
last 5 minutes (watched since the app's process started, as for updates), the screen is off and it is within the
installation time at night of the updates (read from the phone's clock); and the escape has not already ended by
itself for this version. It is checked on the updater's background thread at every start of the app, by its own
hourly job (no network needed; like the update job it looks once more within the same run when only the 5 minutes
after a call held it back) and by the hourly update job, never in the crash handler. Anything that cannot be read
leaves the escape on; so does an end that cannot be stored (the escape is then marked again with its version, also
when that write fails as well, and nothing is re-applied). After an end the volume guard is started, whose
30-second tick re-applies whatever part of the policy failed at the end; the escape's own job goes with the escape
(also when it is ended by hand or Device Owner is given up). An escape mark left without Device Owner (a removal whose
last step failed, or an owner removed with `dpm remove-active-admin`) is forgotten by the next enforce that finds the
app is no Device Owner (not by one that cannot tell), so the job ends and a later provisioning starts without it.
A provisioning that no such enforce saw (the process ended by `adb install -r`, then `dpm set-device-owner`) forgets
it too: the first gain of Device Owner in a process (`AdminReceiver.onEnabled`, or the home screen seeing the app
change from no Device Owner to Device Owner; a failed owner check counts as neither) forgets an earlier owner's escape mark and maintenance window before it
enforces. Later gains of the same owner period (until the app is next seen without Device Owner) keep them, so a
live escape or window is never forgotten by a repeated broadcast in the same process; a repeated `dpm
set-device-owner` on a phone that already is Device Owner may send `onEnabled` again (from AOSP, not observed), and
in a new process that forgets a live escape or window. The event log gets "Crash escape ended by itself", and the admin area shows when and which versions
until the restrictions are next turned back on by hand after a later escape. If the new version then crashes into
the escape again, the escape records that version, so only a still higher version with a clean trial of its own can
end it: it cannot switch on and off in a loop.

Limits: during the escape another launcher is in front and the restrictions are off, so the 48 hours exercise only
what runs in the background (the app's start, the volume guard), not the home screen and not the restrictions. A bug
there shows only after the automatic end and makes the escape fire again, once per release at most (the escape then
records that version). Only uncaught Kotlin/Java crashes count, as for the escape itself: a native crash, "App not
responding" (ANR) or a home screen that starts but shows nothing are not caught, and the phone then stays on the
faulty home screen until someone ends it on the phone. A file of the app's settings that Android cannot parse at all
loads as empty and cannot be told from "nothing stored". In the
emulator this was checked with forced crashes (debug builds have the adb hook `crash_on_start` for this); on the real
phone it was not.

## Maintenance mode

In the admin area, the "Maintenance mode" switch lifts the 8 settings restrictions for 30 minutes (duration in
`Config.MAINTENANCE_MINUTES`), so that for example Wi-Fi can be set up. The fixed home screen, the uninstall and
"Force stop" blocks and the permissions stay, and the volume guard keeps running.
Maintenance mode ends by itself when the time is up or on a reboot of the phone (it counts the time since the
start), or when the "Maintenance mode" switch is turned off. None of these ends a crash-loop escape; during one the
switch is greyed out ("Turn restrictions back on" ends both). A switch-on or switch-off that cannot be stored (or a
switch-on while Device Owner or the boot count cannot be read) changes nothing and the admin area says so.
The device values (see [Device values](administration.md#device-values)) are not written during maintenance mode either: a value changed by hand
then is shown as paused and is set again when maintenance mode ends.

After expiry, the app sets the restrictions again in three ways: an alarm (`AlarmManager`, without the exact alarm
permission; Android may delay it by a few minutes, from Android 12 by up to about 10 minutes, and in deep sleep
until the next wake-up), the volume guard's 30-second tick and the return to the home page. So the end is not
guaranteed to the minute. An expired window is forgotten only by an enforce that knows the per-device settings
(only that one sets the restrictions again); until then the return to the home page keeps trying. In the emulator the end of a shortened maintenance mode was checked (check 8b), not the
behaviour in deep sleep.

## Getting out again

1. Open the admin area (hold the clock for 3 seconds, PIN), in the section "Device and restrictions" tap "Remove
   Device Owner", enter the PIN again and confirm. That lifts all restrictions, the fixed home screen and the
   uninstall blocks; afterwards the app can be uninstalled like any other. If a step fails, the app does not remove
   the Device Owner and names the step. If the check afterwards whether the Device Owner is gone cannot be read, the
   removal counts as not done (the app's own records stay; try again: if it was gone after all, the app says so). If
   only resetting the app's internal records fails after the Device Owner is gone, the result says so ("Reset
   internal status data"); the app forgets them at its next enforce without Device Owner (app start, home screen). The per-device settings stay (export them first if the phone is reset). The
   device values (Emergency SOS, power button, auto-rotate, font size) stay as the app set them: it does not know
   the earlier values; change them in the phone's settings if needed. Telegram reports go on without Device Owner:
   switch them off first, and remove the bot token and chat ID, if they should end (see [Reports over Telegram](reports.md#reports-over-telegram)).
2. Only with testOnly debug builds, additionally possible:
   `adb shell dpm remove-active-admin dev.eldershell.app/.policy.AdminReceiver`.
3. If the app crashes repeatedly, the crash-loop escape takes effect on the third crash within 2 minutes (see
   above).
