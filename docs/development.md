# Development

How to build and check the app, the provisioning script and the internal structure. Tests, emulators and known
gaps are in [testing.md](testing.md).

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
  columns, trailing commas); `./gradlew ktlintFormat` fixes most findings;
- the Kotlin compiler with warnings as errors, also for the release code and the instrumented tests (compiled, not
  run);
- `bash -n` and shellcheck on `scripts/*.sh` and `scripts/hooks/*` (Gradle task `checkScripts`).

A pre-commit hook runs the quick part (ktlint, `bash -n`, shellcheck) on the staged files only. It checks the
staged content and never changes a file. Activate it once per clone:

```sh
git config core.hooksPath scripts/hooks
```

The hook needs `ktlint` and `shellcheck`, which the Nix shell provides; outside it the hook runs itself inside
`nix develop`. `git commit --no-verify` skips it.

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

- Without a serial, `ANDROID_SERIAL` is used if set (the device must be attached). If neither is the case and more
  than one device is attached, the script aborts.
- An APK with a package name other than `dev.eldershell.app` is refused before the device is touched.
- The script reads `testOnly` and `debuggable` from the APK (`aapt2 dump badging`) and prints both. A debug build
  (testOnly or debuggable) is refused without `--allow-test-only`; Device Owners set with a testOnly APK stay
  removable via adb; for the real phone, use the signed release APK. An APK that is debuggable but not testOnly (a
  debug build with `-Peldershell.debugTestOnly=false`, like the N+1 APK of the acceptance test) is refused always,
  also with `--allow-test-only`: its Device Owner could never be removed via adb, and it carries the debug hooks and
  possibly the default PIN. The script refuses an unsigned APK (`apksigner` is needed; its output is shown).
- It checks that there are no accounts (`dumpsys account`) and only one user (`pm list users`). Otherwise Android
  refuses `set-device-owner`. The script reports this and removes nothing itself.
- If another Device Owner or a Profile Owner is already set, the script aborts before installing.
- For a non-testOnly APK (release), the script asks before setting the Device Owner: device, serial and package are
  shown, together with the note that this Device Owner cannot be removed via adb, and `YES` must be typed. `--yes`
  skips the question.
