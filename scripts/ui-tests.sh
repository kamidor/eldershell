#!/usr/bin/env bash
# Runs the instrumented tests (connectedDebugAndroidTest) on the UI emulator, the AVD oma35 on emulator-5554, and
# always puts the emulator back afterwards, as CONTRIBUTING.md describes: the debug APK installed again, the five
# permissions granted, ElderShell the home app, the per-device settings and the app's language reset. The exit status
# is the test result (restoring is reported; if it fails after green tests the status is 3).
set -euo pipefail

readonly SERIAL="emulator-5554"
readonly AVD="oma35"
readonly PACKAGE="dev.eldershell.app"
readonly HOME_COMPONENT="$PACKAGE/.HomeActivity"
readonly DEBUG_RECEIVER="$PACKAGE/.policy.DebugPolicyReceiver"
readonly PERMISSIONS=(
  android.permission.READ_CONTACTS android.permission.CALL_PHONE
  android.permission.POST_NOTIFICATIONS android.permission.READ_PHONE_STATE android.permission.READ_CALL_LOG
)
# Limits in seconds: one adb call, an install, the Gradle run.
readonly ADB_TIMEOUT=60
readonly INSTALL_TIMEOUT=180
GRADLE_TIMEOUT=3000

usage() {
  cat <<'EOF'
Usage: scripts/ui-tests.sh [--timeout <seconds>] [-- -Pandroid.testInstrumentationRunnerArguments.class=<filter>]

Runs ./gradlew connectedDebugAndroidTest on emulator-5554, which must be the AVD oma35 (checked first; any other
device is never touched), and restores oma35 afterwards, also after a failure or Ctrl+C: reinstalls the debug APK,
grants READ_CONTACTS, CALL_PHONE, POST_NOTIFICATIONS, READ_PHONE_STATE and READ_CALL_LOG, makes ElderShell the home
app and resets the per-device settings and the app's language. Best run in the Nix shell:
  nix develop -c bash scripts/ui-tests.sh
  nix develop -c bash scripts/ui-tests.sh -- -Pandroid.testInstrumentationRunnerArguments.class=dev.eldershell.app.AppRootTest

  --timeout <s>   limit of the Gradle run (default: 3000)
  --              the only accepted argument after it is a class filter (class, class#method, comma separated);
                  other Gradle tasks and options, device selection included, are rejected
  -h, --help      this help

Start the emulator first (headless, see docs/testing.md, "Emulators") and run only one task against it at a time.
Exit status: that of the tests; 3 if they passed but the restore failed; 2 for a wrong call or a wrong device.
EOF
}

die() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 2
}

# adb against oma35 only, with a limit; stdin closed.
adb_dev() {
  timeout -k 5 "$ADB_TIMEOUT" adb -s "$SERIAL" "$@" </dev/null
}

# Shell command on the emulator, output without carriage returns.
dev() {
  adb_dev shell "$@" 2>&1 | tr -d '\r'
}

