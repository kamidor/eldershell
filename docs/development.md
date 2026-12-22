# Development

How to build and check the app, the provisioning script and a map of the code. Tests, emulators and known gaps are
in [testing.md](testing.md).

Everything runs in the Nix shell; there is no Android Studio. Always run commands from the repository root:

```sh
nix develop                                   # interactive shell
nix develop -c ./gradlew assembleDebug        # debug APK: app/build/outputs/apk/debug/app-debug.apk
nix develop -c ./gradlew assembleRelease -Peldershell.updateRepository=<owner>/<name>
                                              # release APK (without a key: app-release-unsigned.apk); without a
                                              # repository only with -Peldershell.noUpdates=true
nix develop -c ./gradlew testDebugUnitTest    # JVM tests
nix develop -c ./gradlew check                # all code checks and the JVM tests (acceptance command)
nix develop -c ./gradlew ktlintFormat         # fix the Kotlin formatting where ktlint can
```

## Code checks

`nix develop -c ./gradlew check` is the command every change must pass. It needs no device and runs:

- the JVM unit tests;
- Android Lint for the debug and the release variant; every finding is an error. Checks that do not apply are
  switched off in `app/lint.xml`, each with its reason; a single false positive is suppressed where it occurs
  (`tools:ignore`, `@SuppressLint`), also with a reason. There is no lint baseline;
- ktlint on all Kotlin sources and build scripts, with the rules in `.editorconfig` (IntelliJ IDEA style, 120
  columns, trailing commas);
- the Kotlin compiler with warnings as errors, also for the release code and the instrumented tests (compiled, not
  run);
- `bash -n` and shellcheck on `scripts/*.sh` and `scripts/hooks/*` (Gradle task `checkScripts`);
- that the newest `CHANGELOG.md` entry (`## <versionName> (<versionCode>) - <date>`) is the version in
  `app/build.gradle.kts` (`ReleaseConsistencyTest`): a version raise needs its changelog entry in the same change.

On GitHub the same command runs for every pull request and every push to `main` (`.github/workflows/check.yml`),
there without Nix: the runner brings Java, the Android SDK and shellcheck. The job also validates the Gradle wrapper
and, when it fails, keeps `app/build/reports` as a download for 14 days. The actions are pinned to commit SHAs;
Dependabot (`.github/dependabot.yml`) proposes updates for them and for the Gradle dependencies once a month.

A pre-commit hook runs the quick part (ktlint, `bash -n`, shellcheck) on the staged content only and never changes a
file. Activate it once per clone:

```sh
git config core.hooksPath scripts/hooks
```

Outside the Nix shell the hook runs itself inside `nix develop`. `git commit --no-verify` skips it.

Instrumented tests (`app/src/androidTest`) run with `./gradlew connectedDebugAndroidTest` against a running
emulator; set `ANDROID_SERIAL=<serial>` for this.

Key data: minSdk 33 (Android 13), compileSdk and targetSdk 36. Debug builds are `testOnly`; a Device Owner set with
them can be removed again via adb. Release builds are not `testOnly`.

## Setup (provisioning)

[docs/setup-guide.md](setup-guide.md) is the step-by-step version of this section for the person who sets up a phone.

`scripts/provision.sh` installs the app, sets it as Device Owner and starts it:

```sh
nix develop -c scripts/provision.sh [--dry-run] [--allow-test-only] [--no-device-owner] [--yes] <apk> [serial]
nix develop -c scripts/provision.sh --owner-only [--allow-owner-only-on-phone] [--allow-test-only] [--yes] <apk> [serial]
```

What it does, in order: install the APK, `dpm set-device-owner`, notification access for the app button marker, the two
grants for the device values (`WRITE_SECURE_SETTINGS` and the `WRITE_SETTINGS` app op), start the app, and print
notes on the manual steps. If the app is already Device Owner, it is only updated. A failed notification access or
grant only prints a warning with the command to run by hand (on HyperOS the grants need "USB debugging (Security
settings)").

What it refuses or asks:

- Without a serial, `ANDROID_SERIAL` is used if set; with neither and more than one device attached, it aborts.
- An APK with a package name other than `dev.eldershell.app` is refused before the device is touched. An unsigned
  APK is refused too.
- A debug build (testOnly or debuggable) is refused without `--allow-test-only`. For the real phone use the signed
  release APK. An APK that is debuggable but not testOnly is refused always: its Device Owner could never be
  removed via adb, and it carries the debug hooks and possibly the default PIN.
- Android refuses `set-device-owner` while there are accounts or more than one user. The script checks for both and
  reports it; it removes nothing itself. It also aborts if another Device Owner or a Profile Owner is set.
- For a release (non-testOnly) APK it shows device, serial and package, warns that this Device Owner cannot be
  removed via adb, and asks to type `YES`. `--yes` skips the question.
- A failed installation stops the script with an `ERROR:` line and the output of `adb install`. When the result is
  unknown (for example a lost connection), check the installed `versionCode` before running it again.
- If a step after setting the Device Owner fails, running the same command again finishes the setup.

The app enforces its policy as soon as it becomes Device Owner, also when it was already running as the home
screen. This is checked on the emulator (acceptance check 1a), not yet on the real phone. Options:

- `--owner-only` makes the already installed app Device Owner and grants its rights, without installing or starting it
  (for check 1a of the acceptance test). It is refused on anything but an emulator unless `--allow-owner-only-on-phone`
  is given. The flags of the installed app, not those of `<apk>`, decide the refusals and the `YES` question.
- `--dry-run` only prints the commands and does not talk to any device.
- `--no-device-owner` only installs, allows the notification access and starts the app (fallback without
  restrictions), and names the manual steps: choose the home app,
  `adb shell cmd notification allow_dnd dev.eldershell.app`, grant contacts, phone and call log through the "Allow
  access" button, and notifications in the system's app settings.

