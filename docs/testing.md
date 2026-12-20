# Testing

What is tested and what is not, the emulators, the acceptance test on the emulator and the known gaps.

## What is tested and what is not

Tested on the Android 15 emulator (`google_apis`, not Xiaomi): setting the Device Owner via adb, the restrictions,
the volume guard, reboot, update via `adb install -r`, the self-update N -> N+1 from a local test server (and the
refusal of a differently signed APK), removal of the Device Owner, the provisioning script.

On real phones:

- Xiaomi Redmi Note 13 4G (HyperOS, Android 15): the debug build runs as Device Owner (set once via adb; a testOnly
  debug build whose Device Owner can be removed via adb) and as the home screen, with the volume guard running and
  the restrictions applied. A "Do Not Disturb" set to "Priority" was not lifted there (see [Volume guard](device-owner.md#volume-guard)). On
  Xiaomi, an install over adb brings up a prompt on the phone ("Install via USB") that must be tapped by hand, so
  unattended adb installs do not work there. Not yet verified on this phone: the release build, the self-update,
  export and import of the settings, and the return to the home screen after a call.
- Samsung Galaxy A18: not tested yet.

Not tested on a real phone, in particular:

- the autostart and battery restrictions of MIUI/HyperOS against the foreground service,
- the other HyperOS quick settings tiles (beyond the "Do Not Disturb" result above),
- the real ringtone volume on incoming calls,
- behaviour when a Google account is added after the setup,
- Android 16,
- the device values on HyperOS (see [Device values](administration.md#device-values)): whether its Emergency SOS follows `emergency_gesture_enabled`,
  whether the power button ends a call with its dialer, whether it keeps or resets the values, its font size steps,
  the home screen at 130 %, and the release build's blind write of the SOS key (debug builds can read it, so the
  emulator never showed the release path),
- "Only over Wi-Fi" on real mobile data or a real hotspot (another phone's hotspot, a mobile Wi-Fi router): the
  emulator only had its Wi-Fi marked as metered (`cmd netpolicy`), so whether Android marks a given hotspot as
  metered, and how quickly it reports a switch from Wi-Fi to mobile data during a download, were not seen,
- the markers: real missed calls over the mobile network, whether HyperOS writes the call log the same way (type,
  number in the format `+49…` or `0…`), whether `READ_CALL_LOG` is granted by the Device Owner on HyperOS (checked
  in the emulator with a Device Owner, see acceptance test), whether HyperOS keeps the notification listener alive
  and accepts `cmd notification allow_listener`, and how the real Signal behaves (which notifications it marks as
  ongoing, whether it removes them when read). Signal is not installed on the emulator; it was checked with a test
  notification from the shell (see [Emulators](#emulators)).

The self-update of a release-signed build from the real GitHub Releases (and with it the pinned route's network watch
on a real phone, and a Wi-Fi loss during a real download) is untested until the first real release: every self-update
so far was a debug build from the local test server on the emulator.

The Telegram reports were never tested against the real Bot API or on a real phone: only against local stand-ins.
JVM tests cover the decision logic (`ReportRunnerTest`: coalescing, cool-down, daily cap, back-off and the failure
limit, setup stops tied to the credentials, the first switch-on, the weekly notice, when the report file goes (the
deviation fingerprint), clock jumps, concurrent runs), the schedule of the two
jobs (`ReportScheduleTest`), the alert and notice texts (`ImportantEventsTest`), the request bodies, the answers of the
Bot API (`TelegramResponseParserTest` and a robustness test) and the transport against a local server on 127.0.0.1
(`TelegramHttpTest`: redirects not followed, size limits, deadlines, cancellation, network stops), the credential
checks and store (`TelegramCredentialsTest`, `CredentialProtectedStoreTest`), the status row (`TelegramStatusTest`),
and that neither the bot token nor the chat ID reaches selected transport results and the app's log messages
(`TelegramLeakTest`, and the source tripwire `TelegramSourceTest`); `SeniorScreensReportSourceTest` checks that the
source files of the five screens the person sees do not refer to the reports. Instrumented tests on the UI emulator
cover the jobs through the real JobScheduler (`ReportJobsTest`, with the endpoint on a closed loopback port), the
credential store's file in credential-protected storage and its backup exclusions as configured
(`TelegramCredentialsStoreTest`), the platform's `HttpURLConnection` against a loopback server (`TelegramLoopbackTest`)
and the "Reports" section against a fake backend (`AdminScreenTelegramTest`). Acceptance check 12r runs the whole path
on the Device Owner emulator against `scripts/TelegramTestServer.java`.

Provisioning a device that has accounts or further users was not tried. The script's checks for this are only
tested against the emulator's output (without accounts).

## Emulators

Always give the serial (`adb -s ...`, `ANDROID_SERIAL=...`) for a device command.

- AVD `oma35` (`emulator-5554`): has four made-up contacts (Anna Beispiel and Bernd Muster with a star, Hausarzt
  Praxis, Clara Test) and further launchers for comparison. For UI work. Never set a Device Owner and never change
  the default home app permanently.
- AVD `spike35` (`emulator-5556`): for everything with a Device Owner.
  Start: `nix develop -c emulator -avd spike35 -port 5556 -no-window -gpu host -no-snapshot-save -no-boot-anim`.
  Always remove the Device Owner at the end:
  `adb -s emulator-5556 shell dpm remove-active-admin dev.eldershell.app/.policy.AdminReceiver`
  (works only with the testOnly debug APK).
- Outgoing calls drop after about 100 ms in the emulator.
- Debug builds contain an adb hook (`DebugPolicyReceiver`) that triggers policy functions and writes to logcat (tag
  `ElderShellPolicy`, volume guard: `ElderShellGuard`). Release builds do not contain it.
  `-a old_app_policies_stage --es package <pkg>` does to `<pkg>` what an earlier version did (notifications
  denied, app hidden, recorded in its record file), as Device Owner; `-a old_app_policies_cleanup --es package
  <pkg>` runs the one-way clean-up and prints what is left of it. Every hook action runs on a background thread.
- Markers in the emulator: create a missed call with `adb -s emulator-5554 emu gsm call +4915500000001` followed by
  `adb -s emulator-5554 emu gsm cancel +4915500000001` (numbers of the made-up contacts). The emulator reports a US
  SIM, so only use numbers in the same format as in the contact. For the Signal marker, redirect the debug hook to
  the shell and post a test notification:
  `adb -s emulator-5554 shell am broadcast -n dev.eldershell.app/.policy.DebugPolicyReceiver -a marker_package --es package com.android.shell`,
  `adb -s emulator-5554 shell cmd notification post -t Test markertest Message`; back with `-a marker_package_reset`.

## Acceptance test on the emulator

`scripts/acceptance.sh` checks the Device Owner features on a throwaway emulator, meant to run before every update of
the real phone. Procedure:

```sh
nix develop -c ./gradlew assembleDebug
nix develop -c emulator -avd spike35 -port 5556 -no-window -gpu host -no-snapshot-save -no-boot-anim &
# wait until Android has finished booting:
nix develop -c adb -s emulator-5556 wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
nix develop -c adb -s emulator-5556 emu avd name   # continue only if the first line it prints is spike35
nix develop -c bash scripts/acceptance.sh --serial emulator-5556 --apk app/build/outputs/apk/debug/app-debug.apk
nix develop -c adb -s emulator-5556 emu kill   # afterwards
```

If `emu avd name` prints anything other than `spike35`, another emulator is on port 5556: stop here (do not run
the acceptance test or `emu kill` against it). `--serial emulator-5556` and the debug APK are also the defaults. Further options: `--update-apk <apk>` (a debug
APK with a higher versionCode, not testOnly; without it the script builds one) and `--keep` (the Device Owner is not
removed at the end); `scripts/acceptance.sh --help` describes them.

- The script only runs against an emulator (serial `emulator-*` and `ro.kernel.qemu`/`ro.boot.qemu` = 1), never
  against the AVD `oma35`, and aborts if the AVD name is readable neither through the emulator console nor through
  `ro.boot.qemu.avd_name`, if the APK is not testOnly (checked with `aapt2 dump badging` before the device is
  touched) or if a Device Owner other than the testOnly debug APK is already set. It first removes an existing
  testOnly Device Owner so that provisioning starts afresh, after the app's clean-up of the test package (a hidden
  app and a `POLICY_FIXED` denial outlive a removed owner).
- It never calls anyone and never dials; checks 11 and 11d only simulate incoming calls through the emulator
  console (11d also answers and ends them there).
- One line `PASS`/`FAIL`/`SKIP` with a reason per check, at the end a summary with the duration (the run includes
  two reboots, several waits of 40 s and, without `--update-apk`, a Gradle build of the N+1 APK). Exit code other
  than 0 if something failed. At the end (also after an error or Ctrl+C) it removes the Device Owner with
  `dpm remove-active-admin`, unless `--keep` is given.
- What is checked: check 1a installs the APK, makes it HOME, starts it and then makes the running app Device Owner
  with `scripts/provision.sh --owner-only` (no reinstall, no start); within 10 seconds, well before the guard's
  30-second tick, the same process (same PID) must have the eight restrictions in force, its permissions granted by
  policy and the volume guard running as a foreground service of type `systemExempted` (`dumpsys activity
  services`); the check fails if its precondition fails. Check 1b removes that owner and provisions normally with
  `scripts/provision.sh`. Then the eight settings restrictions, the fixed home screen,
  the "Force stop" block for the app itself (debug status), the self-granted permissions (including
  `READ_PHONE_STATE` and `READ_CALL_LOG`) and notification access; that no app is hidden and no notification is
  denied by policy (`com.android.chrome` and the formerly denied YouTube and Google Photos, `dumpsys package`), also
  after the reboot and the updates; check 7b stages with the debug hook `old_app_policies_stage` what an earlier
  version did to `com.android.chrome` (notifications denied, hidden, recorded) and checks that the clean-up
  (`old_app_policies_cleanup`) shows it again, resets the grant and deletes the records; check 12 stages the same
  right before the removal, which must undo it before it gives up the owner; a missing test package makes the part
  SKIP; HOME key; restrictions
  from outside (airplane mode and Wi-Fi via the shell without effect, `pm create-user` and `pm uninstall` refused);
  volume guard (volume 0, silent, "Do Not Disturb"; each command that changes the volume or DND must succeed, and the
  guard must log a correction of its own, `applied=[...]`); reboot; update via `adb install -r -t`; maintenance mode
  (start, end, expiry with a shortened duration via the debug hook; whether the maintenance alarm fired and how late
  is only stated in the line); reboot ends maintenance mode; crash-loop escape (`crash_on_start`; ending maintenance
  mode with `end_maintenance` leaves it on, `end_escape` ends it); missed call from
  a saved contact (a test contact is created and deleted again, no crash, the app stays in front); per-device
  settings through the debug hook `settings_set` (11b: a restriction set to "not managed" is lifted and not counted
  in the status, the missed-call markers off hand `READ_CALL_LOG` back, a new process after `install -r` keeps both,
  back to managed and markers on both are applied again, and an uninstall block added by a setting is lifted when
  the setting is reset); export and import of the settings (11c); home screen after a call (11d: with Settings in
  front, a simulated call is answered
  and ended through the console; ElderShell must come to the front with one `RETURNED_HOME` event; with the screen
  turned off during the call (`KEYCODE_SLEEP`) nothing may start while it is off, and waking it (`KEYCODE_WAKEUP`,
  lock screen "None", so Android sends `ACTION_USER_PRESENT`) must bring ElderShell with one `after_call_deferred` event; once more with the swipe lock screen
  turned on (`locksettings set-disabled false`, no credential): waking shows the lock screen and nothing starts,
  dismissing it brings ElderShell; the lock screen is turned off again right after, and in the cleanup if the run
  stops in between; with `return_home_after_call` set to false through the debug hook Settings must stay in front,
  also after a call with the screen off); device values (11e: the emulator's five settings and the two grants are saved before
  check 1a and put back by the cleanup once the Device Owner is gone, also after a failure or an interrupt; with the grants
  from `provision.sh` the four values are set (the font size managed at 115 % for the check), set again within a
  tick after `settings put` by hand (each put must succeed; the screen turned with `user_rotation` 1 as well; the
  font size separately, as
  its change recreates the home screen), left alone for 40 s in maintenance mode (admin row `PAUSED_MAINTENANCE`) and set
  again when it ends; with `WRITE_SECURE_SETTINGS` revoked and `WRITE_SETTINGS` denied every value is
  `PERMISSION_MISSING`, nothing is written for 40 s and nothing counts as a deviation; granted again, they are set
  again; back at "not managed", the font size is left alone for 40 s; the SOS gesture itself is never pressed); the
  self-update (12a, 12m, 12b) from `scripts/UpdateTestServer.java` on the
  host through `adb reverse` and the debug hook `update_now`: first N+1 signed with a throwaway key must be downloaded
  and refused (`verify_signer`) with nothing changed; then "Only over Wi-Fi" (12m): the update job's network
  requirement must follow `only_unmetered_network` (`dumpsys jobscheduler`), and with the emulator's Wi-Fi marked
  metered (`cmd netpolicy set metered-network <ssid> true`, in maintenance mode, as `no_config_wifi` keeps the
  override from being stored; the emulator's Wi-Fi is unmetered otherwise, and the earlier override is restored, also
  in the cleanup) `update_now` and `update_check` must be blocked with `no_unmetered_network` without a single
  request, while `update_now --ez metered true` checks, and a following `update_now` without it is blocked again;
  then the real N+1 (built by the script with
  `-Peldershell.versionCode=<N+1> -Peldershell.debugTestOnly=false`, or `--update-apk`) must install silently and
  come back with Device Owner, restrictions, HOME, volume guard and the events; the cleanup installs N again
  (`adb install -r -d -t`); the Telegram reports (12r) against `scripts/TelegramTestServer.java` on the host through
  `adb reverse` and the debug hooks of `DebugReportReceiver`, with made-up test credentials: with the switch off by
  default no report job exists; switched on, job 3703 follows "Only over Wi-Fi" (`dumpsys jobscheduler`: unmetered
  by default, any network with the setting off, unmetered again), and the first run, started by job 3704 itself
  (a manual run is only a diagnostic: the check fails even if it succeeds), sends the alive notice, exactly one report
  file if the debug hook `admin_status` shows a deviation other than `REPORT:` ones and none otherwise, no alert for
  an event logged before the switch-on, and leaves no one-shot job waiting; switched off, both jobs are
  gone; on again, a new important event leaves job 3704 pending for the coalescing wait (20 to 35 s, unmetered),
  the server counts no alert in the 25 s after the event, and then exactly one alert ("1 important event"), one message
  and one report file go out; a settings export written by the hook holds `telegram_auto_send=true` and neither
  credential; a 401 stops the reports (the run sends `SETUP_NEEDED`, a second run through the debug hook sends no
  request) until a test message goes through, which lifts the stop and brings the alive notice; a 429 with `retry_after`
  300 puts the next run at 300 s or more and job 3704 at 280 s or more; if the emulator's Wi-Fi can be marked metered
  (in maintenance mode, as in 12m; otherwise this step is skipped with a note) both jobs wait for an unmetered network,
  a run through the debug hook (job 3799) is held back without a request, a test message without the mobile data
  allowance is held back without a request, one with it goes out exactly once, and the next one without it is held back
  again; every request carried the test token and chat ID; neither appears in a dump of the event log or, searched only
  after a unique end mark written after the reset, in a logcat capture of all tags that ran from before the first
  credential operation and holds the credential save; `report_reset` reports every part done and leaves no job, no
  credentials, no test URL, the switch off and the runner state fields the script reads (sends, alerts, stop, back-off)
  empty. The cool-down, the daily cap, the coalescing of many events, the failure limit and the stall, redirect, 5xx and
  400 answers are left to the JVM tests; Device Owner removal via the debug hook `release`.
- Sources: restrictions from `dumpsys user` ("Effective restrictions"), home screen from
  `cmd package resolve-activity`, permissions from `dumpsys package` (`POLICY_FIXED`), volume guard from
  `dumpsys activity services`. The debug hook `status` serves as a cross-check and is the only source for the app's
  own uninstall block (there is no shell query for it). No shell query reliably shows whether the home screen is set
  by policy (persistent) or only as a normal default app; for that, the debug status and the result of the removal
  (`released=true failed=[]`) count.
- Not covered: HyperOS/MIUI (autostart, battery, its own quick settings), real telephony over the mobile network and
  real ringtone volume, the real Signal (the Signal marker is not checked), a release APK (only the testOnly debug
  APK can be removed again via adb), the removal through the UI with the PIN, factory reset and safe mode (the
  restrictions are only read as set, not tried out), and the real Telegram Bot API (only its local stand-in). 12r
  does not prove the 30 s coalescing exactly (it only samples the alert count), skips step h when the emulator's
  Wi-Fi cannot be marked metered, and checks only selected state fields after the reset.

## Known gaps

- In the quick settings (status bar), mobile data can still be turned on and off despite the restrictions
  (emulator, Android 15). There is no restriction of its own for this. Wi-Fi can no longer be switched there with
  the restrictions; to set up Wi-Fi, turn on maintenance mode.
- With a Device Owner, Android permanently shows "This device belongs to your organization".
- The app cannot dial emergency numbers (112, 110, 911) directly: for these, Android opens the Phone app with the
  number. The app therefore opens it itself on purpose, without its own confirmation; the person must start the
  call there.
- The minimum volume is only observed on Android 15. The volume guard does not lift "Do Not Disturb" on HyperOS
  (see [Volume guard](device-owner.md#volume-guard)).
- The PIN is in the APK as a hash and can be recovered from it (see [Setting the admin PIN](administration.md#setting-the-admin-pin)).
- Telegram bot chats are not end-to-end encrypted, a Telegram report may arrive twice or late, and a failed removal
  of the bot token and chat ID can in rare double faults leave a changed state (see [Reports over Telegram](reports.md#reports-over-telegram),
  "Limits").
