# Project rules for ElderShell

ElderShell is the home screen (launcher) and Device Owner of an Android phone used by an elderly, non-technical
person. Kotlin, Jetpack Compose, one Gradle module `app`, package `dev.eldershell.app`. Start with `README.md` and
`docs/`: they describe what the app does, why, and how it is tested.

The app runs on a phone that the person who looks after it cannot easily reach. Be conservative: small, tested
changes. A failure must degrade to "feature off", never to a crash: three crashes within two minutes trigger the
crash-loop escape, which lifts all restrictions. Nothing may throw out of `Application.onCreate`, a receiver, the
volume guard service or a composable.

## Commands

Everything runs in the Nix shell, from the repository root. There is no Android Studio setup.

```sh
nix develop -c ./gradlew assembleDebug                  # debug APK: app/build/outputs/apk/debug/app-debug.apk
nix develop -c ./gradlew testDebugUnitTest              # JVM unit tests
nix develop -c ./gradlew check                          # acceptance command: unit tests, lint, ktlint, scripts
nix develop -c ./gradlew ktlintFormat                   # fix the Kotlin formatting where ktlint can
nix develop -c ./gradlew compileDebugAndroidTestKotlin  # compile the instrumented tests without a device
nix develop -c bash scripts/ui-tests.sh                 # instrumented tests on oma35, restores the emulator afterwards
nix develop -c bash scripts/acceptance.sh --serial emulator-5556 --apk app/build/outputs/apk/debug/app-debug.apk
nix develop -c ./gradlew checkScripts                   # bash -n and shellcheck on scripts/*.sh and scripts/hooks/*
```

- `./gradlew check` must pass for every change (docs/development.md, "Code checks"). It runs Android Lint (debug and release,
  every finding an error), ktlint (rules in `.editorconfig`), the Kotlin compiler with warnings as errors, shellcheck
  and the JVM unit tests, but no device test. Fix findings instead of suppressing them; a check is switched off only
  in `app/lint.xml` or `.editorconfig` with a written reason, a single suppression (`@Suppress`, `@SuppressLint`,
  `tools:ignore`) carries a comment why. Crash-safety code (`catch (t: Throwable)` around receivers, the service and
  handlers) stays as it is.
- Pre-commit hook: `git config core.hooksPath scripts/hooks` activates `scripts/hooks/pre-commit` (ktlint, `bash -n`
  and shellcheck on the staged files only; it never changes files).
- Run only one Gradle build at a time on a machine (parallel builds share the Gradle daemon and the build
  directory); serialise them, for example with `flock` on a lock file.
- `connectedDebugAndroidTest` installs the app and changes app state on the device. `scripts/ui-tests.sh` runs it
  on oma35 and restores the emulator by itself (it refuses any other device). Without the script, afterwards restore
  the test emulator: install the debug APK again (`adb -s <serial> install -r -t ...`), grant `READ_CONTACTS`, `CALL_PHONE`,
  `POST_NOTIFICATIONS`, `READ_PHONE_STATE` and `READ_CALL_LOG` with `pm grant`, set the home app with
  `cmd package set-home-activity dev.eldershell.app/.HomeActivity`, and reset the per-device settings and the app
  locale.
- The acceptance script (`scripts/acceptance.sh`) provisions the debug APK as Device Owner on a throwaway emulator,
  runs every Device Owner check and removes the owner again at the end. All checks must pass before a change that
  touches the policy, the guard, the call path or the settings is merged.

## Language

- Code, comments, commit messages, `README.md`, `docs/` and this file: English. Comments describe the code as it is,
  not its history.
- UI strings live in `strings.xml` only: English is the default (`app/src/main/res/values/`), German the translation
  (`values-de/`). Both files always have the same keys.
- Behind the scenes (code, logs, the event log's detail messages, debug hooks, technical docs) use the technical term
  (Device Owner, maintenance mode, stable/beta). User-facing text may use plain words; keep one term per concept.

## Structure and design rules

- Pure logic goes into plain Kotlin with JVM unit tests (fakes, no Android classes); Android wiring stays thin and
  gets an instrumented test where that is feasible.
- Tunables are in `Config.kt`. A value that can differ per phone is a per-device setting (`settings/`). Every new
  exportable setting raises `SettingsCodec.SCHEMA_VERSION`; `SettingsCodecTest.keySetPerSchemaVersion` enforces it,
  and older schema files must still be readable.
- Screens the elderly person sees must not change in look or layout unless the task says so explicitly: nothing
  moves, grows or is added.
- No new dependencies without an explicit decision.

## Devices and safety

- Never run anything against a real phone (adb, Gradle device tasks, scripts) without the owner's explicit
  permission for that phone and that action. Always pass the serial (`adb -s <serial>`, `ANDROID_SERIAL=<serial>`);
  never run adb or a device task without it while a real phone may be connected.
- Never place, answer or end a real call, and never dial a number with adb or a script, on any device. On the
  emulator, calls are only simulated through the emulator console (`adb -s emulator-5556 emu gsm call <number>`,
  `gsm accept`, `gsm cancel`). Emergency numbers are never dialled, not even on the emulator.
- Emulator roles (see docs/testing.md, "Emulators"):
  - `oma35` on port 5554 (`emulator-5554`): UI and instrumented tests. It must never become Device Owner.
  - `spike35` on port 5556 (`emulator-5556`): Device Owner and acceptance tests. Remove the Device Owner afterwards.
- Start an emulator only headless and on its fixed port, and only if enough memory is free (both together need
  about 8 GB): `nix develop -c emulator -avd <avd> -port <port> -no-window -gpu host -no-snapshot-save
  -no-boot-anim`. Never start a second instance of the same AVD. Check `adb -s <serial> emu avd name` before device
  commands; stop it with `adb -s <serial> emu kill`. Run only one test or task against an emulator at a time.

## Review and commits

- Every finished change is reviewed by someone other than its author before it is merged; findings are fixed or
  answered in writing.
- Before each commit: `nix develop -c ./gradlew check` passes (build, lint, ktlint and all unit tests); for
  device-related changes also the instrumented tests and the acceptance script.
- One commit per task, with a plain English message (title plus a short body).
- Commit messages, pull requests, comments and code carry no tool attribution: no co-author or session trailers
  for a tool, no "generated with" lines. A human co-author is credited as usual.
- No secrets, keys, keystores, passwords, PINs, serial numbers, phone numbers or other personal data in the
  repository. The one exception is the public build PIN of the project's releases in `docs/`. Signing material
  stays outside it (see `.gitignore`). Private notes belong in a file that is excluded locally
  (`.git/info/exclude`) and never committed.