The script never does a factory reset, removes no accounts and changes no settings other than the steps named.

### Xiaomi: manual steps (MOSTLY NOT TESTED)

This list is a guess from general knowledge about MIUI/HyperOS. On a Redmi Note 13 4G (HyperOS) the debug build was
made Device Owner via adb, and the adb install prompt below was seen; the other steps were not checked one by one,
and provisioning with the release build was not tried. Names and order of the menus may differ.

- [ ] Before the reset: sign out of the Mi account (this also turns off "Find device") and remove the Google and
  any other account. Otherwise the phone may ask for that account after the reset (activation lock, factory reset
  protection). From manufacturer documentation; not tested.
- [ ] Reset the phone to factory settings by hand and set it up without a Google account.
- [ ] Turn on developer options and USB debugging, and also "USB debugging (Security settings)"; without it,
  `dpm set-device-owner` may fail on a permission. According to reports, this switch requires an inserted SIM card
  and a signed-in Mi account.
- [ ] Also turn on "Install via USB" (it also needs the Mi account, so do it before removing the account). Without
  it, Xiaomi reportedly refuses `adb install` with `INSTALL_FAILED_USER_RESTRICTED`. Tested on a Redmi Note 13 4G:
  every install over adb, including `provision.sh`, brings up a prompt on the phone that must be tapped by hand.
  Unattended installs over adb do not work there.
- [ ] Then remove the Mi account and all other accounts again. Delete Second Space, "Dual Apps" and further users.
- [ ] Optional, and only here, before the script: turn off "MIUI optimization" in the developer options (reboot
  needed). According to reports, switching it resets app permissions and special app access; if it is switched
  after the script, run the script again. Not tested.
- [ ] Make sure that only one phone app answers calls, otherwise Android asks "Complete action using" on every call.
- [ ] Run the script with the signed release APK (see above).
- [ ] Right after provisioning: look in `adb shell dumpsys device_policy` for user restrictions on ElderShell's
  admin besides those in [Restrictions](device-owner.md#restrictions-device-owner-only). The app tries to clear such
  a restriction; one that stays is logged and blocks neither the enforcing nor "Remove Device Owner". Stock Android
  15 attaches none; HyperOS, One UI and Android 16 were not checked, so note what you find there.
- [ ] Switch off the notifications of unwanted apps by hand (Settings -> Notifications): the app does not do that.
- [ ] Allow autostart for the app and set its battery setting to "No restrictions".
- [ ] Then set up the Google account, Signal and contacts; mark the most important contacts with a star. Whether
  adding an account later with a Device Owner causes problems was not checked.

## Internal structure

The sources are in `app/src/main/kotlin/dev/eldershell/app/`. The behaviour is described in the other files of this
folder; the code and its comments are the reference for how each part works.

| Where | What |
|---|---|
| `ElderShellApp.kt` | process start: crash-loop check, crash handler, settings preload, background work |
| `HomeActivity.kt` | the home screen activity |
| `Config.kt` | tunables (intervals, limits, delays) |
| `policy/` | Device Owner policy: restrictions, maintenance mode, crash-loop escape, device values, release |
| `guard/` | volume guard service, boot receiver, return to the home screen after a call |
| `settings/` | per-device settings, their store, export and import |
| `admin/` | admin area logic and the admin PIN |
| `ui/` | Compose screens |
| `contacts/`, `call/` | contacts and their photos, placing a call |
| `markers/`, `apps/` | missed-call and app button markers, the Apps page |
| `update/` | self-update: release lookup, APK check, install, update job, automatic end of the escape |
| `report/` | Telegram status reports and their jobs |
| `diag/` | event log and its archive |
| `net/`, `power/`, `work/` | HTTP and network route, battery state, serial background work |

Rules a change must follow:

- **Nothing throws** out of `Application.onCreate`, a receiver, the guard service or a composable. This is kept by
  hand: each start step catches; a receiver catches `Throwable` itself or hands its work to a helper that does and
  always finishes the broadcast; composables have no common wrapper, each catches its own system calls.
- **The crash-loop check runs early** at process start, before anything that could crash again, and must not
  depend on the settings. The crash handler's bounded lock waits are documented in `policy/CrashGuard.kt`.
- **The main thread never reads or writes the settings file.** Until the settings are loaded, the policy leaves
  everything that depends on them as it is and the home screen keeps the markers and charge hint off. The uninstall
  sweep, the release of the Device Owner, maintenance start and end, the event archive and the blocking update calls
  also never run on the main thread.
- **Return to the home screen after a call** relies on shared flags in `guard/ReturnHomeAfterCall.kt`: every new way
  for ElderShell to start another activity calls `ReturnHomeSignals.ownAction()` first, a new admin screen sets
  `isAdminArea` in `ui/Screen.kt`, and a file picker sets `pickerOpen`.
- **Storage:** device-protected storage is readable before the first unlock (boot receiver, guard); the rest is not.
  The policy state, crash history, settings, event log, updater state and report state are device-protected; the
  downloaded APK, the app lists and the Telegram credentials are not.

Periodic work: the guard checks every 30 seconds while it runs; an alarm ends a maintenance window; the update job
runs hourly; a job checks hourly for the automatic end of the escape; the Telegram reports have a periodic job and a
one-shot job for urgent runs. Battery, screen, Device Owner and the night window are checked during an update
run, not by its job; calls, network, back-off and the alert limits likewise when a report run starts. Neither
the update job nor the report jobs run before the first unlock. If the system refuses to schedule a report job, the
app retries on its own. The escape's automatic end needs a newer version installed by
the self-update (conditions: [Crash-loop escape](device-owner.md#crash-loop-escape)).