gradle_args=()
while [[ $# -gt 0 ]]; do
  case $1 in
    --timeout)
      [[ $# -ge 2 && $2 =~ ^[0-9]{1,6}$ ]] || die "--timeout needs a number of seconds."
      GRADLE_TIMEOUT=$2
      shift 2
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    --)
      shift
      gradle_args=("$@")
      for arg in "${gradle_args[@]}"; do
        [[ $arg =~ ^-Pandroid\.testInstrumentationRunnerArguments\.class=[A-Za-z0-9_.#,]+$ ]] ||
          die "Argument not allowed after --: $arg (only -Pandroid.testInstrumentationRunnerArguments.class=<filter>)."
      done
      break
      ;;
    *)
      usage >&2
      exit 2
      ;;
  esac
done

cd "$(dirname "$0")/.."
command -v adb >/dev/null 2>&1 || die "adb not found. Run it in the Nix shell: nix develop -c bash scripts/ui-tests.sh"

state=$(timeout 30 adb devices </dev/null | awk -F'\t' -v s="$SERIAL" '$1 == s { print $2; exit }')
[[ $state == device ]] || die "$SERIAL is not ready (state: ${state:-not attached}). Start the AVD $AVD first (docs/testing.md)."
name=$(adb_dev emu avd name 2>/dev/null | tr -d '\r') || name=""
name=${name%%$'\n'*}
[[ $name == "$AVD" ]] || die "$SERIAL is the AVD '${name:-unknown}', not $AVD. Nothing was touched."
[[ $(dev getprop sys.boot_completed) == 1 ]] || die "$SERIAL has not finished booting."

# Everything that puts oma35 back. Each step reports its own failure and the others still run.
restore_failed=0
restore_step() {
  local what=$1
  shift
  if ! "$@"; then
    printf 'RESTORE FAILED: %s\n' "$what" >&2
    restore_failed=1
  fi
}

reinstall() {
  local apk=app/build/outputs/apk/debug/app-debug.apk
  [[ -f $apk ]] || return 1
  local out
  out=$(adb_dev_install "$apk") || return 1
  [[ $out == *Success* ]]
}

adb_dev_install() {
  timeout -k 5 "$INSTALL_TIMEOUT" adb -s "$SERIAL" install -r -t "$1" </dev/null 2>&1 | tr -d '\r'
}

grant_permissions() {
  local permission ok=0
  for permission in "${PERMISSIONS[@]}"; do
    dev pm grant "$PACKAGE" "$permission" >/dev/null || ok=1
  done
  return "$ok"
}

set_home() {
  dev cmd package set-home-activity "$HOME_COMPONENT" >/dev/null
}

# The per-device settings back to their defaults through the debug hook (the same one acceptance.sh uses); the
# answer is the log line "settings_reset: ...".
reset_settings() {
  local since log
  since=$(dev date +%s.%N) || return 1
  dev am broadcast -n "$DEBUG_RECEIVER" -a settings_reset >/dev/null || return 1
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    log=$(dev logcat -d -v raw -T "$since" -s ElderShellPolicy:I) || log=""
    if grep -q '^settings_reset: stored=true ' <<<"$log"; then return 0; fi
    sleep 1
  done
  return 1
}

# The app's own language (Android's per-app locale) back to "follow the system".
reset_locale() {
  dev cmd locale set-app-locales "$PACKAGE" --user 0 --locales "" >/dev/null
}

restore() {
  local status=$?
  trap - EXIT INT TERM
  printf '\nRestoring %s ...\n' "$AVD"
  restore_step "debug APK not installed again" reinstall
  restore_step "permissions not granted" grant_permissions
  restore_step "home app not set" set_home
  restore_step "per-device settings not reset" reset_settings
  restore_step "app language not reset" reset_locale
  if [[ $restore_failed -eq 0 ]]; then
    printf '%s restored.\n' "$AVD"
  elif [[ $status -eq 0 ]]; then
    status=3
  fi
  exit "$status"
}
trap restore EXIT

# timeout puts Gradle in its own process group, so a terminal Ctrl+C does not reach it: run it in the background and
# stop it from the trap, then the EXIT trap restores the emulator.
gradle_pid=""
stop_gradle() {
  trap - INT TERM
  if [[ -n $gradle_pid ]]; then
    kill -TERM "$gradle_pid" 2>/dev/null || true
    for _ in $(seq 1 30); do
      kill -0 "$gradle_pid" 2>/dev/null || break
      sleep 1
    done
    kill -KILL "$gradle_pid" 2>/dev/null || true
  fi
  exit 130
}
trap stop_gradle INT TERM
timeout -k 30 "$GRADLE_TIMEOUT" env ANDROID_SERIAL="$SERIAL" ./gradlew connectedDebugAndroidTest "${gradle_args[@]}" &
gradle_pid=$!
wait "$gradle_pid"
