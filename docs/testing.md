# Testing

What is tested and what is not, the emulators, the acceptance test on the emulator and the known gaps.

## What is tested and what is not

**Android 15 emulator** (`google_apis`, not Xiaomi), tested: setting the Device Owner via adb, the restrictions,
the volume guard, reboot, update via `adb install -r`, the self-update N -> N+1 from a local test server (and the
refusal of a differently signed APK) and once from the real GitHub Releases,
removal of the Device Owner, the provisioning script.

**Xiaomi Redmi Note 13 4G** (HyperOS, Android 15):

- Tested: the debug build runs as Device Owner (a testOnly build, set once via adb) and as the home screen, with
  the volume guard running and the restrictions applied.
- Tried by hand: the return to the home screen after an answered call (the home screen comes back).
- Tested: the signed release build (0.2.0) as Device Owner and home screen, with the volume guard running and the
  restrictions applied; two self-updates from the real GitHub Releases ("Beta") installed by themselves, the first
  at night on the charger (0.2.0 to 0.2.2).
- Not yet verified: export and import of the settings.
- A "Do Not Disturb" set to "Priority" was not lifted (see [Volume guard](device-owner.md#volume-guard)).
- An install over adb brings up a prompt on the phone ("Install via USB") that must be tapped by hand, so
  unattended adb installs do not work there.

**Samsung Galaxy A17 5G**: not tested yet.

Not tested on a real phone, in particular:

- the autostart and battery restrictions of MIUI/HyperOS against the foreground service,
- the other HyperOS quick settings tiles (beyond the "Do Not Disturb" result above),
- the real ringtone volume on incoming calls,
- behaviour when a Google account is added after the setup,
- Android 16,
- the [device values](administration.md#device-values) on HyperOS: whether its Emergency SOS follows the setting
  the app writes, whether the power button ends a call with its dialer, whether it keeps or resets the values, its
  font size steps, the home screen at 130 %, and the release build's write of the SOS setting (the emulator's
  device-value checks ran debug builds, which take a different path),
- "Only over Wi-Fi" on real mobile data or a real hotspot: the emulator only had its Wi-Fi marked as metered, so
  whether Android marks a given hotspot as metered, and how quickly it reports a switch to mobile data during a
  download, were not seen,
- the markers: real missed calls over the mobile network, whether HyperOS writes the call log the same way (number
  as `+49…` or `0…`), whether the Device Owner can grant the call log permission and keep the notification listener
  alive on HyperOS, and how the real Signal behaves. Signal is not installed on the emulator; the marker was checked
  with a test notification from the shell (see [Emulators](#emulators)).

The GitHub test on the emulator used release-signed builds (0.2.0 to 0.2.1). A real network change or Wi-Fi loss during the
download is untested, and so is a self-update on a real phone without the charger.

The Telegram reports were never tested against the real Bot API or on a real phone, only against local stand-ins.
JVM tests cover the decision logic, the schedule, the texts, the Bot API answers, the transport and the credential
store, and that neither the bot token nor the chat ID reaches the app's log messages. Instrumented tests on the UI
emulator cover the jobs, the credential storage, HTTP against a loopback server and the "Reports" section; the
acceptance test runs the whole path on the Device Owner emulator.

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
- Debug builds contain adb hooks that trigger policy, update and report functions and write to logcat (tag
  `ElderShellPolicy`, volume guard: `ElderShellGuard`). Release builds do not contain them. The actions are listed
  in the receivers under `app/src/debug/`.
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
the acceptance test or `emu kill` against it). `--serial emulator-5556` and the debug APK are also the defaults.
Further options: `--update-apk <apk>` (a debug APK with a higher versionCode, not testOnly; without it the script
builds one) and `--keep` (the Device Owner is not removed at the end); `scripts/acceptance.sh --help` describes them.

- `--list` prints the check ids (no device needed). `--only <id>[,<id>...]` runs the setup (the Device Owner is set),
  the chosen checks and the teardown, which still removes the Device Owner; a check that relies on state an earlier
  one leaves can fail alone.
- Every adb call has a limit of 60 seconds (an install 180), and `--time-limit <seconds>` (default 5400) ends the whole
  run: it cleans up and exits with 124.

- The script only runs against an emulator, never against the AVD `oma35`. It aborts if the APK is not testOnly or
  if a Device Owner other than the testOnly debug APK is already set.
- It never calls anyone and never dials; it only simulates incoming calls through the emulator console.
- It prints `PASS`/`FAIL`/`SKIP` with a reason per check and a summary, and exits non-zero if something failed. At
  the end, also after an error or Ctrl+C, it removes the Device Owner, unless `--keep` is given.

What the checks cover (the script is the reference for the details):

- provisioning: the running app becomes Device Owner and has the restrictions, its permissions and the volume
  guard within seconds, without a restart; then a normal provisioning with `scripts/provision.sh`,
- the eight settings restrictions, the fixed home screen, the app's own "Force stop" and uninstall blocks, its
  permissions and notification access; that no other app is hidden or has notifications denied,
- restrictions from outside: airplane mode and Wi-Fi from the shell have no effect, creating a user and
  uninstalling the app are refused,
- the volume guard against volume 0, silent mode and "Do Not Disturb",
- reboot, update via `adb install -r`, maintenance mode (start, end, expiry, ended by a reboot), the crash-loop
  escape and a missed call from a saved contact,
- per-device settings, their export and import, and the device values (the SOS gesture itself is never pressed),
- the blocks moving between chosen apps on the home page, also in maintenance mode and across a restart, and
  cleared on the reset to the default and when the Device Owner is removed,
- the return to the home screen after an answered call, also with the screen off, with a swipe lock screen, and
  with the setting turned off,
- the self-update from `scripts/UpdateTestServer.java`: an APK signed with another key is refused, "Only over
  Wi-Fi" blocks it on a metered network, and the real N+1 installs silently and keeps the Device Owner features,
- the Telegram reports against `scripts/TelegramTestServer.java` with made-up credentials, including that token
  and chat ID do not appear in the event log or logcat; the cool-down, the daily cap and the failure limit are left
  to the JVM tests,
- the removal of the Device Owner.

Not covered: everything above that was not tested on a real phone or against the real Bot API, the Signal marker,
a release APK (only the testOnly debug APK can be removed again via adb), the removal through the UI with the PIN,
and factory reset and safe mode (the restrictions are only read as set, not tried out). The Telegram check does not
prove the coalescing wait exactly and checks only part of the state after the reset.

## Instrumented tests on oma35

`scripts/ui-tests.sh` runs `connectedDebugAndroidTest` on `emulator-5554` after checking that it is the AVD `oma35`
(any other device is left alone), and restores the emulator afterwards, also after a failure: the debug APK again, the
five permissions, ElderShell as the home app, the per-device settings (debug hook `settings_reset`) and the app's
language. Its exit status is the test result (3: tests passed, restore failed).

```sh
nix develop -c bash scripts/ui-tests.sh
nix develop -c bash scripts/ui-tests.sh -- -Pandroid.testInstrumentationRunnerArguments.class=dev.eldershell.app.update.SessionInstallerTest
```

The tests never place a call and never make the emulator Device Owner. What needs a Device Owner (the silent install
commit, the receivers' enforcing path) is checked by the acceptance script instead.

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
- The PIN is in the APK as a hash and can be recovered from it (see
  [Setting the admin PIN](administration.md#setting-the-admin-pin)).
- Telegram bot chats are not end-to-end encrypted, a Telegram report may arrive twice or late, and in rare double
  faults a failed removal of the bot token and chat ID can leave a changed state (see
  [Reports over Telegram](reports.md#reports-over-telegram), "Limits").