- The installation counts as done only if `adb install` exits with 0 and ends with `Success` (or with `Success`
  followed by the `Install command complete in ... ms` line of an incremental install). Otherwise the script
  stops with an `ERROR:` line and the output of `adb install`. If the package manager refused the APK (a complete
  `Failure [<code>...]` reply as adb's last line), nothing was changed on the device; the script names the cause in plain words for an APK signed with
  another key than the installed app (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) and for an APK older than the installed
  app (`INSTALL_FAILED_VERSION_DOWNGRADE`). Without such an answer (for example a lost connection) the result is unknown: the
  script says so and prints the command that shows the installed `versionCode`; check it before running again. If
  the app already was Device Owner, the recovery steps follow as below.
- If `set-device-owner` fails, the APK is already installed anyway; the script names `adb uninstall`. If after that
  (with the Device Owner set) the check or a later step fails, it says "Device Owner is already set": running the
  same command again finishes the setup (the app is then already Device Owner: no account check, no `YES`); as a
  fallback it prints the remaining `adb` commands (notification access, the two grants, the app start) and the
  manual steps.
- After that: installation, `dpm set-device-owner dev.eldershell.app/.policy.AdminReceiver`, check with
  `dpm list-owners`, notification access for the Signal marker
  (`cmd notification allow_listener dev.eldershell.app/dev.eldershell.app.markers.SignalNotificationListener`,
  checked with `settings get secure enabled_notification_listeners`, skipped if already granted; also with
  `--no-device-owner`; if it fails, the script only prints a warning and continues), the two grants for the device
  values (not with `--no-device-owner`, also with `--owner-only`): `pm grant dev.eldershell.app
  android.permission.WRITE_SECURE_SETTINGS` (checked in `dumpsys package` for `granted=true`) and `appops set
  dev.eldershell.app WRITE_SETTINGS allow` (checked with `appops get`); a refused grant only prints a warning with
  the command to run by hand and the hint that HyperOS needs "USB debugging (Security settings)", start the app,
  print notes on the manual steps. If the app is already Device Owner, it is only updated.
- The app enforces its policy as soon as it becomes Device Owner, also when it was already installed and running as
  the home screen: its device admin receiver (`AdminReceiver`, on `DEVICE_ADMIN_ENABLED` and `DEVICE_OWNER_CHANGED`)
  applies the restrictions and restarts the volume guard as `systemExempted`, and the broadcast is finished; the
  uninstall sweep follows on a background thread of its own. A running home page shows the granted
  permissions at once. Checked on the emulator (acceptance check 1a); not yet on the real phone.
- `--owner-only` only makes the already installed app Device Owner, without installing or starting it (for check
  1a of the acceptance test). It is refused on anything but an emulator (serial `emulator-*` and `ro.kernel.qemu` or
  `ro.boot.qemu` = 1) unless `--allow-owner-only-on-phone` is given. The flags of the installed app (`dumpsys
  package`, `pkgFlags`), not those of `<apk>`, decide: the same refusals as above, and the `YES` question unless the
  installed app is testOnly.
- `--dry-run` only prints the commands and does not talk to any device.
- `--no-device-owner` only installs and starts (fallback without restrictions) and names the manual steps: choose
  the home app, `adb shell cmd notification allow_dnd dev.eldershell.app`, grant permissions (contacts, phone and
  call log through the "Allow access" button; notifications in the system's app settings, as the button does not
  ask for them).
- The script never does a factory reset, removes no accounts and changes no settings other than the steps named.

### Xiaomi: manual steps (MOSTLY NOT TESTED)

This list is a guess from general knowledge about MIUI/HyperOS. On a Redmi Note 13 4G (HyperOS) the debug build was
made Device Owner via adb, and the adb install prompt below was seen; the steps of this list were not checked one by
one, and provisioning with the release build was not tried. Names and order of the menus may differ.

- [ ] Before the reset: sign out of the Mi account (this also turns off "Find device") and remove the Google and
  any other account. Otherwise the phone may ask for that account after the reset (Xiaomi's activation lock,
  Google's factory reset protection) before it can be set up again. From manufacturer documentation; not tested.
- [ ] Reset the phone to factory settings (by hand, the script never does that) and set it up without a Google
  account.
- [ ] Turn on developer options and enable USB debugging. On Xiaomi there is also "USB debugging (Security
  settings)"; without it, `dpm set-device-owner` may fail on a permission. According to reports, this switch
  requires an inserted SIM card and a signed-in Mi account.
- [ ] Also in the developer options: turn on "Install via USB" (also requires the Mi account, so do it before
  removing the account). Without this switch, Xiaomi reportedly refuses `adb install` with
  `INSTALL_FAILED_USER_RESTRICTED`. Tested on a Redmi Note 13 4G: every install over adb brings up an "Install via
  USB" prompt on the phone that must be tapped by hand; so at every installation (including `provision.sh`) watch
  the phone and confirm the prompt. Unattended installs over adb do not work there.
- [ ] Then remove the Mi account again, as well as all other accounts. Delete Second Space, "Dual Apps" and further
  users. With an account on the device, Android refuses `set-device-owner`.
- [ ] Optional, and only here, before the script: turn off "MIUI optimization" in the developer options (can affect
  provisioning and background services; reboot needed). According to reports, switching it resets app permissions
  and special app access; switched after the script, it could undo the notification access and the two grants, so
  run the script again then. Not tested.
- [ ] Make sure that only one phone app answers calls, otherwise Android asks "Complete action using" on every call.
- [ ] Run the script with the signed release APK (see above).
- [ ] Right after provisioning: look in `adb shell dumpsys device_policy` for user restrictions on ElderShell's
  admin besides the eight of the table under [Restrictions](device-owner.md#restrictions-device-owner-only). The app tries once per process to clear such a
  restriction; one that stays is logged and blocks neither the enforcing nor "Remove Device Owner". Stock Android 15
  attaches none; HyperOS, One UI and Android 16 were not checked, so note what you find there.
- [ ] Switch off the notifications of unwanted apps by hand (Settings -> Notifications): the app does not do that.
- [ ] Allow autostart for the app.
- [ ] Set the app's battery setting to "No restrictions".
- [ ] Then set up the Google account, Signal and contacts; mark the most important contacts with a star. Whether
  adding an account later with a Device Owner causes problems was not checked.

## Internal structure

What a change must know about start order, storage, threads and periodic work. The behaviour is in the other files of this folder.

**Start order.** `ElderShellApp.onCreate` runs, in this order: `Events.install` (cheap, opens nothing; every later step
can record); `UpdateWork.installProbation` (the crash handler counts crashes of a new version through it); the
crash-loop check (`CrashGuard.isEscapeDue`, then `UpdateWork.escaped` and `PolicyApplier.escapeCrashLoop`, from the
static lists only, before anything that could crash again; the crash history is cleared only after a complete escape);
`installCrashRecorder` (before any background thread starts, so a crash there counts; reads the boot count once for the
handler); `Events.startArchive`; `OldAppPolicyCleanup.request`; `DeviceSettingsStore.preload` (on the thread
`eldershell-settings`, 3 tries 1 s apart; after the crash check, which must not depend on the settings);
`afterSettingsLoaded`; `DebugHooks.install` (debug builds only); `CallQuietObserver.ensure` (calls are watched from
process start, guard or not); `CacheReportFiles.deleteLater`; `UpdateWork.onProcessStart` (on the updater thread:
recover an install, sync the update job, check the escape's automatic end); `ReportWork.onProcessStart` (a check of
the Telegram reports on a report worker: the jobs follow the switch, an important event a crashed process left is
picked up; nothing before the first unlock). No step lets an exception out.

Main-thread code never reads the settings file: `settingsForCaller` returns only what is loaded and starts a preload
otherwise. Until then enforce leaves restrictions (except for maintenance mode and the escape), the force-stop list and
other apps' uninstall blocks as they are (`PolicyPlan.of` with null settings), the home screen uses
`DeviceSettings.NOT_LOADED` (markers and charge hint off) and no device value is written. What catches up once the
settings are loaded: `ElderShellApp.afterSettingsLoaded` (`enforceCore`, which also queues a device values pass,
`SignalNotificationListener.refresh`, `UpdateWork.sync`, `ReportWork.settingsChanged`, then `SettingsApplied.signal`);
in `HomeActivity` a collector of `DeviceSettingsStore.flow` (settings, call log observer, contacts reload) and one of
`SettingsApplied.count` (call log observer and reload: `READ_CALL_LOG` may only now be granted);
`VolumeGuardService.onCreate` (checks the volumes once they are loaded). Background code loads the settings itself
(`DeviceSettingsStore.currentOrNull`).

**Storage.** Device-protected storage is readable before the first unlock (boot receiver, guard); the rest is not.

| Store | Storage | Owner | Remove Device Owner / crash-loop escape |
|---|---|---|---|
| prefs `policy` | device | `PolicyState` (maintenance window, `home_applied`, `crash_escaped`, `crash_escape_version`, `crash_escape_auto_end_*`), `CrashGuard` (`crash_times_elapsed`, `crash_boot_count`, `crash_version_code`), `GuardRecord` (`guard_*`), `CallVolumeRecord` (`call_volume_*`), `admin/StoredPin.kt` (`admin_pin_hash`) | release: `clearLocalState` removes the `PolicyState` keys in one write once Device Owner is gone, the rest stays; an enforce that finds no Device Owner removes what is left of them; escape: sets `crash_escaped` and its version, removes `home_applied` and, once complete, the crash history |
| prefs `device_settings` | device | `DeviceSettingsStore` | kept (see [Per-device settings](administration.md#per-device-settings)) |
| prefs `events`, file `events_archive` | device | `EventLog`, `EventArchiver` | kept (see [Event log](administration.md#event-log)) |
| prefs `updater` | device | `Updater`, `UpdateProbation` (through `RestoringStore`: a write that fails on disk is undone in memory) | kept by the release; on a crash `UpdateProbation` records the version and counts a trial crash, the escape marks the version on trial faulty |
| `update/download.tmp`, `update/candidate.apk` in `noBackupFilesDir` | credential | `SystemUpdateOps` | kept; deleted by the updater |
| prefs `managed_apps`, `favourite_order` | credential | `ManagedAppsStore`, `FavouriteOrderStore` | kept |
| `cache/reports/eldershell-report.txt` | credential | `CacheReportFiles` | kept; deleted as in [Event log](administration.md#event-log) |
| prefs `report_state` | device | `ReportRunner` through `KeyValueReportStateStore` (what the Telegram reports last sent and when, alert times, back-off, a setup stop, important events owed; no secrets) | kept |
| prefs `telegram_credentials` | credential | `TelegramCredentialsStore` (`bot_token`, `chat_id`, and `identity`, a random number that changes with every save and removal) | kept; "Remove bot token and chat ID" deletes the two values and keeps the file with a new `identity` |
| prefs `app_ledger`, key `app_policies_clean` in `policy` | device | `DpmOldAppPolicyOps` (read, then deleted) | the release runs the clean-up once more first |
| prefs `debug_hooks`, the external files directory | device, external | debug builds only | kept |

**Threads.** The main thread runs `HomeActivity` (with `enforceCore` in `onCreate`), Compose, every `onReceive` and
`VolumeGuardService` (its 30-second tick calls `PolicyApplier.tryEnforce`, which skips a round while the policy lock is
held; `ReturnHomeAfterCall` runs on its handler). Single-thread executors, each daemon: `ElderShellEvents` (event log
writes, archive transfers), `eldershell-receiver` (`ReceiverWork`: boot, update, Device Owner and maintenance alarm
broadcasts, which finish their `PendingResult` there; the install status goes to the updater thread), `eldershell-sweep`
(`UninstallSweepWork`), `eldershell-old-apps` (`OldAppPolicyCleanup`), `eldershell-device-values` (`DeviceValueWork`),
`eldershell-updater` (`UpdateWork`: every updater step, one at a time through `SerialWork`). `ScheduledRun.timer` has
two `eldershell-update-retry` threads, one per job, which wait for the updater thread. `eldershell-report`: a pool of
at most 3 daemon threads at minimum priority (`ReportWork`: the Telegram reports' checks, runs and blocking requests;
never shared with the updater), which end after 30 s idle; `telegram-watchdog`: one daemon thread that breaks off a
request past its deadline or cancelled, ending when idle. Short-lived:
`eldershell-settings`, `ElderShellReportCleanup`, `ElderShellNetworkStop`. Debug builds add `eldershell-debug` and
`eldershell-debug-update` for the adb hooks. Coroutines on `Dispatchers.IO` / `Default` serve the admin area, contacts,
call log, photos and the app buttons (`PackageManager` lookups and the `managed_apps` file; the home page's own app
button is looked up once on the main thread at the process's first start, so the first frame does not show it greyed
out); `CallQuietObserver` gets the audio mode on a Binder thread. Never on the main thread: reading or
writing the settings file, `PolicyApplier.enforce`, `status`, `sweepUninstallBlocks`, `releaseDeviceOwner`,
`startMaintenance`, `endMaintenance`, `endEscape`, the event archive and its clearing, and the blocking `UpdateWork` calls.

**Locks.** `PolicyApplier.lock` (process-wide) guards every change of the core policy, maintenance, the escape and the
release; `HomeActivity.onCreate` waits for it on the main thread (`enforceCore`), the crash handler at most 2 s.
`UpdateProbation.LOCK` guards the trial keys (0.3 s for the crash handler). `EventLog` has `ioLock` and `lock` (0.3 s on
the synchronous and crash path). Orders found in the code, outer first: `PolicyApplier.lock` → `DeviceSettingsStore`
lock → `EventLog` lock; `EventArchiver` lock → `EventLog.ioLock` → `EventLog` lock; `DeviceValueKeeper.passLock` →
`DeviceSettingsStore` lock → `EventLog` lock (a device values pass never takes `PolicyApplier.lock`);
`UpdateProbation.LOCK` → `EventLog` locks; `ForeignRestrictionCleaner` (under `PolicyApplier.lock`) → `EventLog` lock;
the lock of `ReportRunner` → `EventLog` locks (the log's snapshot is read under it); `ReportSchedule`'s jobs lock →
its state lock (a leaf; the main thread takes only that one).
The crash handler takes `UpdateProbation.LOCK` and `PolicyApplier.lock` one after the other, never both (see [Crash-loop escape](device-owner.md#crash-loop-escape)).
The release stops the device value writes first (`DeviceValueKeeper.stopWrites`: its write lock, at most 5 s, never
under `PolicyApplier.lock`), then waits for the clean-up and looks at every installed package for uninstall blocks,
both before it takes `PolicyApplier.lock`; it looks again under the lock only if an enforce blocked a package since
(`releaseWithSweepFirst`). Small monitors around their own
state, which take none of the locks above: `SerialWork`, `RunControl` (its `proceed` decides under it, then records the
install start and commits the session outside it, so a job stop never waits for that), `Coalescer`, `CallQuiet`, `CallQuietObserver`, the
stop monitor of `DeviceValueKeeper` (also taken under `PolicyApplier.lock`, by every enforce as Device Owner),
`ManagedAppsStore`, `FavouriteOrderStore`, `CacheReportFiles`, `PinChecker` and the PIN credentials,
`TelegramCredentialsStore`, `CheckQueue`, and the Compose
`Mutex` of the admin area and of `AppRoot`.

Nothing may throw out of `Application.onCreate`, a receiver, the guard service or a composable (`CONTRIBUTING.md`). This is
kept by hand: each step of `ElderShellApp` catches; a receiver catches `Throwable` itself or hands its work to
`ReceiverWork` or a `Coalescer`, which catch it and always finish the broadcast; the guard runs its steps in `safely`;
composables have no common wrapper, each catches its own system calls. `ReturnHomeSignals` holds volatile flags that
`HomeActivity`, the guard (`ReturnHomeAfterCall`) and `AdminBackend` share: every new way for ElderShell to start
another activity calls `ReturnHomeSignals.ownAction()` first, a new admin screen sets `isAdminArea` in `ui/Screen.kt`
(reported as `adminOpen`), and a file picker sets `pickerOpen`.

**Periodic work.**

| What | Needs | Scheduled / cancelled |
|---|---|---|
| Guard tick, 30 s (`VolumeGuardService`) | the guard running (sticky, direct-boot aware) | with the service |
| Maintenance alarm (`SystemMaintenanceAlarm`, `setWindow`, 1-minute window) | nothing | set by enforce while a window runs; cancelled by enforce without one and by the release |
| Update job 3701 (`UpdateScheduler`, hourly, flex 15 min, persisted) | an unmetered network while "Only over Wi-Fi" is on, else any; never before the first unlock | `UpdateWork.sync` (process start, settings loaded, settings change); cancelled without a repository or with the channel "Off"; kept while the settings cannot be read and after the release (without Device Owner each run stops before any request) |
| Escape-end job 3702 (`EscapeEndScheduler`, hourly, persisted) | no network; never before the first unlock | scheduled by every escape check that finds the escape on; cancelled by one that finds it off, the automatic end, "Turn restrictions back on" and the release (an escape mark left without Device Owner is forgotten by the next enforce, see [Crash-loop escape](device-owner.md#crash-loop-escape)) |
| Report job 3703 (`ReportSchedule`, `ReportJobService`, periodic 6 h, flex 1 h, persisted) | an unmetered network while "Only over Wi-Fi" is on, else any; never before the first unlock (not direct-boot aware) | by every report check or run with the switch on, only when none is pending or its definition or network differs; cancelled with 3704 when the switch is found off; left as it is while the settings cannot be read |
| Report job 3704 (one-shot, minimum latency, persisted, no deadline) | as 3703 | the urgent run a check or run asks for (due now: no delay; otherwise at least 30 s, `REPORT_MIN_DELAY_MILLIS`); cancelled when nothing is waiting and when the switch is found off |

If JobScheduler refuses a report job or throws while the switch is on, the running process tries again: a check is
asked for after 1, 5, 15 and 30 minutes (`REPORT_SCHEDULE_RETRY_MILLIS`), then every 30 minutes, until the jobs
are set up or the switch is off (the steps start again from 1 minute after that). Each retry is posted twice, as an
alarm (`AlarmManager`, in this process, which may be dropped) and on the main thread's handler; the first of the two
acts, the other does nothing. Before it asks for the check it arms the next step, so the retries go on also when that
check ends before it reaches the jobs. Recovery needs one of the two posts to be accepted and delivered (if both are
refused, only the next report check asks again); rare concurrent outcomes can also end the retries early.

Charging, screen, Device Owner and the night window are conditions of the run (`UpdateGate`), not of the job. A stop
(`onStopJob`) gives up only that job's run. The escape's automatic end needs no network and no update channel (job 3702,
process start, and the start of every run of job 3701), but it needs a higher version that the self-update installed:
while updates are off or cannot reach the repository, none comes and the escape stays until ended by hand. Call,
network, back-off and the alert limits are conditions of a report run (`ReportRunner`), not of its jobs; a report job
is given up and finished after 8 minutes (`REPORT_JOB_MAX_MILLIS`, a timer on the main thread's handler; a blocking
request of that run may take longer to end, and its result is ignored), and a report check is asked for at process
start, at the first unlock (`BOOT_COMPLETED`), after every settings change, after the bot token and chat ID are saved or
removed, after a test message that went through, and when an important event is recorded (never on the crash path).
Receivers: `BootReceiver` (locked boot, boot, own update), `AdminReceiver`, `MaintenanceAlarmReceiver`,
`UpdateStatusReceiver`.
