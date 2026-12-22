#!/usr/bin/env bash
# Acceptance test of the Device Owner behaviour on a throwaway emulator. Provisions the debug APK with
# scripts/provision.sh, checks the policy, the volume guard, reboot, update, maintenance, the crash-loop escape, the
# markers, the home screen after a call, the self-update from a local test server and the release, and removes the
# Device Owner again on exit. It only runs against an emulator, and it never places or dials a call (checks 11 and 11d
# only simulate incoming calls with the emulator console; 11d also answers and ends them there).
set -euo pipefail

readonly PACKAGE="dev.eldershell.app"
readonly ADMIN_COMPONENT="$PACKAGE/.policy.AdminReceiver"
readonly HOME_COMPONENT="$PACKAGE/.HomeActivity"
# The same activity as it appears in window dumps (full class name).
readonly HOME_WINDOW="$PACKAGE/$PACKAGE.HomeActivity"
readonly DEBUG_RECEIVER="$PACKAGE/.policy.DebugPolicyReceiver"
readonly GUARD_SERVICE="$PACKAGE/.guard.VolumeGuardService"
readonly UPDATE_RECEIVER="$PACKAGE/.update.DebugUpdateReceiver"
# Host port of the self-update test server (checks 12a, 12m and 12b), the same on the emulator through adb reverse.
readonly UPDATE_PORT=8765
readonly REPORT_RECEIVER="$PACKAGE/.report.DebugReportReceiver"
# Check 12r: host port of the Telegram test server (the same on the emulator through adb reverse) and the test
# credentials it expects. Made-up values of the checked format; check 12r asserts that neither appears in logcat, the
# event log or the settings export.
readonly REPORT_PORT=8766
readonly REPORT_TOKEN="8642097531:AAElderShellAcceptanceOnly_notAToken42"
readonly REPORT_CHAT="-1003141592653589"
readonly LISTENER_COMPONENT="$PACKAGE/$PACKAGE.markers.SignalNotificationListener"
# Keep in sync with Restrictions.USER_RESTRICTIONS and Restrictions.selfGrantedPermissions (API 35, markers on).
readonly RESTRICTIONS=(
  no_airplane_mode no_config_mobile_networks no_config_wifi no_change_wifi_state
  no_factory_reset no_safe_boot no_add_user no_config_locale
)
readonly PERMISSIONS=(
  android.permission.READ_CONTACTS android.permission.CALL_PHONE
  android.permission.POST_NOTIFICATIONS android.permission.READ_PHONE_STATE android.permission.READ_CALL_LOG
)
# AVD that must never get a Device Owner (docs/testing.md, "Emulators").
readonly PROTECTED_AVD="oma35"
# Test contact for check 11 (its number also calls in check 11d); the tag in raw_contacts.sync1 finds it again for the cleanup.
readonly CONTACT_TAG="eldershell-acceptance"
readonly CONTACT_NAME="Acceptance Test"
readonly CALLER_NUMBER="+4915500000099"
# The app hides no app and denies no other app's notifications. Checks 7b and 12 stage on this preinstalled package
# (on the google_apis image, in no list of the app) what an earlier version did: notifications denied, app hidden,
# both recorded. The one-way clean-up (in the background and in the release) must undo it.
readonly CLEANUP_TEST_PACKAGE="com.android.chrome"
# Packages an earlier version hid or denied that are on the google_apis image: nothing may hide them or deny their
# notifications any more.
readonly FORMER_POLICY_PACKAGES=(com.google.android.apps.youtube.music com.google.android.youtube com.google.android.apps.photos)
# Check 11b: a restriction set to "not managed" with the per-device settings, and a package whose uninstall is blocked
# by a setting for a moment (installed on the google_apis image).
readonly SETTINGS_RESTRICTION="no_add_user"
readonly SETTINGS_UNINSTALL_PACKAGE="com.google.android.apps.docs"
# Check 11f: two preinstalled apps (google_apis image, in no other list of the script) put on the home page in turn
# instead of Signal, which is not installed there.
readonly HOME_APP_A="com.google.android.apps.messaging"
readonly HOME_APP_B="com.google.android.calendar"
# STREAM_RING and STREAM_NOTIFICATION.
readonly STREAM_RING=2
readonly STREAM_NOTIFICATION=5
# The guard corrects reactively, but after 5 corrections in 30 s only its 30-second tick does; the tick also ends an
# expired maintenance window. Waits that depend on the guard therefore allow more than one tick.
readonly GUARD_TIMEOUT=45

# The checks in the order they run. The first two are the setup (the Device Owner is set); the rest need the owner.
# A check's id is its function name without "check_" (--list, --only).
readonly SETUP_CHECKS=(check_owner_while_running check_provision)
readonly CHECKS=(
  check_policy_status check_home check_restrictions_effective check_volume_guard check_reboot check_update
  check_old_app_policies check_maintenance check_reboot_in_maintenance check_crash_escape check_markers
  check_settings check_home_app check_settings_transfer check_return_home check_device_values
  check_update_wrong_key check_update_waits_for_wifi check_update_self check_reports check_release
)

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO_ROOT=$(cd "$SCRIPT_DIR/.." && pwd)

usage() {
  cat <<'EOF'
Usage: scripts/acceptance.sh [--serial emulator-5556] [--apk <debug-apk>] [--update-apk <apk>] [--keep]
                             [--only <check-id>[,<check-id>...]] [--time-limit <seconds>]
       scripts/acceptance.sh --list

Acceptance test of the Device Owner features on a throwaway emulator. Best run in the Nix shell:
  nix develop -c scripts/acceptance.sh

  --serial <s>   emulator (default: emulator-5556). Only emulators are accepted, never a phone.
  --apk <path>   testOnly debug APK (default: app/build/outputs/apk/debug/app-debug.apk)
  --update-apk <path>
                 debug APK with a higher versionCode and not testOnly, for the self-update checks 12a/12b
                 (default: built here with -Peldershell.versionCode=<N+1> -Peldershell.debugTestOnly=false;
                 no other Gradle build may run meanwhile)
  --keep         do not remove the Device Owner at the end (to look around)
  --list         print the ids of the checks and exit (no device is touched)
  --only <id>    run only this check (repeat the option or separate ids with commas for several): the setup
                 (checks 1a and 1, which set the Device Owner), the selected checks and the teardown, which still
                 removes the Device Owner. A check may rely on state an earlier check leaves; it can fail alone.
  --time-limit <seconds>
                 limit of the whole run (default: 5400, 0: none). Then the script cleans up and exits with 124.
                 Every single adb call has a limit of its own (60 s, an install 180 s).
  -h, --help     this help

The script never calls anyone and never dials a number. Checks 11 and 11d only simulate incoming calls
through the emulator console (11d also answers and ends them there).
EOF
}

die() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 1
}

info() {
  printf '%s\n' "$*"
}

SERIAL="emulator-5556"
APK="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
KEEP=0
WORK_DIR=""
PASSED=0
FAILED=0
SKIPPED=0
FAILED_NAMES=()
# Cleanup bookkeeping: what the trap has to undo.
CALL_STARTED=0
# Check 11d turns on the swipe lock screen for one call (no credential); the cleanup turns it off again.
LOCK_ENABLED=0
CONTACT_CREATED=0
HIDE_DIALOGS_SAVED=""
# 1 while the staged earlier-version state of CLEANUP_TEST_PACKAGE may be in place (checks 7b, 12).
CLEANUP_STAGED=0
CHECKS_STARTED=0
HANDOVER_PID=""
# Checks 12a, 12m and 12b: the test server, adb reverse, the update seam, and the APK to go back to (N).
UPDATE_SERVER_PID=""
UPDATE_REVERSED=0
UPDATE_TOUCHED=0
RESTORE_APK=""
UPDATE_APK=""
# Set while the N+1 build has replaced the default debug APK: the cleanup puts the original back (also on a signal).
DEFAULT_APK_SWAPPED=0
DEFAULT_APK=""
# Check 12m marks the emulator's saved Wi-Fi network (WIFI_ID) as metered; the cleanup puts its earlier metered
# override (WIFI_METERED_BEFORE: undefined, true or false) back while METERED_TOUCHED is 1.
WIFI_ID=""
WIFI_METERED_BEFORE=""
METERED_TOUCHED=0
# Check 12r: the Telegram test server, adb reverse, and whether the report hooks changed anything (the cleanup then
# runs report_reset: switch off, no jobs, no credentials, no test base URL, no report state).
REPORT_SERVER_PID=""
REPORT_REVERSED=0
REPORT_TOUCHED=0
# Check 12r streams logcat into a private file from before the first credential operation (searched for the test
# credentials, never printed); the cleanup stops the capture and removes the file.
REPORT_LOGCAT_PID=""
REPORT_LOGCAT_FILE=""
# Check 11e saves the emulator's five device values before the first check (DEVICE_VALUES_BEFORE, see
# DEVICE_VALUE_KEYS); the cleanup puts them back once the Device Owner is gone while DEVICE_VALUES_SAVED is 1.
DEVICE_VALUES_BEFORE=()
DEVICE_VALUES_SAVED=0
# The two grants as found before the first check (1: granted or allowed); the cleanup takes back what the run gave.
SECURE_GRANT_BEFORE=0
SETTINGS_OP_BEFORE=0
# The N+1 Gradle build, in its own process group (no daemon): the cleanup stops all of it before it restores the APK.
BUILD_PID=""
BUILD_PIDS=()
# The start time of each of BUILD_PIDS (see proc_start), so a PID reused by another process is never signalled.
BUILD_STARTS=()
# The start time of BUILD_PID itself, taken together with it (exec keeps it, from the subshell to Gradle).
BUILD_START=""

# Limits in seconds. Every adb call has its own limit, so a hanging adb never blocks the run: ADB_TIMEOUT, which a call
# that legitimately takes longer sets for itself (ADB_TIMEOUT=$ADB_INSTALL_TIMEOUT adb_dev install ...). The whole run
# has TIME_LIMIT (--time-limit): then it stops, cleans up and exits with 124.
ADB_TIMEOUT=60
readonly ADB_INSTALL_TIMEOUT=180
TIME_LIMIT=5400
WATCHDOG_PID=""

# adb against the chosen emulator only. stdin closed so adb never eats the script's input. Exit status 124: the limit.
adb_dev() {
  timeout -k 5 "$ADB_TIMEOUT" adb -s "$SERIAL" "$@" </dev/null
}

# Shell command on the emulator; output without carriage returns, stderr included. Returns adb's exit status.
dev() {
  adb_dev shell "$@" 2>&1 | tr -d '\r'
}

record() {
  local status=$1 name=$2 detail=$3
  # Padded by characters, not bytes (in case a name contains non-ASCII characters).
  local pad=$((36 - ${#name}))
  [[ $pad -gt 0 ]] || pad=1
  printf '%-4s  %s%*s %s\n' "$status" "$name" "$pad" '' "$detail"
  case $status in
    PASS) PASSED=$((PASSED + 1)) ;;
    FAIL)
      FAILED=$((FAILED + 1))
      FAILED_NAMES+=("$name")
      ;;
    SKIP) SKIPPED=$((SKIPPED + 1)) ;;
  esac
}

# Runs "$@" every $2 seconds until it succeeds or $1 seconds have passed. Returns its last status.
poll() {
  local timeout=$1 interval=$2
  shift 2
  local deadline=$((SECONDS + timeout))
  while true; do
    if "$@"; then
      return 0
    fi
    if [[ $SECONDS -ge $deadline ]]; then
      return 1
    fi
    sleep "$interval"
  done
}

# Succeeds if "$@" holds at every check (once per second) for $1 seconds; for "nothing happens" assertions.
holds_for() {
  local duration=$1
  shift
  local end=$((SECONDS + duration))
  while [[ $SECONDS -lt $end ]]; do
    "$@" || return 1
    sleep 1
  done
  "$@"
}

# Device time as "<epoch seconds>.<millis>", the format `logcat -T` accepts.
device_time() {
  local t
  t=$(dev date +%s.%N) || return 1
  if [[ $t =~ ^([0-9]+\.[0-9]{3}) ]]; then
    printf '%s\n' "${BASH_REMATCH[1]}"
  elif [[ $t =~ ^([0-9]+) ]]; then
    printf '%s.000\n' "$((BASH_REMATCH[1] - 1))"
  else
    return 1
  fi
}

# ---------------------------------------------------------------------------------------------------------------
# Queries

# Prints ours, none, other or unknown for `dpm list-owners` (fixed-string matching, as in provision.sh).
owner_state() {
  local owners
  owners=$(dev 'dpm list-owners; echo "exit=$?"') || {
    echo unknown
    return 0
  }
  awk -v want="admin=$ADMIN_COMPONENT," '
    { last = $0 }
    /^[[:space:]]*(no owners)?[[:space:]]*$/ || $0 == "exit=0" { next }
    index($0, "admin=") {
      if (index($0, "ProfileOwner")) { other++ }
      else if (index($0, want) && index($0, "DeviceOwner")) { ours++ }
      else { other++ }
      next
    }
    { unread++ }
    END {
      if (last != "exit=0") print "unknown"
      else if (other > 0) print "other"
      else if (ours > 0) print "ours"
      else if (!unread) print "none"
      else print "unknown"
    }
  ' <<<"$owners"
}

is_owner() {
  [[ $(owner_state) == ours ]]
}

# Like owner_state, but asks again for up to 30 seconds while the answer is unknown (a timed-out query).
owner_state_settled() {
  local state deadline=$((SECONDS + 30))
  while :; do
    state=$(owner_state)
    if [[ $state != unknown || $SECONDS -ge $deadline ]]; then break; fi
    sleep 2
  done
  printf '%s\n' "$state"
}

# User restrictions in force for user 0 as the system sees them ("Effective restrictions" of `dumpsys user`).
effective_restrictions() {
  local out
  out=$(dev dumpsys user) || return 1
  awk '
    /^[[:space:]]*Effective restrictions:/ { on = 1; next }
    on && /^[[:space:]]+[a-z_]+[[:space:]]*$/ { print $1; next }
    on { exit }
  ' <<<"$out"
}

# Prints the configured restrictions that are not in force (one per line); empty when all are.
missing_restrictions() {
  local active key
  active=$(effective_restrictions) || active=""
  for key in "${RESTRICTIONS[@]}"; do
    grep -qxF "$key" <<<"$active" || printf '%s\n' "$key"
  done
}

# Prints the configured restrictions that are still in force; empty when all are lifted.
present_restrictions() {
  local active key
  active=$(effective_restrictions) || active=""
  for key in "${RESTRICTIONS[@]}"; do
    if grep -qxF "$key" <<<"$active"; then printf '%s\n' "$key"; fi
  done
}

restrictions_all_active() {
  [[ -z $(missing_restrictions) ]]
}

restrictions_all_lifted() {
  [[ -z $(present_restrictions) ]]
}

# Short list for details, e.g. "no_add_user,no_safe_boot".
joined() {
  paste -sd, - <<<"$1"
}

resolved_home() {
  dev cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n 1
}

home_is_ours() {
  [[ $(resolved_home) == "$HOME_COMPONENT" ]]
}

home_is_not_ours() {
  local home
  home=$(resolved_home) || return 1
  [[ -n $home && $home != "$HOME_COMPONENT" ]]
}

# Component of the focused window, e.g. dev.eldershell.app/dev.eldershell.app.HomeActivity; empty for dialogs.
focused_window() {
  dev dumpsys window | sed -n 's/.*mCurrentFocus=Window{[^ ]* u[0-9]* \([^ }]*\)}.*/\1/p' | head -n 1
}

home_in_front() {
  [[ $(focused_window) == "$HOME_WINDOW" ]]
}

settings_in_front() {
  [[ $(focused_window) == com.android.settings/* ]]
}

guard_running() {
  local out
  out=$(dev dumpsys activity services "$GUARD_SERVICE") || return 1
  [[ $out == *"isForeground=true"* ]]
}

app_pid() {
  dev pidof "$PACKAGE" || true
}

# "granted=true" with POLICY_FIXED (granted by the Device Owner) for each permission; prints the ones that are not.
permissions_not_fixed() {
  local out perm line
  out=$(dev dumpsys package "$PACKAGE") || out=""
  for perm in "${PERMISSIONS[@]}"; do
    line=$(grep -F "$perm: granted=" <<<"$out" | tail -n 1)
    if [[ $line != *"granted=true"* || $line != *POLICY_FIXED* ]]; then
      printf '%s\n' "${perm#android.permission.}"
    fi
  done
}

listener_enabled() {
  local entry entries=()
  IFS=':' read -r -a entries <<<"$(dev settings get secure enabled_notification_listeners)"
  for entry in "${entries[@]}"; do
    if [[ $entry == "$LISTENER_COMPONENT" || $entry == "$PACKAGE/.markers.SignalNotificationListener" ]]; then
      return 0
    fi
  done
  return 1
}

# "<index> <max>" of a stream.
stream_volume() {
  dev cmd media_session volume --stream "$1" --get | sed -n 's/.*volume is \([0-9]*\) in range \[0\.\.\([0-9]*\)\].*/\1 \2/p'
}

ringer_mode() {
  dev dumpsys audio | sed -n 's/^- mode (external) = \([A-Z]*\).*/\1/p' | head -n 1
}

wifi_on() {
  [[ $(dev cmd wifi status | head -n 1) == "Wifi is enabled" ]]
}

airplane_off() {
  [[ $(dev settings get global airplane_mode_on) == 0 ]]
}

call_state() {
  dev dumpsys telephony.registry | sed -n 's/^[[:space:]]*mCallState=\([0-9]*\).*/\1/p' | head -n 1
}

boot_completed() {
  [[ $(dev getprop sys.boot_completed 2>/dev/null) == 1 ]]
}

# ---------------------------------------------------------------------------------------------------------------
# Debug hook (DebugPolicyReceiver, debug builds only)

HOOK_OUT=""
HOOK_SINCE=""
HOOK_UNTIL=""

# Sends a debug-receiver action and waits until a log line (tags ElderShellPolicy/ElderShellGuard, newer than the
# broadcast) matches the ERE $2. The lines are left in HOOK_OUT without the "--------- beginning of" headers.
hook() {
  local action=$1
  HOOK_UNTIL=$2
  shift 2
  HOOK_OUT=""
  HOOK_SINCE=$(device_time) || return 1
  dev am broadcast -n "$DEBUG_RECEIVER" -a "$action" "$@" >/dev/null || return 1
  poll 10 1 hook_read
}

hook_read() {
  HOOK_OUT=$(dev logcat -d -v raw -T "$HOOK_SINCE" -s ElderShellPolicy:I ElderShellGuard:I | grep -v '^--------- ' || true)
  grep -Eq "$HOOK_UNTIL" <<<"$HOOK_OUT"
}

# Policy status as "<id> <STATE>" lines in HOOK_OUT (plus the header "status: deviceOwner=... escaped=..."). The hook
# reads DevicePolicyManager itself; the system-side queries above are the primary source, this is the cross-check
# and the only shell-reachable source for the uninstall block.
hook_status() {
  hook status '^status: crash_escape '
}

# State of one status item from the last hook output for action $1, e.g. ACTIVE.
hook_item() {
  awk -v a="$1:" -v id="$2" '$1 == a && $2 == id { s = $3 } END { print s }' <<<"$HOOK_OUT"
}

hook_header() {
  grep -E "^$1: deviceOwner=" <<<"$HOOK_OUT" | tail -n 1
}

# POST_NOTIFICATIONS denied and fixed by the Device Owner (dumpsys package, independent of the app). The flag stays
# after the owner is gone, so it has to be lifted before.
notifications_policy_denied() {
  dev dumpsys package "$1" | grep -F 'android.permission.POST_NOTIFICATIONS: granted=false' | grep -q 'POLICY_FIXED'
}

# Hidden for user 0 (dumpsys package, independent of the app).
package_hidden() {
  dev dumpsys package "$1" | grep -E '^ +User 0:' | grep -q ' hidden=true'
}

package_installed() {
  [[ -n $(dev pm path "$1" 2>/dev/null) ]]
}

# The test package and the former policy packages that are hidden or whose notifications the Device Owner denies;
# prints them, returns 1 if any.
app_policies_left() {
  local pkg left=()
  for pkg in "$CLEANUP_TEST_PACKAGE" "${FORMER_POLICY_PACKAGES[@]}"; do
    notifications_policy_denied "$pkg" && left+=("denied:$pkg")
    package_hidden "$pkg" && left+=("hidden:$pkg")
  done
  if [[ ${#left[@]} -gt 0 ]]; then
    printf '%s\n' "$(joined "$(printf '%s\n' "${left[@]}")")"
    return 1
  fi
}

app_policies_untouched() {
  app_policies_left >/dev/null
}

# The last line of the clean-up hook $1 (old_app_policies_stage or old_app_policies_cleanup).
old_policy_line() {
  grep -E "^$1: " <<<"$HOOK_OUT" | tail -n 1
}

# Stages what an earlier version did to $CLEANUP_TEST_PACKAGE (debug hook, as Device Owner). True if the app and
# dumpsys both see it in place.
stage_old_app_policies() {
  CLEANUP_STAGED=1
  hook old_app_policies_stage '^old_app_policies_stage: ' --es package "$CLEANUP_TEST_PACKAGE" || return 1
  [[ $(old_policy_line old_app_policies_stage) == *" hidden=true denied=true recorded=true" ]] &&
    notifications_policy_denied "$CLEANUP_TEST_PACKAGE" && package_hidden "$CLEANUP_TEST_PACKAGE"
}

# Runs the clean-up through the app (as Device Owner). True if it reports nothing left.
clean_up_old_app_policies() {
  hook old_app_policies_cleanup '^old_app_policies_cleanup: ' --es package "$CLEANUP_TEST_PACKAGE" || return 1
  local want="complete=true package=$CLEANUP_TEST_PACKAGE hidden=false denied=false records=false"
  [[ $(old_policy_line old_app_policies_cleanup) == *"$want" ]] || return 1
  CLEANUP_STAGED=0
}

# ---------------------------------------------------------------------------------------------------------------
# Device handling

BOOT_COUNT_BEFORE=0

boot_count_above() {
  local now
  now=$(dev settings get global boot_count 2>/dev/null) || return 1
  [[ $now =~ ^[0-9]+$ && $now -gt $BOOT_COUNT_BEFORE ]] && boot_completed
}

# The emulator has no secure lock screen: wake it and dismiss the keyguard. Succeeds once ElderShell is in front.
unlock_once() {
  dev input keyevent KEYCODE_WAKEUP >/dev/null || true
  dev wm dismiss-keyguard >/dev/null || true
  home_in_front
}

reboot_device() {
  local before
  before=$(dev settings get global boot_count) || return 1
  [[ $before =~ ^[0-9]+$ ]] || return 1
  BOOT_COUNT_BEFORE=$before
  adb_dev reboot >/dev/null 2>&1 || return 1
  poll 240 3 boot_count_above || return 1
  poll 60 3 unlock_once
}

# Leaves Settings in front, then presses HOME. Returns 0 if HOME then shows ElderShell.
cycle_home() {
  dev am start -W -a android.settings.SETTINGS >/dev/null || return 1
  poll 10 1 settings_in_front || return 1
  dev input keyevent KEYCODE_HOME >/dev/null || return 1
  poll 10 1 home_in_front
}

# Everything that must survive a reboot or update. Prints the problems; returns 1 if there are any.
enforced_problems() {
  local problems=() missing
  is_owner || problems+=("no Device Owner")
  missing=$(missing_restrictions)
  [[ -z $missing ]] || problems+=("restrictions missing: $(joined "$missing")")
  home_is_ours || problems+=("HOME is $(resolved_home)")
  guard_running || problems+=("volume guard not running")
  if [[ ${#problems[@]} -gt 0 ]]; then
    local IFS=';'
    printf '%s\n' "${problems[*]}"
    return 1
  fi
}

enforced() {
  enforced_problems >/dev/null
}

contact_cleanup() {
  dev content delete --uri "'content://com.android.contacts/raw_contacts?caller_is_syncadapter=true'" \
    --where "\"sync1='$CONTACT_TAG'\"" >/dev/null || true
  dev content delete --uri content://call_log/calls --where "\"number='$CALLER_NUMBER'\"" >/dev/null || true
}

restore_hide_dialogs() {
  [[ -n $HIDE_DIALOGS_SAVED ]] || return 0
  if [[ $HIDE_DIALOGS_SAVED == null ]]; then
    dev settings delete global hide_error_dialogs >/dev/null || true
  else
    dev settings put global hide_error_dialogs "$HIDE_DIALOGS_SAVED" >/dev/null || true
  fi
  HIDE_DIALOGS_SAVED=""
}

# Runs on every exit. Each step tolerates failure; the Device Owner goes last (unless --keep).
# Back to N after the self-update (12b) if another version is installed; fails if that does not work.
restore_n() {
  [[ -n $RESTORE_APK && -f $RESTORE_APK && -n $N_CODE ]] || return 0
  ! installed_is "$N_CODE" || return 0
  if ADB_TIMEOUT=$ADB_INSTALL_TIMEOUT adb_dev install -r -d -t "$RESTORE_APK" 2>&1 | grep -q Success; then
    info "Version $N_CODE installed again."
  else
    info "WARNING: version $N_CODE could not be installed again (installed: $(installed_code))"
    return 1
  fi
}

not_owner() {
  ! is_owner
}

# Waits up to 90 seconds until the installed versionCode stays the same for 10 seconds.
installed_version_settles() {
  local last current same=0 end=$((SECONDS + 90))
  last=$(installed_code)
  while [[ $SECONDS -lt $end ]]; do
    sleep 2
    current=$(installed_code)
    if [[ -n $current && $current == "$last" ]]; then
      same=$((same + 2))
      [[ $same -lt 10 ]] || return 0
    else
      same=0
      last=$current
    fi
  done
  return 1
}

# Stops the N+1 build with everything it started, then waits until all of it is gone: its process group and every
# descendant (Gradle's single-use daemon of --no-daemon runs in a session of its own). Every process is recorded with
# its start time and signalled only while it is still that process, the build's own PID and group included: once it
# exited, its PID may belong to someone else. Before the build's subshell reached "exec setsid" it has no group of its
# own yet and is signalled alone. It never waits for a build that still runs: the wait only reaps one that is gone.
stop_build() {
  [[ -n $BUILD_PID ]] || return 0
  [[ -n $BUILD_START ]] || BUILD_START=$(proc_start "$BUILD_PID")
  BUILD_PIDS=("$BUILD_PID")
  BUILD_STARTS=("$BUILD_START")
  record_build
  signal_build TERM
  if ! poll 30 1 build_gone; then
    # Started meanwhile (a fork after the list was taken): added before the hard stop.
    record_build
    signal_build KILL
    poll 10 1 build_gone || info "      (the N+1 build did not stop completely)"
  fi
  if ! same_process 0; then wait "$BUILD_PID" 2>/dev/null || true; fi
  BUILD_PID=""
  BUILD_START=""
}

# Adds the members of the build's group and every descendant of the build, while the build is still itself.
record_build() {
  local pid
  same_process 0 || return 0
  while IFS= read -r pid; do
    [[ -n $pid && $pid != "$BUILD_PID" ]] || continue
    [[ " ${BUILD_PIDS[*]} " == *" $pid "* ]] && continue
    BUILD_PIDS+=("$pid")
    BUILD_STARTS+=("$(proc_start "$pid")")
  done < <(
    pgrep -g "$BUILD_PID" || true
    descendants "$BUILD_PID"
  )
}

# Sends signal $1 to the build (its group, or before setsid itself alone) and to every recorded process that is still
# the same process.
signal_build() {
  local i
  if same_process 0; then
    kill "-$1" -- "-$BUILD_PID" 2>/dev/null || kill "-$1" -- "$BUILD_PID" 2>/dev/null || true
  fi
  for i in "${!BUILD_PIDS[@]}"; do
    [[ $i -gt 0 ]] || continue
    if same_process "$i"; then kill "-$1" -- "${BUILD_PIDS[$i]}" 2>/dev/null || true; fi
  done
}

# Whether BUILD_PIDS[$1] still runs as the process recorded: same start time and not a zombie, both read from one
# /proc/<pid>/stat (an exited, reaped or reused PID is not).
same_process() {
  local stat fields
  [[ -n ${BUILD_STARTS[$1]} ]] || return 1
  stat=$(cat "/proc/${BUILD_PIDS[$1]}/stat" 2>/dev/null) || return 1
  read -r -a fields <<<"${stat##*) }"
  [[ ${fields[0]} != Z && ${fields[19]:-} == "${BUILD_STARTS[$1]}" ]]
}

# The start time of process $1 in clock ticks since boot (field 22 of /proc/<pid>/stat); empty if it is gone.
proc_start() {
  local stat fields
  stat=$(cat "/proc/$1/stat" 2>/dev/null) || return 0
  # The command name (field 2) may contain spaces: count the fields after its closing parenthesis.
  read -r -a fields <<<"${stat##*) }"
  echo "${fields[19]:-}"
}

# Every process below $1, depth first. A process without children is no error (pgrep exits 1 for it).
descendants() {
  local child
  while IFS= read -r child; do
    [[ -n $child ]] || continue
    echo "$child"
    descendants "$child"
  done < <(pgrep -P "$1" || true)
}

# Gone: none of the recorded processes, the build itself included, runs any more (a zombie does not count).
build_gone() {
  local i
  for i in "${!BUILD_PIDS[@]}"; do
    same_process "$i" && return 1
  done
  return 0
}

cleanup() {
  local status=$?
  trap - EXIT INT TERM
  # The watchdog may fire any time: ignore its signal first, then stop and reap it.
  trap '' USR1
  if [[ -n $WATCHDOG_PID ]]; then
    kill "$WATCHDOG_PID" 2>/dev/null || true
    wait "$WATCHDOG_PID" 2>/dev/null || true
  fi
  stop_build
  restore_default_apk
  if [[ $CHECKS_STARTED -eq 0 ]]; then
    exit "$status"
  fi
  info ""
  info "Cleaning up ..."
  if ! boot_completed; then
    timeout 240 adb -s "$SERIAL" wait-for-device </dev/null >/dev/null 2>&1 || true
    poll 240 3 boot_completed || info "WARNING: $SERIAL is not reachable; cleanup incomplete."
  fi
  # Before the Wi-Fi is unmetered again: a report job waiting for it must be gone.
  stop_report_logcat
  if [[ $REPORT_TOUCHED -eq 1 && -n $(dev pm path "$PACKAGE") ]]; then
    if report_reset_done; then
      REPORT_TOUCHED=0
    else
      info "WARNING: debug hook report_reset does not answer or did not reset everything: $(rhook_line report_reset)"
    fi
  fi
  if ! restore_wifi_metered; then
    info "WARNING: the metered state of the Wi-Fi network $WIFI_ID could not be restored yet; tried again at the end."
  fi
  if [[ $CALL_STARTED -eq 1 ]]; then
    adb_dev emu gsm cancel "$CALLER_NUMBER" >/dev/null 2>&1 || true
  fi
  if [[ $LOCK_ENABLED -eq 1 ]]; then
    lock_screen_off || info "WARNING: the swipe lock screen could not be turned off again"
  fi
  if [[ -n $(dev pm path "$PACKAGE") ]]; then
    hook no_crash '^no_crash set' || true
    if is_owner; then hook end_escape '^end_escape: crash_escape ' || true; fi
    # Before the Device Owner goes: only it can undo the staged hiding and denial (a POLICY_FIXED grant outlives the
    # owner).
    if [[ $CLEANUP_STAGED -eq 1 ]] && is_owner; then
      clean_up_old_app_policies || info "WARNING: the staged state of $CLEANUP_TEST_PACKAGE was not cleaned up"
    fi
    # Per-device settings outlive the release and install -r: the next run starts from the defaults.
    hook settings_reset '^settings_reset: crash_escape ' || true
    if [[ $UPDATE_TOUCHED -eq 1 ]]; then
      # First nothing more to fetch, then wait for a self-update still under way (12b): the debug hooks answer only
      # once an "Update now" in progress returned, and the installed version must stay the same for 10 seconds.
      stop_update_server
      if [[ $UPDATE_REVERSED -eq 1 ]]; then
        adb_dev reverse --remove "tcp:$UPDATE_PORT" >/dev/null 2>&1 || true
        UPDATE_REVERSED=0
      fi
      UHOOK_TIMEOUT=240 uhook update_status '^update_status: ' || true
      installed_version_settles || info "WARNING: the installed version did not settle"
      uhook update_base_url_reset '^update_base_url_reset: ' || true
      uhook update_reset '^update_reset: ' || true
    fi
  fi
  stop_update_server
  if [[ $UPDATE_REVERSED -eq 1 ]]; then adb_dev reverse --remove "tcp:$UPDATE_PORT" >/dev/null 2>&1 || true; fi
  stop_report_server
  if [[ $REPORT_REVERSED -eq 1 ]]; then
    if adb_dev reverse --remove "tcp:$REPORT_PORT" >/dev/null 2>&1; then
      REPORT_REVERSED=0
    else
      info "WARNING: adb reverse tcp:$REPORT_PORT could not be removed"
    fi
  fi
  if is_owner && ! poll 15 1 app_policies_untouched; then
    info "WARNING: hidden apps or notification denials still in place before the Device Owner goes: $(app_policies_left)"
    [[ $KEEP -eq 1 ]] || status=1
  fi
  if ! airplane_off; then
    dev cmd connectivity airplane-mode disable >/dev/null || true
  fi
  restore_hide_dialogs
  if [[ $CONTACT_CREATED -eq 1 ]]; then contact_cleanup; fi
  # Back to N after the self-update (12b), before the Device Owner goes: N+1 is not testOnly, and only a testOnly
  # Device Owner can be removed. A debug build may go down with -d.
  restore_n || status=1
  # A query that timed out (unknown) is not "no owner": ask again for a while, and try the removal if still unknown.
  local gate
  gate=$(owner_state_settled)
  if [[ $KEEP -eq 1 ]]; then
    info "--keep: Device Owner stays ($gate)."
  elif [[ $gate == ours || $gate == unknown ]]; then
    dev dpm remove-active-admin "$ADMIN_COMPONENT" || true
    if [[ $(owner_state_settled) == ours ]]; then
      # dpm removes only a testOnly owner (for example N+1 installed late): the app can release itself.
      info "dpm could not remove the Device Owner; releasing it through the app (debug hook release)."
      hook release '^release: ' || true
      poll 15 1 not_owner || true
      restore_n || status=1
    fi
  fi
  # Only now: as Device Owner with the grants the app would set them again at its next tick.
  if [[ $KEEP -eq 1 ]]; then
    [[ $DEVICE_VALUES_SAVED -eq 0 ]] || info "--keep: the device values stay as the app set them: $(device_values_text)"
  elif is_owner; then
    info "WARNING: Device Owner still set; device values not restored: $(device_values_text)"
    status=1
  elif ! restore_device_values; then
    info "WARNING: device values or grants not restored: now $(device_values_text), before ${DEVICE_VALUES_BEFORE[*]}" \
      "(grants before: WRITE_SECURE_SETTINGS $SECURE_GRANT_BEFORE, WRITE_SETTINGS $SETTINGS_OP_BEFORE)"
    status=1
  fi
  # Once more without the Device Owner (no Wi-Fi restriction left): a mark left behind is a cleanup failure.
  if [[ $METERED_TOUCHED -eq 1 ]] && { is_owner || ! restore_wifi_metered; }; then
    info "WARNING: the Wi-Fi network $WIFI_ID is still marked as metered; restore it: adb -s $SERIAL shell cmd netpolicy set metered-network '$WIFI_ID' $WIFI_METERED_BEFORE"
    status=1
  fi
  if [[ $KEEP -eq 0 ]]; then
    local owners
    owners=$(owner_state_settled)
    if [[ $owners == ours ]]; then
      info "Device Owner still set; removing it once more."
      dev dpm remove-active-admin "$ADMIN_COMPONENT" || true
      poll 15 1 not_owner || true
      owners=$(owner_state_settled)
    fi
    if [[ $owners == none ]]; then
      info "Device Owner removed: dpm list-owners reports no owner."
    else
      info "WARNING: Device Owner after cleanup: $owners"
      [[ $status -ne 0 ]] || status=1
    fi
  fi
  if [[ -n $WORK_DIR ]]; then rm -rf -- "$WORK_DIR"; fi
  exit "$status"
}

# ---------------------------------------------------------------------------------------------------------------
# Preconditions

# Path of an Android build tool: on PATH (Nix shell) or the newest one under $ANDROID_HOME/build-tools (as in
# provision.sh).
find_build_tool() {
  local name=$1 found=""
  if command -v "$name" >/dev/null 2>&1; then
    command -v "$name"
    return 0
  fi
  if [[ -n ${ANDROID_HOME:-} && -d $ANDROID_HOME/build-tools ]]; then
    found=$(find -L "$ANDROID_HOME/build-tools" -name "$name" -type f 2>/dev/null | sort -V | tail -n 1)
    if [[ -n $found ]]; then
      printf '%s\n' "$found"
      return 0
    fi
  fi
  return 1
}

# The APK must be testOnly: provision.sh gets --yes, and only a testOnly Device Owner can be removed by cleanup().
# Same check as provision.sh (aapt2 badging). Dies otherwise; touches no device.
check_apk_test_only() {
  local aapt2 badging
  aapt2=$(find_build_tool aapt2) || die "aapt2 not found. Please run it in the Nix shell: nix develop -c scripts/acceptance.sh"
  badging=$(timeout -k 5 120 "$aapt2" dump badging "$APK" 2>/dev/null) || die "The APK could not be read: $APK"
  grep -q "^testOnly='" <<<"$badging" ||
    die "The APK is not testOnly (release build?): $APK. A Device Owner set with it could not be removed again. Aborted, nothing was changed."
}

# Prints the emulator's AVD name. Fails closed: dies if neither the console nor ro.boot.qemu.avd_name gives a clean
# name, or if either one names the protected AVD.
avd_name() {
  local console prop
  # The whole output first, then the first line: head would close the pipe early (SIGPIPE under pipefail).
  console=$(adb_dev emu avd name 2>/dev/null | tr -d '\r') || console=""
  console=${console%%$'\n'*}
  prop=$(dev getprop ro.boot.qemu.avd_name) || prop=""
  prop=${prop%%$'\n'*}
  if [[ $console == "$PROTECTED_AVD" || $prop == "$PROTECTED_AVD" ]]; then
    die "$SERIAL is the AVD $PROTECTED_AVD. A Device Owner must never be set there (docs/testing.md)."
  fi
  local name
  for name in "$console" "$prop"; do
    if [[ $name =~ ^[A-Za-z0-9._-]+$ ]]; then
      printf '%s\n' "$name"
      return 0
    fi
  done
  die "The AVD name of $SERIAL is not readable (console: '${console}', ro.boot.qemu.avd_name: '${prop}'). Without it $PROTECTED_AVD cannot be ruled out; aborted."
}

preflight() {
  [[ $SERIAL == emulator-* ]] || die "$SERIAL is not an emulator. The script only runs against emulators (emulator-*)."
  command -v adb >/dev/null 2>&1 || die "adb not found. Please run it in the Nix shell: nix develop -c scripts/acceptance.sh"
  [[ -f $APK ]] || die "APK not found: $APK (first: nix develop -c ./gradlew assembleDebug)"
  check_apk_test_only
  local state
  state=$(timeout 30 adb devices </dev/null | awk -F'\t' -v s="$SERIAL" '$1 == s { print $2; exit }')
  [[ $state == device ]] || die "Emulator $SERIAL is not ready (state: ${state:-not attached})."
  local qemu_kernel qemu_boot avd
  qemu_kernel=$(dev getprop ro.kernel.qemu)
  qemu_boot=$(dev getprop ro.boot.qemu)
  [[ $qemu_kernel == 1 || $qemu_boot == 1 ]] ||
    die "$SERIAL reports neither ro.kernel.qemu nor ro.boot.qemu = 1: not an emulator. Aborted."
  # die inside the substitution only ends the subshell (its message still goes to stderr): exit here as well.
  avd=$(avd_name) || exit 1
  boot_completed || die "$SERIAL has not finished booting yet."

  case $(owner_state) in
    none) ;;
    ours)
      local flags
      flags=$(dev dumpsys package "$PACKAGE" | grep -m 1 'pkgFlags=' || true)
      [[ $flags == *TEST_ONLY* ]] ||
        die "ElderShell is Device Owner, but not a testOnly debug build. This owner cannot be removed via adb; aborted."
      info "Removing the existing testOnly Device Owner so that check 1 provisions afresh."
      # First through the app: a hidden app and a denied notification grant outlive the owner.
      clean_up_old_app_policies || info "WARNING: the clean-up of $CLEANUP_TEST_PACKAGE did not complete."
      app_policies_untouched || info "WARNING: still hidden or denied before the owner goes: $(app_policies_left)"
      dev dpm remove-active-admin "$ADMIN_COMPONENT" >/dev/null || die "remove-active-admin failed."
      [[ $(owner_state) == none ]] || die "The existing Device Owner could not be removed."
      ;;
    other) die "Another Device Owner or a Profile Owner is set on $SERIAL. Aborted, nothing was changed." ;;
    *) die "'dpm list-owners' on $SERIAL is not readable. Aborted." ;;
  esac
  # A run that ended early can leave per-device settings changed (check 11b, stored with the app's data, kept by
  # install -r), e.g. a restriction left "not managed".
  if [[ -n $(dev pm path "$PACKAGE") ]]; then
    hook settings_reset '^settings_reset: crash_escape ' || info "WARNING: debug hook settings_reset does not answer."
  fi
  info "Device: $SERIAL (AVD $avd, Android $(dev getprop ro.build.version.release), SDK $(dev getprop ro.build.version.sdk))"
  info "APK: $APK"
}

# ---------------------------------------------------------------------------------------------------------------
# Checks. Each one records its own PASS/FAIL/SKIP; none relies on errexit.

skip_without_owner() {
  if ! is_owner; then
    record SKIP "$1" "no Device Owner (see check 1)"
    return 0
  fi
  return 1
}

# Precondition of check 1a: the app is installed, the home screen and running, as on a phone where it was tried out
# first, and not Device Owner. Prints the PID.
running_as_home() {
  ADB_TIMEOUT=$ADB_INSTALL_TIMEOUT adb_dev install -r -t "$APK" >/dev/null 2>&1 || return 1
  dev cmd package set-home-activity "$HOME_COMPONENT" >/dev/null || return 1
  dev am start -W -n "$HOME_COMPONENT" >/dev/null || return 1
  poll 10 1 home_in_front || return 1
  [[ $(owner_state) == none ]] || return 1
  app_pid
}

# The guard's dumpsys entry shows a foreground service of type systemExempted (FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
# = 0x400), which only a Device Owner may use.
guard_system_exempted() {
  local out
  out=$(dev dumpsys activity services "$GUARD_SERVICE") || return 1
  grep -q 'isForeground=true .*types=0x00000400' <<<"$out"
}

handover_done() {
  [[ $(app_pid) == "$HANDOVER_PID" ]] && restrictions_all_active && [[ -z $(permissions_not_fixed) ]] && guard_system_exempted
}

handover_problems() {
  local problems=() pid not_fixed
  pid=$(app_pid)
  [[ $pid == "$HANDOVER_PID" ]] || problems+=("PID $HANDOVER_PID -> ${pid:-none} (process restarted)")
  restrictions_all_active || problems+=("restrictions missing: $(joined "$(missing_restrictions)")")
  not_fixed=$(permissions_not_fixed)
  [[ -z $not_fixed ]] || problems+=("not granted by policy: $(joined "$not_fixed")")
  guard_system_exempted || problems+=("guard not a systemExempted foreground service")
  local IFS=';'
  printf '%s\n' "${problems[*]}"
}

# Device Owner set while the app is already running, without reinstalling or starting it: the AdminReceiver must
# enforce at once in the running process, well before the guard's 30-second tick.
check_owner_while_running() {
  local name="1a Device Owner while running" log="$WORK_DIR/owner-only.log" rc=0 start
  HANDOVER_PID=$(running_as_home) || HANDOVER_PID=""
  if [[ -z $HANDOVER_PID ]]; then
    record FAIL "$name" "precondition not met: app not installed, HOME and running without Device Owner (owner: $(owner_state), front: $(focused_window))"
    return 0
  fi
  start=$SECONDS
  timeout 600 "$SCRIPT_DIR/provision.sh" --owner-only --allow-test-only --yes "$APK" "$SERIAL" >"$log" 2>&1 || rc=$?
  if [[ $rc -ne 0 || $(owner_state) != ours ]]; then
    record FAIL "$name" "provision.sh --owner-only exit $rc, owner: $(owner_state)"
    tail -n 8 "$log" | sed 's/^/        /'
    return 0
  fi
  local problems=()
  if poll 10 1 handover_done; then
    app_policies_untouched || problems+=("app hidden or notifications denied: $(app_policies_left)")
  else
    problems+=("$(handover_problems)")
  fi
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "same PID $HANDOVER_PID after $((SECONDS - start)) s: 8 restrictions, 5 permissions POLICY_FIXED, guard systemExempted; no app hidden, no notification denied"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

check_provision() {
  local name="1b Provisioning" log="$WORK_DIR/provision.log" rc=0
  # From scratch: the owner of check 1a goes first (nothing app-specific is left: the app hides no app and denies no notifications).
  if [[ $(owner_state) == ours ]]; then
    dev dpm remove-active-admin "$ADMIN_COMPONENT" >/dev/null || true
  fi
  if [[ $(owner_state) != none ]]; then
    record FAIL "$name" "precondition not met: owner $(owner_state) could not be removed"
    return 0
  fi
  timeout 600 "$SCRIPT_DIR/provision.sh" --allow-test-only --yes "$APK" "$SERIAL" >"$log" 2>&1 || rc=$?
  # Leftover from an aborted run: activities must not crash.
  hook no_crash '^no_crash set' || true
  local owners
  owners=$(owner_state)
  if [[ $rc -eq 0 && $owners == ours ]]; then
    record PASS "$name" "provision.sh exit 0, dpm list-owners: ElderShell is Device Owner"
  else
    record FAIL "$name" "provision.sh exit $rc, owner: $owners; last lines:"
    tail -n 8 "$log" | sed 's/^/        /'
  fi
}

check_policy_status() {
  local name="2 Policy status"
  skip_without_owner "$name" && return 0
  local problems=() missing not_fixed id
  missing=$(missing_restrictions)
  [[ -z $missing ]] || problems+=("restrictions missing (dumpsys user): $(joined "$missing")")
  home_is_ours || problems+=("HOME resolves to $(resolved_home)")
  not_fixed=$(permissions_not_fixed)
  [[ -z $not_fixed ]] || problems+=("not granted by policy (dumpsys package): $(joined "$not_fixed")")
  listener_enabled || problems+=("notification access missing (enabled_notification_listeners)")
  if hook_status; then
    local expected=("home" "uninstall_blocked:$PACKAGE" "user_control_disabled:$PACKAGE")
    for id in "${RESTRICTIONS[@]}"; do expected+=("restriction:$id"); done
    for id in "${PERMISSIONS[@]}"; do expected+=("permission:$id"); done
    for id in "${expected[@]}"; do
      [[ $(hook_item status "$id") == ACTIVE ]] || problems+=("debug status $id: $(hook_item status "$id")")
    done
    [[ $(hook_item status crash_escape) == INACTIVE ]] || problems+=("debug status: crash-loop escape active")
  else
    problems+=("debug hook 'status' does not answer")
  fi
  app_policies_untouched || problems+=("app hidden or notifications denied: $(app_policies_left)")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "8 restrictions, HOME fixed, own uninstall and force stop blocked, 5 permissions (incl. READ_PHONE_STATE and READ_CALL_LOG) POLICY_FIXED, notification access; no app hidden, no notification denied"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

# What an earlier version did to another app (notifications denied, then hidden, recorded in its record file), staged
# with a debug hook; the one-way clean-up must undo all of it and delete the records.
check_old_app_policies() {
  local name="7b Clean-up of an earlier version's app policies"
  skip_without_owner "$name" && return 0
  if ! package_installed "$CLEANUP_TEST_PACKAGE"; then
    record SKIP "$name" "$CLEANUP_TEST_PACKAGE is not installed on this emulator"
    return 0
  fi
  local problems=()
  stage_old_app_policies ||
    problems+=("staging: $(old_policy_line old_app_policies_stage); left: $(app_policies_left)")
  clean_up_old_app_policies || problems+=("clean-up: $(old_policy_line old_app_policies_cleanup)")
  app_policies_untouched || problems+=("left after the clean-up (dumpsys package): $(app_policies_left)")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "$CLEANUP_TEST_PACKAGE hidden and its notifications denied as Device Owner, recorded; the clean-up showed it, reset the grant (dumpsys package) and deleted the records"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

check_home() {
  local name="3 HOME key"
  skip_without_owner "$name" && return 0
  local resolved
  resolved=$(resolved_home)
  if [[ $resolved != "$HOME_COMPONENT" ]]; then
    record FAIL "$name" "resolve-activity HOME: $resolved"
  elif ! cycle_home; then
    record FAIL "$name" "after Settings + HOME in front: $(focused_window)"
  else
    record PASS "$name" "resolve-activity HOME = $resolved; Settings -> HOME key -> ElderShell"
  fi
}

check_restrictions_effective() {
  skip_without_owner "4 Restrictions from outside" && return 0
  if ! restrictions_all_active; then
    record FAIL "4 Restrictions from outside" "restrictions not active: $(joined "$(missing_restrictions)")"
    return 0
  fi

  # Airplane mode: ConnectivityService honours no_airplane_mode for the shell too; the command returns 0 but nothing
  # changes. Check 8 shows the same command does switch while the restrictions are lifted.
  local name="4a Airplane mode via shell"
  if ! airplane_off; then
    record SKIP "$name" "airplane mode was already on"
  else
    dev cmd connectivity airplane-mode enable >/dev/null || true
    if holds_for 3 airplane_off; then
      record PASS "$name" "cmd connectivity airplane-mode enable without effect (airplane_mode_on stays 0)"
    else
      record FAIL "$name" "airplane mode could be turned on"
    fi
    dev cmd connectivity airplane-mode disable >/dev/null || true
    poll 10 1 airplane_off || true
  fi

  # Wi-Fi switch: no_change_wifi_state makes WifiService ignore set-wifi-enabled.
  name="4b Wi-Fi via shell"
  if ! wifi_on; then
    record SKIP "$name" "Wi-Fi was not turned on"
  else
    dev cmd wifi set-wifi-enabled disabled >/dev/null || true
    if holds_for 3 wifi_on; then
      record PASS "$name" "cmd wifi set-wifi-enabled disabled without effect (Wi-Fi stays on)"
    else
      record FAIL "$name" "Wi-Fi could be turned off"
    fi
    dev cmd wifi set-wifi-enabled enabled >/dev/null || true
  fi

  # Adding a user: UserManagerService refuses with no_add_user. Only run while the restriction is verified active;
  # a second user would block every later provisioning, so one that gets created anyway is removed at once.
  name="4c Add user"
  local out user_id
  out=$(dev pm create-user eldershell-acceptance) || true
  if [[ $out == *"no_add_user"* ]]; then
    record PASS "$name" "pm create-user refused (no_add_user)"
  else
    user_id=$(sed -n 's/.*created user id \([0-9]*\).*/\1/p' <<<"$out")
    if [[ -n $user_id ]]; then dev pm remove-user "$user_id" >/dev/null || true; fi
    record FAIL "$name" "pm create-user: $out"
  fi

  # Uninstall: refused. For an active Device Owner Android refuses this even without the app's own block; the block
  # itself is read in check 2 (DevicePolicyManager.isUninstallBlocked via the debug hook).
  name="4d Uninstall"
  out=$(dev pm uninstall "$PACKAGE") || true
  if [[ $out == *DELETE_FAILED_DEVICE_POLICY_MANAGER* ]]; then
    record PASS "$name" "pm uninstall: DELETE_FAILED_DEVICE_POLICY_MANAGER"
  else
    record FAIL "$name" "pm uninstall: $out"
  fi
}

# Minimum index for $1 percent of max $2, rounded up (as VolumeDecision.minimumIndex).
minimum_index() {
  echo $((($2 * $1 + 99) / 100))
}

volume_restored() {
  local ring notification
  read -r ring RING_MAX <<<"$(stream_volume "$STREAM_RING")"
  read -r notification NOTIFICATION_MAX <<<"$(stream_volume "$STREAM_NOTIFICATION")"
  [[ $ring =~ ^[0-9]+$ && $notification =~ ^[0-9]+$ ]] || return 1
  VOLUME_NOW="ringtone $ring/$RING_MAX, notification $notification/$NOTIFICATION_MAX, mode $(ringer_mode)"
  [[ $ring -ge $(minimum_index 70 "$RING_MAX") && $notification -ge $(minimum_index 70 "$NOTIFICATION_MAX") &&
    $(ringer_mode) == NORMAL ]]
}

dnd_off() {
  [[ $(dev settings get global zen_mode) == 0 ]]
}

GUARD_APPLIED=""

# The guard's corrections since device time $1: the non-empty lists of its "applied=[...]" log lines, in
# GUARD_APPLIED. Fails if there is none.
guard_applied_since() {
  GUARD_APPLIED=$(dev logcat -d -v raw -T "$1" -s ElderShellGuard:I | sed -n 's/.*applied=\(\[[^]]*\]\).*/\1/p' |
    { grep -vxF '[]' || true; } | paste -sd' ' -)
  [[ -n $GUARD_APPLIED ]]
}

# Runs `dev "$@"` to change the device for a check that then waits for the app to correct it. A failed command would
# leave nothing to correct, and the check would pass without the app: it is added to the caller's problems.
perturb() {
  local out
  out=$(dev "$@") && return 0
  problems+=("'$*' failed: $(tr '\n' ' ' <<<"$out")")
  return 1
}

# Each perturbing command must succeed, and the guard must log a correction of its own ("applied=[...]") since the
# perturbation: a state that is already fine (a command without effect) cannot pass.
check_volume_guard() {
  local name="5a Volume guard: volume"
  if skip_without_owner "$name"; then
    record SKIP "5b Volume guard: Do Not Disturb" "no Device Owner (see check 1)"
    return 0
  fi
  local since start problems=()
  if ! guard_running; then
    record FAIL "$name" "volume guard not running (dumpsys activity services)"
  else
    since=$(device_time) || since=""
    [[ -n $since ]] || problems+=("device time not readable: the guard's corrections cannot be checked")
    start=$SECONDS
    perturb cmd audio set-volume "$STREAM_RING" 0 || true
    perturb cmd audio set-volume "$STREAM_NOTIFICATION" 0 || true
    perturb cmd audio set-ringer-mode SILENT || true
    VOLUME_NOW=""
    GUARD_APPLIED=""
    if ! poll "$GUARD_TIMEOUT" 1 volume_restored; then
      problems+=("after ${GUARD_TIMEOUT} s: $VOLUME_NOW")
    elif [[ -n $since ]] && ! poll 10 1 guard_applied_since "$since"; then
      problems+=("no correction logged by the guard (ElderShellGuard applied=[...]) although the volume is fine: $VOLUME_NOW")
    fi
    if [[ ${#problems[@]} -eq 0 ]]; then
      record PASS "$name" "after volume 0 + SILENT in $((SECONDS - start)) s: $VOLUME_NOW (minimum 70 %; corrections $GUARD_APPLIED)"
    else
      record FAIL "$name" "$(IFS=';' && printf '%s' "${problems[*]}")"
    fi
  fi

  name="5b Volume guard: Do Not Disturb"
  problems=()
  since=$(device_time) || since=""
  [[ -n $since ]] || problems+=("device time not readable: the guard's corrections cannot be checked")
  start=$SECONDS
  perturb cmd notification set_dnd priority || true
  GUARD_APPLIED=""
  if ! poll "$GUARD_TIMEOUT" 1 dnd_off; then
    problems+=("zen_mode after ${GUARD_TIMEOUT} s: $(dev settings get global zen_mode)")
    dev cmd notification set_dnd off >/dev/null || true
  elif [[ -n $since ]] && ! poll 10 1 guard_applied_since "$since"; then
    problems+=("no correction logged by the guard (ElderShellGuard applied=[...]) although zen_mode is 0")
  fi
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "set_dnd priority lifted after $((SECONDS - start)) s (zen_mode 0; corrections $GUARD_APPLIED)"
  else
    record FAIL "$name" "$(IFS=';' && printf '%s' "${problems[*]}")"
  fi
}

check_reboot() {
  local name="6 Reboot"
  skip_without_owner "$name" && return 0
  local start=$SECONDS
  if ! reboot_device; then
    record FAIL "$name" "device not ready after reboot or HOME not in front ($(focused_window))"
    return 0
  fi
  if poll 60 2 enforced && app_policies_untouched; then
    local boot_receiver
    boot_receiver=$(dev logcat -d -v raw -s ElderShellGuard:I | grep -c '^BootReceiver ' || true)
    record PASS "$name" "after $((SECONDS - start)) s: owner, 8 restrictions, HOME, volume guard (foreground service) in place, no app hidden, no notification denied; without starting the app by hand (BootReceiver messages: $boot_receiver)"
  else
    record FAIL "$name" "$(enforced_problems) $(app_policies_left)"
  fi
}

app_restarted() {
  local pid
  pid=$(app_pid)
  [[ -n $pid && $pid != "$OLD_PID" ]] && enforced
}

check_update() {
  local name="7 Update"
  skip_without_owner "$name" && return 0
  local out since
  OLD_PID=$(app_pid)
  since=$(device_time) || since=""
  out=$(ADB_TIMEOUT=$ADB_INSTALL_TIMEOUT adb_dev install -r -t "$APK" 2>&1 | tr -d '\r') || true
  if [[ $out != *Success* ]]; then
    record FAIL "$name" "adb install -r -t: $(tail -n 1 <<<"$out")"
    return 0
  fi
  if poll 60 2 app_restarted && app_policies_untouched; then
    local replaced=""
    if [[ -n $since ]]; then
      replaced=$(dev logcat -d -v raw -T "$since" -s ElderShellGuard:I | grep -c 'MY_PACKAGE_REPLACED' || true)
    fi
    record PASS "$name" "adb install -r -t: owner, 8 restrictions, HOME, volume guard back, no app hidden, no notification denied (new process; MY_PACKAGE_REPLACED messages: ${replaced:-?})"
  else
    record FAIL "$name" "$(enforced_problems) $(app_policies_left)"
  fi
}

# Device Owner, uninstall block and grants (and optionally HOME and the guard) during maintenance or the escape.
# Prints the problems.
others_enforced_problems() {
  local with_home=$1 with_guard=$2 problems=() not_fixed
  is_owner || problems+=("no Device Owner")
  if [[ $with_home -eq 1 ]]; then
    home_is_ours || problems+=("HOME is $(resolved_home)")
  fi
  not_fixed=$(permissions_not_fixed)
  [[ -z $not_fixed ]] || problems+=("permissions not fixed: $(joined "$not_fixed")")
  # Sent again until it is answered: right after a crash (check 10) the broadcast can reach the dying process.
  if poll 40 0 hook_status; then
    [[ $(hook_item status "uninstall_blocked:$PACKAGE") == ACTIVE ]] || problems+=("uninstall block: $(hook_item status "uninstall_blocked:$PACKAGE")")
  else
    problems+=("debug hook 'status' does not answer")
  fi
  if [[ $with_guard -eq 1 ]]; then
    guard_running || problems+=("volume guard not running")
  fi
  if [[ ${#problems[@]} -gt 0 ]]; then
    local IFS=';'
    printf '%s\n' "${problems[*]}"
  fi
}

check_maintenance() {
  local name="8a Maintenance mode start/end"
  if skip_without_owner "$name"; then
    record SKIP "8b Maintenance mode expires" "no Device Owner (see check 1)"
    return 0
  fi
  local problems=() others
  if ! hook start_maintenance '^start_maintenance: crash_escape '; then
    problems+=("debug hook start_maintenance does not answer")
  fi
  if ! poll 10 1 restrictions_all_lifted; then
    problems+=("restrictions not lifted: $(joined "$(present_restrictions)")")
  fi
  others=$(others_enforced_problems 1 1)
  [[ -z $others ]] || problems+=("$others")
  # The airplane command that check 4 shows refused must work now: proves the restriction was the cause.
  local airplane="not checked"
  if [[ ${#problems[@]} -eq 0 ]] && airplane_off; then
    dev cmd connectivity airplane-mode enable >/dev/null || true
    if poll 10 1 airplane_on; then airplane="airplane mode switchable via shell"; else problems+=("airplane mode not switchable even in maintenance mode"); fi
    dev cmd connectivity airplane-mode disable >/dev/null || true
    poll 15 1 airplane_off || problems+=("airplane mode does not turn off again")
  fi
  if ! hook end_maintenance '^end_maintenance: crash_escape '; then
    problems+=("debug hook end_maintenance does not answer")
  fi
  if ! poll 10 1 restrictions_all_active; then
    problems+=("restrictions missing after maintenance mode ended: $(joined "$(missing_restrictions)")")
  fi
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "restrictions lifted, owner/HOME/uninstall block/permissions/volume guard stay, $airplane; all 8 back after the end"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi

  # Expiry: the debug hook shortens the window (millis). The maintenance alarm (AlarmManager, inexact) or the guard's
  # 30-second tick ends an expired window; which one did it is only reported, not asserted.
  name="8b Maintenance mode expires"
  local alarm_since
  alarm_since=$(device_time) || alarm_since=""
  if ! hook start_maintenance '^start_maintenance: crash_escape ' --el millis 5000; then
    record FAIL "$name" "debug hook start_maintenance does not answer"
    return 0
  fi
  local start=$SECONDS
  if ! poll 5 1 restrictions_all_lifted; then
    # The 5-second window may already be over; then the lift was too short to observe, which is no failure.
    record SKIP "$name" "lifting not observed within 5 s (restrictions: $(joined "$(present_restrictions)"))"
    hook end_maintenance '^end_maintenance: crash_escape ' || true
    return 0
  fi
  if poll $((GUARD_TIMEOUT + 15)) 2 restrictions_all_active; then
    local alarm="not seen"
    if [[ -n $alarm_since ]]; then
      alarm=$(dev logcat -d -v raw -T "$alarm_since" -s ElderShellPolicy:I |
        sed -n 's/^maintenance alarm fired, late=\([0-9?]*\) ms.*/fired, \1 ms after expiry/p' | tail -n 1)
      alarm=${alarm:-not seen}
    fi
    record PASS "$name" "5 s maintenance mode (debug hook millis): restrictions back by themselves after $((SECONDS - start)) s (maintenance alarm: $alarm)"
  else
    record FAIL "$name" "missing after $((GUARD_TIMEOUT + 15)) s: $(joined "$(missing_restrictions)")"
    hook end_maintenance '^end_maintenance: crash_escape ' || true
  fi
}

airplane_on() {
  [[ $(dev settings get global airplane_mode_on) == 1 ]]
}

check_reboot_in_maintenance() {
  local name="9 Reboot ends maintenance mode"
  skip_without_owner "$name" && return 0
  if ! hook start_maintenance '^start_maintenance: crash_escape ' || ! poll 10 1 restrictions_all_lifted; then
    record FAIL "$name" "maintenance mode could not be started (restrictions: $(joined "$(present_restrictions)"))"
    hook end_maintenance '^end_maintenance: crash_escape ' || true
    return 0
  fi
  if ! reboot_device; then
    record FAIL "$name" "device not ready after reboot or HOME not in front ($(focused_window))"
    return 0
  fi
  if ! poll 60 2 enforced; then
    record FAIL "$name" "$(enforced_problems)"
    return 0
  fi
  local remaining=""
  if hook_status; then
    remaining=$(hook_header status | sed -n 's/.*maintenanceRemainingMillis=\([0-9]*\).*/\1/p')
  fi
  if [[ $remaining == 0 ]]; then
    record PASS "$name" "after reboot all 8 restrictions active, remaining time 0, HOME and volume guard in place"
  else
    record FAIL "$name" "restrictions active, but remaining time per debug status: ${remaining:-unknown}"
  fi
}

# One crash: kill the process (run-as works for the debuggable build; am force-stop does not stop a Device Owner)
# and start HomeActivity explicitly, which also clears the system's "bad process" state.
crash_once() {
  local pid
  pid=$(app_pid)
  if [[ -n $pid ]]; then dev run-as "$PACKAGE" kill -9 "$pid" >/dev/null || true; fi
  dev am start -W -n "$HOME_COMPONENT" >/dev/null || true
}

escape_visible() {
  restrictions_all_lifted && home_is_not_ours
}

crash_until_escape() {
  crash_once
  poll 4 1 escape_visible
}

check_crash_escape() {
  local name="10 Crash-loop escape"
  skip_without_owner "$name" && return 0
  # The "keeps stopping" dialog would hold the crashed process; hidden for the test, restored afterwards.
  HIDE_DIALOGS_SAVED=$(dev settings get global hide_error_dialogs) || HIDE_DIALOGS_SAVED=null
  dev settings put global hide_error_dialogs 1 >/dev/null || true
  if ! hook crash_on_start '^crash_on_start set'; then
    record FAIL "$name" "debug hook crash_on_start does not answer"
    restore_hide_dialogs
    return 0
  fi
  local since start=$SECONDS problems=() crashes
  since=$(device_time) || since=""
  # Counting to 3 is not enough: the system's own restarts of the HOME activity crash too. Repeat until the escape
  # shows, well inside the 2-minute window of CrashLoop. The hook crashes only the next 12 starts, so the loop ends
  # by itself: while the system keeps restarting a crashing HOME, the no_crash broadcast may never be delivered.
  if ! poll 90 0 crash_until_escape; then
    problems+=("no crash-loop escape after 90 s (restrictions: $(joined "$(present_restrictions)"); HOME: $(resolved_home))")
  fi
  crashes=$(dev logcat -b crash -d -T "${since:-1}" | grep -c "Process: $PACKAGE" || true)
  # Sent again until it is answered: one sent while a process is crashing can get lost.
  poll 40 0 hook no_crash '^no_crash set' || problems+=("debug hook no_crash does not answer")
  if [[ ${#problems[@]} -eq 0 ]]; then
    local others
    others=$(others_enforced_problems 0 0)
    [[ -z $others ]] || problems+=("$others")
    # others_enforced_problems ran in a subshell: read the status again here.
    if ! poll 40 0 hook_status || [[ $(hook_header status) != *"escaped=true"* ]]; then
      problems+=("debug status: escaped not set")
    fi
  fi
  local lifted_detail="restrictions and fixed HOME lifted after $((SECONDS - start)) s ($crashes crashes), owner/uninstall block stay"
  # Turning maintenance mode off (what the admin area's switch does) must not end the escape.
  if ! hook end_maintenance '^end_maintenance: crash_escape '; then
    problems+=("debug hook end_maintenance does not answer")
  elif [[ $(hook_header end_maintenance) != *"escaped=true"* ]] || ! restrictions_all_lifted; then
    problems+=("ending maintenance mode ended the escape (restrictions: $(joined "$(present_restrictions)"))")
  fi
  # End the escape ("Turn restrictions back on" calls the same endEscape()).
  hook end_escape '^end_escape: crash_escape ' || problems+=("debug hook end_escape does not answer")
  poll 10 1 restrictions_all_active || problems+=("restrictions missing after the end: $(joined "$(missing_restrictions)")")
  poll 10 1 home_is_ours || problems+=("HOME after the end: $(resolved_home)")
  dev input keyevent KEYCODE_HOME >/dev/null || true
  poll 15 1 home_in_front || problems+=("in front after the end: $(focused_window)")
  restore_hide_dialogs
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "$lifted_detail; everything active again after the end"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

call_ringing() {
  [[ $(call_state) == 1 ]]
}

call_idle() {
  [[ $(call_state) == 0 ]]
}

missed_call_logged() {
  local out
  out=$(dev content query --uri content://call_log/calls --projection type --where "\"number='$CALLER_NUMBER'\"")
  [[ $out == *"type=3"* ]]
}

check_markers() {
  local name="11 Missed call marker"
  skip_without_owner "$name" && return 0
  local problems=() raw_id
  contact_cleanup
  CONTACT_CREATED=1
  dev content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n: \
    --bind "sync1:s:$CONTACT_TAG" >/dev/null || true
  raw_id=$(dev content query --uri content://com.android.contacts/raw_contacts --projection _id \
    --where "\"sync1='$CONTACT_TAG'\"" | sed -n 's/.*_id=\([0-9]*\).*/\1/p' | head -n 1)
  if [[ -z $raw_id ]]; then
    record FAIL "$name" "test contact could not be created"
    return 0
  fi
  dev content insert --uri content://com.android.contacts/data --bind "raw_contact_id:i:$raw_id" \
    --bind mimetype:s:vnd.android.cursor.item/name --bind "\"data1:s:$CONTACT_NAME\"" >/dev/null || true
  dev content insert --uri content://com.android.contacts/data --bind "raw_contact_id:i:$raw_id" \
    --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind "data1:s:$CALLER_NUMBER" --bind data2:i:2 >/dev/null || true
  # Contacts are reloaded when the app comes back to the front.
  cycle_home || problems+=("ElderShell not in front before the call")

  local since
  since=$(device_time) || since=""
  CALL_STARTED=1
  adb_dev emu gsm call "$CALLER_NUMBER" >/dev/null 2>&1 || problems+=("emu gsm call failed")
  poll 15 1 call_ringing || problems+=("incoming call does not ring (mCallState $(call_state))")
  adb_dev emu gsm cancel "$CALLER_NUMBER" >/dev/null 2>&1 || problems+=("emu gsm cancel failed")
  poll 15 1 call_idle && CALL_STARTED=0
  [[ $CALL_STARTED -eq 0 ]] || problems+=("call does not end")
  poll 10 1 missed_call_logged || problems+=("no missed call in the call log")
  { poll 30 1 home_in_front && holds_for 5 home_in_front; } || problems+=("ElderShell not in front: $(focused_window)")
  local crashes
  crashes=$(dev logcat -b crash -d -T "${since:-1}" | grep -c "Process: $PACKAGE" || true)
  [[ $crashes == 0 ]] || problems+=("$crashes crash(es) in logcat -b crash")
  is_owner || problems+=("Device Owner gone")
  restrictions_all_active || problems+=("restrictions missing: $(joined "$(missing_restrictions)")")
  home_is_ours || problems+=("HOME is $(resolved_home)")

  # Only reported, not asserted: the accessibility text of the marker.
  local marker="not found"
  if dev uiautomator dump /data/local/tmp/acceptance-ui.xml >/dev/null; then
    marker=$(dev cat /data/local/tmp/acceptance-ui.xml | grep -oE '[^"]*(verpasst|missed)[^"]*' | head -n 1)
    marker=${marker:-not found}
    dev rm -f /data/local/tmp/acceptance-ui.xml >/dev/null || true
  fi
  contact_cleanup
  CONTACT_CREATED=0
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "call from a saved contact missed, ElderShell stays in front, no crash, policies unchanged (text: $marker)"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]} (text: $marker)"
  fi
}

restriction_active() {
  grep -qxF "$1" <<<"$(effective_restrictions)"
}

restriction_lifted() {
  ! restriction_active "$1"
}

# READ_CALL_LOG granted by the Device Owner (POLICY_FIXED) or handed back to the user (grant state DEFAULT).
call_log_fixed() {
  ! permissions_not_fixed | grep -qx READ_CALL_LOG
}

call_log_released() {
  ! call_log_fixed
}

new_process_running() {
  local pid
  pid=$(app_pid)
  [[ -n $pid && $pid != "$OLD_PID" ]] && guard_running
}

# Sends settings_set (key $1, value $2) and waits for its status lines.
settings_set() {
  hook settings_set '^settings_set: crash_escape ' --es key "$1" --es value "$2"
}

# 0 if package $1 is in the hook's list of uninstall-blocked packages, 1 if not, 2 if the list could not be read (no
# answer, or "failed: ..." instead of a list). The list is "[a, b, c]"; each element is compared whole.
uninstall_blocked_has() {
  local line pkg
  local -a pkgs
  hook uninstall_blocked_list '^uninstall_blocked_list: ' || return 2
  line=$(grep -E '^uninstall_blocked_list: ' <<<"$HOOK_OUT" | tail -n 1)
  line=${line#uninstall_blocked_list: }
  [[ $line == "["*"]" ]] || return 2
  line=${line#"["}
  line=${line%"]"}
  IFS=',' read -ra pkgs <<<"$line"
  for pkg in "${pkgs[@]}"; do
    [[ ${pkg# } == "$1" ]] && return 0
  done
  return 1
}

# 0 if package $1 is in the hook's list of packages whose force stop and clear data are blocked, 1 if not, 2 if the
# list could not be read (as uninstall_blocked_has; the same hook prints both lists).
user_control_has() {
  local line pkg
  local -a pkgs
  hook uninstall_blocked_list '^uninstall_blocked_list: ' || return 2
  line=$(grep -E '^user_control_disabled_list: ' <<<"$HOOK_OUT" | tail -n 1)
  line=${line#user_control_disabled_list: }
  [[ $line == "["*"]" ]] || return 2
  line=${line#"["}
  line=${line%"]"}
  IFS=',' read -ra pkgs <<<"$line"
  for pkg in "${pkgs[@]}"; do
    [[ ${pkg# } == "$1" ]] && return 0
  done
  return 1
}

# Adds to HOME_APP_PROBLEMS if package $1 is not blocked (uninstall, force stop and clear data); $2 names the step.
expect_blocked() {
  uninstall_blocked_has "$1" || HOME_APP_PROBLEMS+=("$2: $1 not uninstall-blocked")
  user_control_has "$1" || HOME_APP_PROBLEMS+=("$2: $1 force stop not blocked")
}

# Adds to HOME_APP_PROBLEMS if package $1 is still blocked (or the lists cannot be read); $2 names the step.
expect_released() {
  local rc=0
  uninstall_blocked_has "$1" || rc=$?
  [[ $rc -eq 1 ]] || HOME_APP_PROBLEMS+=("$2: $1 still uninstall-blocked (or list unreadable: $rc)")
  rc=0
  user_control_has "$1" || rc=$?
  [[ $rc -eq 1 ]] || HOME_APP_PROBLEMS+=("$2: $1 force stop still blocked (or list unreadable: $rc)")
}

# Check 11f: the blocks follow the app on the home page (docs/administration.md, "Home page and admin area"): the
# chosen app is blocked, the one before is released, also when the change happens in maintenance mode.
check_home_app() {
  local name="11f Home app blocks"
  skip_without_owner "$name" && return 0
  if ! package_installed "$HOME_APP_A" || ! package_installed "$HOME_APP_B"; then
    record SKIP "$name" "$HOME_APP_A or $HOME_APP_B is not installed on this emulator"
    return 0
  fi
  HOME_APP_PROBLEMS=()
  expect_released "$HOME_APP_A" "precondition"
  expect_released "$HOME_APP_B" "precondition"
  settings_set home_app_package "$HOME_APP_A" || HOME_APP_PROBLEMS+=("debug hook settings_set does not answer")
  expect_blocked "$HOME_APP_A" "default to A"
  # Signal is not installed on the image: nothing to see of its block; the own one stays.
  uninstall_blocked_has "$PACKAGE" || HOME_APP_PROBLEMS+=("own uninstall block missing")
  # From one chosen app to the next in maintenance mode: the old one is lifted by the sweep all the same.
  hook start_maintenance '^start_maintenance: crash_escape ' || HOME_APP_PROBLEMS+=("debug hook start_maintenance does not answer")
  settings_set home_app_package "$HOME_APP_B" || HOME_APP_PROBLEMS+=("debug hook settings_set does not answer")
  expect_blocked "$HOME_APP_B" "A to B in maintenance mode"
  expect_released "$HOME_APP_A" "A to B in maintenance mode"
  hook end_maintenance '^end_maintenance: crash_escape ' || HOME_APP_PROBLEMS+=("debug hook end_maintenance does not answer")
  # A new process (install -r) reads the stored choice: B stays blocked, A stays released.
  OLD_PID=$(app_pid)
  local out
  out=$(ADB_TIMEOUT=$ADB_INSTALL_TIMEOUT adb_dev install -r -t "$APK" 2>&1 | tr -d '\r') || true
  if [[ $out == *Success* ]] && poll 60 2 new_process_running; then
    expect_blocked "$HOME_APP_B" "after the restart"
    expect_released "$HOME_APP_A" "after the restart"
  else
    HOME_APP_PROBLEMS+=("restart by install -r failed: $(tail -n 1 <<<"$out")")
  fi
  # Back to the default (the key reset).
  settings_set home_app_package "''" || HOME_APP_PROBLEMS+=("debug hook settings_set does not answer")
  expect_released "$HOME_APP_B" "B to default"
  expect_released "$HOME_APP_A" "B to default"
  uninstall_blocked_has "$PACKAGE" || HOME_APP_PROBLEMS+=("own uninstall block missing after the reset")
  restrictions_all_active || HOME_APP_PROBLEMS+=("restrictions missing: $(joined "$(missing_restrictions)")")
  if [[ ${#HOME_APP_PROBLEMS[@]} -eq 0 ]]; then
    record PASS "$name" "$HOME_APP_A chosen: uninstall, force stop and clear data blocked; $HOME_APP_B chosen in maintenance mode: B blocked, A released, the same after install -r; back to the default: both released, own block stays"
  else
    local IFS=';'
    record FAIL "$name" "${HOME_APP_PROBLEMS[*]}"
  fi
}

check_settings() {
  local name="11b Per-device settings"
  skip_without_owner "$name" && return 0
  local problems=() line uninstall_note=""
  restriction_active "$SETTINGS_RESTRICTION" || problems+=("precondition: $SETTINGS_RESTRICTION not active")
  call_log_fixed || problems+=("precondition: READ_CALL_LOG not POLICY_FIXED")
  # Not managed: lifted at once and reported as not managed.
  if settings_set "managed.$SETTINGS_RESTRICTION" false; then
    line=$(grep -E "^settings_set: restriction:$SETTINGS_RESTRICTION " <<<"$HOOK_OUT" | tail -n 1)
    [[ $line == *" INACTIVE "*"managed=false" ]] || problems+=("status after unmanaging: ${line:-none}")
  else
    problems+=("debug hook settings_set does not answer")
  fi
  poll 10 1 restriction_lifted "$SETTINGS_RESTRICTION" || problems+=("$SETTINGS_RESTRICTION still active after unmanaging")
  # The admin screen shows it as not managed and the status card does not count it.
  if hook admin_status '^admin_status: drift='; then
    line=$(grep -E "^admin_row: restriction:$SETTINGS_RESTRICTION " <<<"$HOOK_OUT" | tail -n 1)
    [[ $line == *" NOT_MANAGED" ]] || problems+=("admin row: ${line:-none}")
    line=$(grep -E '^admin_status: drift=' <<<"$HOOK_OUT" | tail -n 1)
    [[ $line != *"$SETTINGS_RESTRICTION"* ]] || problems+=("counted as a deviation: $line")
  else
    problems+=("debug hook admin_status does not answer")
  fi
  # Missed-call markers off: READ_CALL_LOG handed back.
  settings_set show_missed_calls false || problems+=("debug hook settings_set does not answer")
  poll 10 1 call_log_released || problems+=("READ_CALL_LOG still POLICY_FIXED with the markers off")
  # A new process (install -r) reads the stored settings: nothing comes back.
  OLD_PID=$(app_pid)
  local out
  out=$(ADB_TIMEOUT=$ADB_INSTALL_TIMEOUT adb_dev install -r -t "$APK" 2>&1 | tr -d '\r') || true
  if [[ $out == *Success* ]] && poll 60 2 new_process_running; then
    holds_for 5 restriction_lifted "$SETTINGS_RESTRICTION" || problems+=("$SETTINGS_RESTRICTION back after the restart")
    call_log_released || problems+=("READ_CALL_LOG POLICY_FIXED again after the restart")
  else
    problems+=("restart by install -r failed: $(tail -n 1 <<<"$out")")
  fi
  # Back to managed and markers on: both re-applied.
  settings_set "managed.$SETTINGS_RESTRICTION" true || problems+=("debug hook settings_set does not answer")
  poll 10 1 restriction_active "$SETTINGS_RESTRICTION" || problems+=("$SETTINGS_RESTRICTION not re-applied")
  settings_set show_missed_calls true || problems+=("debug hook settings_set does not answer")
  poll 10 1 call_log_fixed || problems+=("READ_CALL_LOG not POLICY_FIXED again")
  # An uninstall block added by a setting is lifted when the setting is reset (the key is gone: only a sweep knows).
  if package_installed "$SETTINGS_UNINSTALL_PACKAGE"; then
    settings_set uninstall_blocked.add "$SETTINGS_UNINSTALL_PACKAGE" || problems+=("debug hook settings_set does not answer")
    uninstall_blocked_has "$SETTINGS_UNINSTALL_PACKAGE" || problems+=("$SETTINGS_UNINSTALL_PACKAGE not blocked after adding it")
    # adb shell joins the arguments into one command line: an empty value must be quoted for the device's shell.
    settings_set uninstall_blocked.add "''" || problems+=("debug hook settings_set does not answer")
    local rc=0
    uninstall_blocked_has "$SETTINGS_UNINSTALL_PACKAGE" || rc=$?
    [[ $rc -eq 1 ]] || problems+=("$SETTINGS_UNINSTALL_PACKAGE still blocked after the reset (or list unreadable: $rc)")
    uninstall_blocked_has "$PACKAGE" || problems+=("own uninstall block missing")
  else
    uninstall_note=" (uninstall part skipped: $SETTINGS_UNINSTALL_PACKAGE missing)"
  fi
  hook settings_reset '^settings_reset: crash_escape ' || problems+=("debug hook settings_reset does not answer")
  restrictions_all_active || problems+=("restrictions missing after the reset: $(joined "$(missing_restrictions)")")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "$SETTINGS_RESTRICTION not managed: lifted, admin row NOT_MANAGED and no deviation, still lifted after install -r, back when managed; missed calls off: READ_CALL_LOG not POLICY_FIXED (also after the restart), fixed again when on; uninstall block of $SETTINGS_UNINSTALL_PACKAGE added and lifted by the sweep$uninstall_note"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

# Check 11e: the device values (docs/administration.md, "Device values"). The five system settings as "<namespace> <key>", in the
# order of DEVICE_VALUES_BEFORE. Their values as found before the first check are put back by the cleanup once the
# Device Owner is gone (with --keep they stay as the app set them).
readonly DEVICE_VALUE_KEYS=(
  "secure emergency_gesture_enabled" "secure incall_power_button_behavior"
  "system accelerometer_rotation" "system user_rotation" "system font_scale"
)

# Saves the emulator's device values (DEVICE_VALUES_BEFORE, "null" for a key that is not set). Before check 1a:
# provisioning gives the grants, and the app sets the values at once.
save_device_values() {
  local entry ns key value
  DEVICE_VALUES_BEFORE=()
  for entry in "${DEVICE_VALUE_KEYS[@]}"; do
    read -r ns key <<<"$entry"
    value=$(dev settings get "$ns" "$key") || return 1
    DEVICE_VALUES_BEFORE+=("$value")
  done
  SECURE_GRANT_BEFORE=0
  SETTINGS_OP_BEFORE=0
  write_secure_granted && SECURE_GRANT_BEFORE=1
  write_settings_allowed && SETTINGS_OP_BEFORE=1
  DEVICE_VALUES_SAVED=1
  info "Device values before the run: $(device_values_text); WRITE_SECURE_SETTINGS granted: $SECURE_GRANT_BEFORE," \
    "WRITE_SETTINGS allowed: $SETTINGS_OP_BEFORE"
}

# The current device values as "key=value ...".
device_values_text() {
  local entry ns key out=()
  for entry in "${DEVICE_VALUE_KEYS[@]}"; do
    read -r ns key <<<"$entry"
    out+=("$key=$(dev settings get "$ns" "$key")")
  done
  printf '%s\n' "${out[*]}"
}

# Puts the saved device values back ("null": the key is deleted) and takes back the grants the run gave (provisioning
# grants both). Only once the app no longer sets them (no Device Owner), or they would be set again at the next tick.
# Returns 1 if a value or a grant is not as saved afterwards.
restore_device_values() {
  [[ $DEVICE_VALUES_SAVED -eq 1 ]] || return 0
  local i ns key want ok=0
  if [[ $SECURE_GRANT_BEFORE -eq 0 ]]; then
    dev pm revoke "$PACKAGE" android.permission.WRITE_SECURE_SETTINGS >/dev/null || true
    ! write_secure_granted || ok=1
  else
    dev pm grant "$PACKAGE" android.permission.WRITE_SECURE_SETTINGS >/dev/null || true
    write_secure_granted || ok=1
  fi
  if [[ $SETTINGS_OP_BEFORE -eq 0 ]]; then
    dev appops set "$PACKAGE" WRITE_SETTINGS default >/dev/null || true
    ! write_settings_allowed || ok=1
  else
    dev appops set "$PACKAGE" WRITE_SETTINGS allow >/dev/null || true
    write_settings_allowed || ok=1
  fi
  for i in "${!DEVICE_VALUE_KEYS[@]}"; do
    read -r ns key <<<"${DEVICE_VALUE_KEYS[$i]}"
    want=${DEVICE_VALUES_BEFORE[$i]}
    if [[ $want == null ]]; then
      dev settings delete "$ns" "$key" >/dev/null || true
    else
      dev settings put "$ns" "$key" "$want" >/dev/null || true
    fi
    [[ $(dev settings get "$ns" "$key") == "$want" ]] || ok=1
  done
  [[ $ok -ne 0 ]] || DEVICE_VALUES_SAVED=0
  return "$ok"
}

# Value of system setting $2 in namespace $1 equals $3.
setting_is() {
  [[ $(dev settings get "$1" "$2") == "$3" ]]
}

# The four values as the app wants them with font_scale_percent=115.
device_values_wanted() {
  setting_is secure emergency_gesture_enabled 0 && setting_is secure incall_power_button_behavior 2 &&
    setting_is system accelerometer_rotation 0 && setting_is system user_rotation 0 &&
    [[ $(dev settings get system font_scale) == 1.15* ]]
}

# Read first, then matched: grep -q stopping early must not fail the pipe (pipefail).
write_secure_granted() {
  local out
  out=$(dev dumpsys package "$PACKAGE") || return 1
  grep -Fq 'android.permission.WRITE_SECURE_SETTINGS: granted=true' <<<"$out"
}

write_settings_allowed() {
  local out
  out=$(dev appops get "$PACKAGE" WRITE_SETTINGS) || return 1
  grep -Eq '^WRITE_SETTINGS: allow' <<<"$out"
}

# The state of device value $1 from the last `device_values` hook output (SET, DIFFERS, PERMISSION_MISSING, ...).
device_value_state() {
  awk -v id="$1" '$1 == "device_value:" && $2 == id { s = $3 } END { print s }' <<<"$HOOK_OUT"
}

# The admin area's indicator of device value $1 from the last `admin_status` hook output.
admin_device_value() {
  awk -v id="$1" '$1 == "admin_device_value:" && $2 == id { s = $3 } END { print s }' <<<"$HOOK_OUT"
}

# Every device value in state $1 (device_values hook); prints nothing on success, else what differs.
device_values_states_problems() {
  local want=$1 id state out=()
  hook device_values '^device_values: done' || {
    printf '%s\n' "debug hook device_values does not answer"
    return 0
  }
  for id in emergency_gesture power_button_ends_call auto_rotate font_scale; do
    state=$(device_value_state "$id")
    [[ $state == "$want" ]] || out+=("$id=$state")
  done
  [[ ${#out[@]} -eq 0 ]] || printf 'not %s: %s\n' "$want" "${out[*]}"
}

# The app (a new process if a revoke restarted it) and its guard run again.
app_and_guard_running() {
  [[ -n $(app_pid) ]] && guard_running
}

# The app keeps the four device values with the grants that provision.sh gave: set at once, set again after a change
# by hand (the guard's tick), left alone in maintenance mode, "permission missing" and untouched without the grants
# (nothing counted as a deviation), set again once granted. Never tests the SOS gesture itself: only the stored value.
check_device_values() {
  local name="11e Device values"
  skip_without_owner "$name" && return 0
  local problems=() p
  write_secure_granted || problems+=("provision.sh: WRITE_SECURE_SETTINGS not granted")
  write_settings_allowed || problems+=("provision.sh: WRITE_SETTINGS not allowed")
  # The font size is not managed by default: managed here, so all four are covered.
  settings_set font_scale_percent 115 || problems+=("debug hook settings_set does not answer")
  poll 15 1 device_values_wanted || problems+=("not set: $(device_values_text)")
  p=$(device_values_states_problems SET)
  [[ -z $p ]] || problems+=("$p")

  # Changed by hand in the phone's settings (the screen turned too): set again within a tick. Without the font size
  # first, which recreates the home screen (and so runs a pass of its own): only the guard's tick sets these. Each
  # put must succeed (perturb): the values were just verified as wanted, so a put that worked changed them, and
  # wanted values afterwards mean the app set them again.
  perturb settings put secure emergency_gesture_enabled 1 || true
  perturb settings put secure incall_power_button_behavior 1 || true
  perturb settings put system user_rotation 1 || true
  perturb settings put system accelerometer_rotation 1 || true
  poll "$GUARD_TIMEOUT" 2 device_values_wanted || problems+=("not set again by the tick after a change by hand: $(device_values_text)")
  perturb settings put system font_scale 1.0 || true
  poll "$GUARD_TIMEOUT" 2 device_values_wanted || problems+=("font size not set again after a change by hand: $(device_values_text)")

  # Maintenance mode: a change by hand stays (for more than a tick), shown as paused; set again when it ends.
  local maintenance="not checked"
  if hook start_maintenance '^start_maintenance: crash_escape '; then
    dev settings put system accelerometer_rotation 1 >/dev/null
    if holds_for 40 setting_is system accelerometer_rotation 1; then
      maintenance="left alone for 40 s"
    else
      problems+=("auto-rotate set back during maintenance mode")
    fi
    if hook admin_status '^admin_status: drift='; then
      [[ $(admin_device_value auto_rotate) == PAUSED_MAINTENANCE ]] ||
        problems+=("admin row auto_rotate in maintenance: $(admin_device_value auto_rotate)")
    else
      problems+=("debug hook admin_status does not answer")
    fi
    hook end_maintenance '^end_maintenance: crash_escape ' || problems+=("debug hook end_maintenance does not answer")
    poll 15 1 setting_is system accelerometer_rotation 0 || problems+=("auto-rotate not set again after maintenance mode")
  else
    problems+=("debug hook start_maintenance does not answer")
  fi

  # Without the grants: "permission missing", nothing written, no deviation. A revoke may restart the app.
  dev pm revoke "$PACKAGE" android.permission.WRITE_SECURE_SETTINGS >/dev/null || true
  dev appops set "$PACKAGE" WRITE_SETTINGS deny >/dev/null || true
  poll 30 1 app_and_guard_running || problems+=("app or guard not running after the revoke")
  dev settings put secure incall_power_button_behavior 1 >/dev/null
  dev settings put system accelerometer_rotation 1 >/dev/null
  holds_for 40 setting_is system accelerometer_rotation 1 || problems+=("auto-rotate written without WRITE_SETTINGS")
  setting_is secure incall_power_button_behavior 1 || problems+=("power button written without WRITE_SECURE_SETTINGS")
  p=$(device_values_states_problems PERMISSION_MISSING)
  [[ -z $p ]] || problems+=("$p")
  if hook admin_status '^admin_status: drift='; then
    [[ $(admin_device_value auto_rotate) == NOT_APPLICABLE ]] ||
      problems+=("admin row auto_rotate without the grant: $(admin_device_value auto_rotate)")
    [[ $(grep -E '^admin_status: drift=' <<<"$HOOK_OUT" | tail -n 1) != *DEVICE_VALUE* ]] ||
      problems+=("counted as a deviation without the grant")
  else
    problems+=("debug hook admin_status does not answer")
  fi
  # Granted again: set again within a tick.
  dev pm grant "$PACKAGE" android.permission.WRITE_SECURE_SETTINGS >/dev/null || true
  dev appops set "$PACKAGE" WRITE_SETTINGS allow >/dev/null || true
  poll "$GUARD_TIMEOUT" 2 device_values_wanted || problems+=("not set again after the grants: $(device_values_text)")

  # The font size back to "not managed" and to the emulator's own value for the checks that follow.
  local font=${DEVICE_VALUES_BEFORE[4]:-1.0}
  [[ $font != null ]] || font=1.0
  settings_set font_scale_percent 0 || problems+=("debug hook settings_set does not answer")
  dev settings put system font_scale "$font" >/dev/null || true
  # Longer than a tick of the guard, so at least one pass has seen it.
  holds_for 40 setting_is system font_scale "$font" ||
    problems+=("font size not left alone once not managed: $(dev settings get system font_scale)")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "SOS gesture 0, power button 2, auto-rotate 0/0, font 1.15 set; set again after changes by hand; maintenance: $maintenance, PAUSED_MAINTENANCE, set again at its end; without the grants PERMISSION_MISSING, nothing written for 40 s, no deviation; set again once granted"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

# Check 11c: export and import of the settings with the debug hook, which uses the admin area's text, parser and
# document code on a file in the app's external files directory (the system file picker itself is checked by hand).
SETTINGS_FILE_DIR="/sdcard/Android/data/$PACKAGE/files"

# Line of the last settings_import answer.
settings_import_line() {
  grep -E '^settings_import: ' <<<"$HOOK_OUT" | tail -n 1
}

# The stored settings as one line, "k=v k=v ..." (sorted, version included), from the settings_show hook; empty if
# the hook does not answer.
settings_now() {
  hook settings_show '^settings_show: ' || return 1
  grep -E '^settings_show: ' <<<"$HOOK_OUT" | tail -n 1 | sed -E 's/^settings_show: \[(.*)\]$/\1/'
}

# Number of SETTINGS_CHANGED events from an import in the event log (the events hook prints the whole ring).
import_events() {
  local since
  since=$(device_time) || return 1
  dev am broadcast -n "$DEBUG_RECEIVER" -a events >/dev/null || return 1
  sleep 2
  dev logcat -d -v raw -T "$since" -s ElderShellEvents:I | grep -cE ' SETTINGS_CHANGED x[0-9]+( \(first [^)]*\))? import: ' || true
}

check_settings_transfer() {
  local name="11c Settings export and import"
  # The settings schema of this build (SettingsCodec.SCHEMA_VERSION) and one above it.
  local schema newer_schema
  schema=$(sed -n 's/.*const val SCHEMA_VERSION = \([0-9]*\)L.*/\1/p' "$REPO_ROOT/app/src/main/kotlin/dev/eldershell/app/settings/SettingsCodec.kt")
  newer_schema=$((schema + 1))
  skip_without_owner "$name" && return 0
  local problems=() line content now before_events after_events file="acceptance-settings.txt" newer="acceptance-settings-newer.txt"
  local expected
  settings_set min_ring_volume_percent 50 || problems+=("debug hook settings_set does not answer")
  settings_set "managed.$SETTINGS_RESTRICTION" false || problems+=("debug hook settings_set does not answer")
  poll 10 1 restriction_lifted "$SETTINGS_RESTRICTION" || problems+=("$SETTINGS_RESTRICTION still active after unmanaging")
  if hook settings_export '^settings_export: ' --es file "$file"; then
    line=$(grep -E '^settings_export: ' <<<"$HOOK_OUT" | tail -n 1)
    [[ $line == *"ok=true partial=false"* ]] || problems+=("export: $line")
  else
    problems+=("debug hook settings_export does not answer")
  fi
  # Exactly the header and the changed values: nothing else (no PIN hash, salt, events or contacts) can be in it.
  content=$(dev cat "$SETTINGS_FILE_DIR/$file" | tr -d '\r')
  [[ $(head -n 1 <<<"$content") == "# ElderShell settings, app "*", schema $schema" ]] || problems+=("export header: $(head -n 1 <<<"$content")")
  expected=$(printf '%s\n' "managed.$SETTINGS_RESTRICTION=false" "min_ring_volume_percent=50" "schema_version=$schema")
  [[ $(tail -n +2 <<<"$content") == "$expected" ]] || problems+=("export lines: $(tail -n +2 <<<"$content" | tr '\n' ' ')")
  # Defaults plus a value the file does not have: the import must reset it (an import replaces the settings).
  hook settings_reset '^settings_reset: crash_escape ' || problems+=("debug hook settings_reset does not answer")
  settings_set low_battery_percent 30 || problems+=("debug hook settings_set does not answer")
  poll 10 1 restriction_active "$SETTINGS_RESTRICTION" || problems+=("$SETTINGS_RESTRICTION not active after the reset")
  if hook settings_import '^settings_import: ' --es file "$file"; then
    line=$(settings_import_line)
    [[ $line == "settings_import: ok "*"min_ring_volume_percent: 70 -> 50"* ]] || problems+=("import preview: $line")
    [[ $line == *"low_battery_percent: 30 -> 20"* ]] || problems+=("import preview does not reset the value missing in the file: $line")
    [[ $line == *"lowers=[managed.$SETTINGS_RESTRICTION]"* ]] || problems+=("import does not call out the restriction: $line")
    restriction_active "$SETTINGS_RESTRICTION" || problems+=("$SETTINGS_RESTRICTION lifted by the preview alone")
  else
    problems+=("debug hook settings_import does not answer")
  fi
  now=$(settings_now)
  [[ $now == "low_battery_percent=30 schema_version=$schema" ]] || problems+=("settings changed by the preview: $now")
  before_events=$(import_events)
  if hook settings_import '^settings_import: (applied|refused|unreadable|blocked)' --es file "$file" --ez apply true; then
    line=$(settings_import_line)
    [[ $line == "settings_import: applied result=DONE"* ]] || problems+=("import: $line")
  else
    problems+=("debug hook settings_import apply does not answer")
  fi
  now=$(settings_now)
  [[ $now == "managed.$SETTINGS_RESTRICTION=false min_ring_volume_percent=50 schema_version=$schema" ]] ||
    problems+=("settings after the import: $now")
  after_events=$(import_events)
  [[ $before_events =~ ^[0-9]+$ && $after_events =~ ^[0-9]+$ && $((after_events - before_events)) -eq 1 ]] ||
    problems+=("import events: $before_events before, $after_events after (expected one more)")
  poll 10 1 restriction_lifted "$SETTINGS_RESTRICTION" || problems+=("$SETTINGS_RESTRICTION still active after the import")
  # A file of a newer schema is refused as a whole and changes nothing.
  dev "printf '# ElderShell settings, app 99, schema $newer_schema\nschema_version=$newer_schema\nmin_ring_volume_percent=90\n' > $SETTINGS_FILE_DIR/$newer" >/dev/null
  if hook settings_import '^settings_import: ' --es file "$newer" --ez apply true; then
    line=$(settings_import_line)
    [[ $line == "settings_import: refused NEWER_SCHEMA $newer_schema"* ]] || problems+=("newer schema: $line")
  else
    problems+=("debug hook settings_import does not answer")
  fi
  now=$(settings_now)
  [[ $now == "managed.$SETTINGS_RESTRICTION=false min_ring_volume_percent=50 schema_version=$schema" ]] ||
    problems+=("settings changed by a refused file: $now")
  dev rm -f "$SETTINGS_FILE_DIR/$file" "$SETTINGS_FILE_DIR/$newer" >/dev/null || true
  hook settings_reset '^settings_reset: crash_escape ' || problems+=("debug hook settings_reset does not answer")
  restrictions_all_active || problems+=("restrictions missing after the reset: $(joined "$(missing_restrictions)")")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "exported exactly the header and the 3 changed lines, preview lists min_ring_volume_percent 70 -> 50 and low_battery_percent 30 -> 20, calls out managed.$SETTINGS_RESTRICTION and changes nothing, applied as one import event with the absent value back to default, schema $newer_schema refused with the settings unchanged"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

# Check 11d: after an ended call the home screen comes to the front (per-device setting, on by default); with the
# setting off it is not forced. Settings is in front before each call, so only the app can bring ElderShell back.
call_active() {
  [[ $(call_state) == 2 ]]
}

# The audio mode Telecom sets for a ringing SIM call.
audio_ringing() {
  [[ $(dev dumpsys audio) == *"Actual mode = MODE_RINGTONE"* ]]
}

# The audio mode Telecom sets for an active SIM call (what the app follows).
audio_in_call() {
  # Not "| grep -q": with pipefail the early exit of grep fails the pipeline (SIGPIPE in dumpsys).
  [[ $(dev dumpsys audio) == *"Actual mode = MODE_IN_CALL"* ]]
}

# Hangs the console call up (whatever state it is in) and waits until the phone is idle again.
hang_up() {
  adb_dev emu gsm cancel "$CALLER_NUMBER" >/dev/null 2>&1 || true
  poll 15 1 call_idle || return 1
  CALL_STARTED=0
}

# One incoming call from the console, answered and hung up there after a few seconds; $1 (optional) is a command
# run while the call is active. Returns 1 if a step fails,
# 2 if the modem reported the call but Telecom never took it up (audio mode not RINGTONE before the answer or not
# IN_CALL after it; seen once on the emulator as "Found no ringing call"). Every early return hangs up first, so
# no call is left running.
simulated_call_once() {
  CALL_STARTED=1
  if ! adb_dev emu gsm call "$CALLER_NUMBER" >/dev/null 2>&1; then
    hang_up || true
    return 1
  fi
  if ! poll 15 1 call_ringing; then
    hang_up || true
    return 1
  fi
  # Telecom must have the ringing call before it is answered: accepting it on the modem first loses it in Telecom.
  # Not taken up: hang up unanswered (a call that only rang does not count).
  if ! poll 10 1 audio_ringing; then
    hang_up || return 1
    return 2
  fi
  if ! adb_dev emu gsm accept "$CALLER_NUMBER" >/dev/null 2>&1 || ! poll 15 1 call_active; then
    hang_up || true
    return 1
  fi
  if ! poll 5 1 audio_in_call; then
    hang_up || return 1
    return 2
  fi
  if [[ -n ${1:-} ]] && ! "$1"; then
    hang_up || true
    return 1
  fi
  sleep 3
  hang_up || return 1
  return 0
}

# A simulated call that Telecom took up; one retry if it did not, with Settings in front again first. $1 as in
# simulated_call_once.
simulated_call() {
  local status=0
  simulated_call_once "$@" || status=$?
  if [[ $status -eq 2 ]]; then
    info "    (simulated call not taken up by Telecom, retrying once)"
    sleep 5
    dev input keyevent KEYCODE_WAKEUP >/dev/null || true
    dev am start -W -a android.settings.SETTINGS >/dev/null || true
    poll 10 1 settings_in_front || return 1
    status=0
    simulated_call_once "$@" || status=$?
  fi
  return "$status"
}

screen_asleep() {
  [[ $(dev dumpsys power) == *"mWakefulness=Asleep"* ]]
}

# Turns the screen off during the call (the in-call screen does not turn it on again by itself).
screen_off_now() {
  dev input keyevent KEYCODE_SLEEP >/dev/null || return 1
  poll 5 1 screen_asleep
}

keyguard_showing() {
  [[ $(dev dumpsys window) == *"isKeyguardShowing=true"* ]]
}

# The swipe lock screen (no PIN, pattern or password): on for one call of check 11d, then off again.
lock_screen_on() {
  LOCK_ENABLED=1
  dev locksettings set-disabled false >/dev/null || return 1
  [[ $(dev locksettings get-disabled) == false ]]
}

lock_screen_off() {
  dev locksettings set-disabled true >/dev/null || return 1
  [[ $(dev locksettings get-disabled) == true ]] || return 1
  LOCK_ENABLED=0
}

# Sum of the repeats of the RETURNED_HOME events (equal events are collapsed into one entry with a count); with $1
# only those whose detail is $1.
returned_home_events() {
  local since detail=${1:-}
  since=$(device_time) || return 1
  dev am broadcast -n "$DEBUG_RECEIVER" -a events >/dev/null || return 1
  sleep 2
  dev logcat -d -v raw -T "$since" -s ElderShellEvents:I | { grep -F " RETURNED_HOME x" || true; } |
    { if [[ -n $detail ]]; then grep -E " ${detail}\$" || true; else cat; fi; } |
    sed -n 's/.* RETURNED_HOME x\([0-9]*\) .*/\1/p' | awk '{ n += $1 } END { print n + 0 }'
}

# The guard's "return home" log lines since $1.
return_home_log() {
  dev logcat -d -v raw -T "$1" -s ElderShellGuard:I | grep -E '^return home: ' || true
}

# The screen goes off during a call over Settings; after the quiet period nothing may have been started (the return
# waits for the user). $1 the device time before the call, $2 a label. Adds to the caller's problems array.
deferred_call() {
  local since=$1 label=$2 log
  dev input keyevent KEYCODE_WAKEUP >/dev/null || true
  dev wm dismiss-keyguard >/dev/null || true
  dev am start -W -a android.settings.SETTINGS >/dev/null || true
  if ! poll 10 1 settings_in_front; then
    problems+=("$label: precondition: Settings not in front: $(focused_window)")
    return 0
  fi
  if ! simulated_call screen_off_now; then
    problems+=("$label: the simulated call with the screen off failed (mCallState $(call_state))")
    return 0
  fi
  # Past the quiet period (2.5 s) with the screen still off.
  sleep 5
  screen_asleep || problems+=("$label: the screen came on by itself")
  log=$(return_home_log "$since")
  if grep -q '^return home: home screen started' <<<"$log"; then
    problems+=("$label: started while the screen was off: $(tr '\n' ';' <<<"$log")")
  fi
}

# Wakes the screen; succeeds once it is on (KEYCODE_WAKEUP is ignored now and then right after a key event).
wake_screen() {
  dev input keyevent KEYCODE_WAKEUP >/dev/null || return 1
  ! screen_asleep
}

check_return_home() {
  local name="11d Home screen after a call"
  skip_without_owner "$name" && return 0
  local problems=() since before after log
  dev input keyevent KEYCODE_WAKEUP >/dev/null || true
  dev wm dismiss-keyguard >/dev/null || true
  before=$(returned_home_events)
  # On (the default).
  since=$(device_time) || since=""
  dev am start -W -a android.settings.SETTINGS >/dev/null || true
  if ! poll 10 1 settings_in_front; then
    problems+=("precondition: Settings not in front: $(focused_window)")
  elif ! simulated_call; then
    problems+=("setting on: the simulated call failed (mCallState $(call_state))")
  else
    { poll 15 1 home_in_front && holds_for 3 home_in_front; } ||
      problems+=("setting on: ElderShell not in front after the call: $(focused_window)")
  fi
  log=$(return_home_log "${since:-1}")
  grep -q '^return home: home screen started$' <<<"$log" || problems+=("setting on: no start logged: $(tr '\n' ';' <<<"$log")")
  after=$(returned_home_events)
  [[ $before =~ ^[0-9]+$ && $after =~ ^[0-9]+$ && $((after - before)) -eq 1 ]] ||
    problems+=("RETURNED_HOME events: $before before, $after after (expected one more)")
  # Deferred: the screen goes off during the call, so the return waits for the screen to come on (no lock screen).
  before=$(returned_home_events after_call_deferred)
  since=$(device_time) || since=1
  deferred_call "$since" "deferred"
  log=$(return_home_log "$since")
  grep -q '^return home: deferred until the user is present (screen_off)' <<<"$log" ||
    problems+=("deferred: not deferred: $(tr '\n' ';' <<<"$log")")
  poll 10 1 wake_screen || problems+=("deferred: the screen does not wake")
  { poll 15 1 home_in_front && holds_for 3 home_in_front; } ||
    problems+=("deferred: ElderShell not in front after the screen came on: $(focused_window)")
  log=$(return_home_log "$since")
  grep -q '^return home: user present (user_present)' <<<"$log" &&
    grep -q '^return home: home screen started (deferred)' <<<"$log" ||
    problems+=("deferred: no deferred start at user present: $(tr '\n' ';' <<<"$log")")
  after=$(returned_home_events after_call_deferred)
  [[ $before =~ ^[0-9]+$ && $after =~ ^[0-9]+$ && $((after - before)) -eq 1 ]] ||
    problems+=("deferred: RETURNED_HOME after_call_deferred events: $before before, $after after (expected one more)")
  # Deferred with the swipe lock screen: the screen coming on is not enough, dismissing the lock screen is.
  if ! lock_screen_on; then
    problems+=("keyguard: the swipe lock screen could not be turned on")
  else
    since=$(device_time) || since=1
    deferred_call "$since" "keyguard"
    poll 10 1 wake_screen || problems+=("keyguard: the screen does not wake")
    if ! poll 10 1 keyguard_showing; then
      problems+=("keyguard: no lock screen after waking")
    else
      holds_for 3 keyguard_showing || problems+=("keyguard: the lock screen went away by itself")
      log=$(return_home_log "$since")
      grep -q '^return home: home screen started' <<<"$log" &&
        problems+=("keyguard: started over the lock screen: $(tr '\n' ';' <<<"$log")")
      dev wm dismiss-keyguard >/dev/null || true
      { poll 15 1 home_in_front && holds_for 3 home_in_front; } ||
        problems+=("keyguard: ElderShell not in front after the unlock: $(focused_window)")
      log=$(return_home_log "$since")
      grep -q '^return home: user present (user_present)' <<<"$log" &&
        grep -q '^return home: home screen started (deferred)' <<<"$log" ||
        problems+=("keyguard: no deferred start at the unlock: $(tr '\n' ';' <<<"$log")")
    fi
    lock_screen_off || problems+=("keyguard: the swipe lock screen could not be turned off again")
    dev input keyevent KEYCODE_WAKEUP >/dev/null || true
    dev wm dismiss-keyguard >/dev/null || true
  fi
  # Off.
  settings_set return_home_after_call false || problems+=("debug hook settings_set does not answer")
  since=$(device_time) || since=""
  dev am start -W -a android.settings.SETTINGS >/dev/null || true
  if ! poll 10 1 settings_in_front; then
    problems+=("precondition: Settings not in front: $(focused_window)")
  elif ! simulated_call; then
    problems+=("setting off: the simulated call failed (mCallState $(call_state))")
  else
    # First the dialer's "call ended" screen closes; then longer than the quiet period (2.5 s) and the arrival check
    # (5 s) together.
    { poll 10 1 settings_in_front && holds_for 10 settings_in_front; } ||
      problems+=("setting off: Settings not in front after the call: $(focused_window)")
  fi
  log=$(return_home_log "${since:-1}")
  grep -q '^return home: skipped (setting_off)' <<<"$log" || problems+=("setting off: not skipped as off: $(tr '\n' ';' <<<"$log")")
  # Off, with the screen off during the call: nothing is deferred, waking shows Settings.
  since=$(device_time) || since=1
  deferred_call "$since" "setting off, screen off"
  poll 10 1 wake_screen || problems+=("setting off, screen off: the screen does not wake")
  { poll 10 1 settings_in_front && holds_for 5 settings_in_front; } ||
    problems+=("setting off, screen off: Settings not in front after waking: $(focused_window)")
  log=$(return_home_log "$since")
  { grep -q '^return home: skipped (setting_off)' <<<"$log" && ! grep -q '^return home: deferred' <<<"$log"; } ||
    problems+=("setting off, screen off: not skipped as off: $(tr '\n' ';' <<<"$log")")
  settings_set return_home_after_call true || problems+=("debug hook settings_set does not answer")
  dev input keyevent KEYCODE_HOME >/dev/null || true
  poll 10 1 home_in_front || problems+=("ElderShell not in front after HOME: $(focused_window)")
  is_owner || problems+=("Device Owner gone")
  restrictions_all_active || problems+=("restrictions missing: $(joined "$(missing_restrictions)")")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "answered and ended a simulated call over Settings: ElderShell in front afterwards with one RETURNED_HOME event; screen off during the call: nothing while off, ElderShell in front when the screen came on (one after_call_deferred event); with the swipe lock screen: nothing on waking, ElderShell in front after dismissing it; with return_home_after_call=false Settings stays in front, also after a call with the screen off (skipped as setting_off)"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

# ---------------------------------------------------------------------------------------------------------------
# Self-update (checks 12a, 12m and 12b): a local stand-in for the GitHub Releases API (scripts/UpdateTestServer.java) on
# the host, reached from the emulator through adb reverse; the debug build's update seam points the updater at it.

UHOOK_TIMEOUT=20

# Like hook, for the update receiver (tag ElderShellUpdate). Waits up to UHOOK_TIMEOUT seconds.
uhook() {
  local action=$1
  HOOK_UNTIL=$2
  shift 2
  HOOK_OUT=""
  HOOK_SINCE=$(device_time) || return 1
  dev am broadcast -n "$UPDATE_RECEIVER" -a "$action" "$@" >/dev/null || return 1
  poll "$UHOOK_TIMEOUT" 1 uhook_read
}

uhook_read() {
  HOOK_OUT=$(dev logcat -d -v raw -T "$HOOK_SINCE" -s ElderShellUpdate:I | grep -v '^--------- ' || true)
  grep -Eq "$HOOK_UNTIL" <<<"$HOOK_OUT"
}

installed_code() {
  dev dumpsys package "$PACKAGE" | sed -n 's/^ *versionCode=\([0-9]*\).*/\1/p' | head -n 1
}

installed_is() {
  [[ $(installed_code) == "$1" ]]
}

# versionCode of an APK file (aapt2 badging).
apk_code() {
  local aapt2
  aapt2=$(find_build_tool aapt2) || return 1
  timeout -k 5 120 "$aapt2" dump badging "$1" 2>/dev/null | sed -n "s/^package: .* versionCode='\([0-9]*\)'.*/\1/p"
}

# Prepares, once, in WORK_DIR: n.apk (the provisioned APK, for the restore), n1.apk (N+1: --update-apk, or built here
# with -Peldershell.versionCode and debugTestOnly=false, since Android refuses testOnly APKs in an app's install
# session) and wrong-key.apk (n1.apk signed again with a throwaway key made in WORK_DIR). Sets UPDATE_PREP_ERROR.
UPDATE_PREPARED=0
UPDATE_PREP_ERROR=""
N_CODE=""
N1_CODE=""
# Puts the default debug APK back as it was before the N+1 build (or removes the build's one if there was none).
restore_default_apk() {
  [[ $DEFAULT_APK_SWAPPED -eq 1 ]] || return 0
  if [[ -f $WORK_DIR/default-before.apk ]]; then
    cp -- "$WORK_DIR/default-before.apk" "$DEFAULT_APK" || info "WARNING: $DEFAULT_APK could not be restored"
  else
    rm -f -- "$DEFAULT_APK"
  fi
  DEFAULT_APK_SWAPPED=0
}

prepare_update_apks() {
  if [[ $UPDATE_PREPARED -eq 1 ]]; then
    [[ -z $UPDATE_PREP_ERROR ]]
    return
  fi
  UPDATE_PREPARED=1
  N_CODE=$(installed_code)
  if [[ -z $N_CODE ]]; then
    UPDATE_PREP_ERROR="installed versionCode not readable"
    return 1
  fi
  cp -- "$APK" "$WORK_DIR/n.apk"
  RESTORE_APK="$WORK_DIR/n.apk"
  if [[ -n $UPDATE_APK ]]; then
    cp -- "$UPDATE_APK" "$WORK_DIR/n1.apk"
  else
    # The build writes N+1 (not testOnly: a Device Owner set with it could not be removed) over the default debug
    # APK. Whatever was there before is put back afterwards, also when the build fails.
    local built=0
    DEFAULT_APK="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
    rm -f -- "$WORK_DIR/default-before.apk"
    if [[ -f $DEFAULT_APK ]]; then cp -- "$DEFAULT_APK" "$WORK_DIR/default-before.apk"; fi
    DEFAULT_APK_SWAPPED=1
    info "      (building N+1 = $((N_CODE + 1)) with Gradle ...)"
    # Its own process group and no daemon, so that a signal's cleanup can stop the whole build before it puts the
    # default APK back (a daemon would go on writing it).
    (cd "$REPO_ROOT" && exec setsid ./gradlew --no-daemon -q assembleDebug \
      "-Peldershell.versionCode=$((N_CODE + 1))" -Peldershell.debugTestOnly=false) \
      >"$WORK_DIR/build-n1.log" 2>&1 </dev/null &
    # One command: a signal's cleanup (run between commands) never sees the PID without its start time.
    BUILD_START=$(proc_start "$!") BUILD_PID=$!
    local build_status=0
    wait "$BUILD_PID" || build_status=$?
    # Reaped: from here on a signal's cleanup must not signal its PID or group any more.
    BUILD_PID=""
    BUILD_START=""
    if [[ $build_status -eq 0 ]]; then
      cp -- "$DEFAULT_APK" "$WORK_DIR/n1.apk" && built=1
    fi
    restore_default_apk
    if [[ $built -eq 0 ]]; then
      UPDATE_PREP_ERROR="building N+1 failed: $(tail -n 3 "$WORK_DIR/build-n1.log" | tr '\n' ' ')"
      return 1
    fi
  fi
  N1_CODE=$(apk_code "$WORK_DIR/n1.apk")
  if [[ -z $N1_CODE || $N1_CODE -le $N_CODE ]]; then
    UPDATE_PREP_ERROR="the update APK's versionCode (${N1_CODE:-unreadable}) is not above the installed $N_CODE"
    return 1
  fi
  local apksigner
  apksigner=$(find_build_tool apksigner) || {
    UPDATE_PREP_ERROR="apksigner not found"
    return 1
  }
  if ! timeout -k 5 120 keytool -genkeypair -keystore "$WORK_DIR/throwaway.p12" -storetype PKCS12 -storepass throwaway \
    -keypass throwaway -alias throwaway -keyalg RSA -keysize 2048 -validity 2 \
    -dname "CN=ElderShell acceptance throwaway key" >/dev/null 2>&1 ||
    ! timeout -k 5 120 "$apksigner" sign --ks "$WORK_DIR/throwaway.p12" --ks-pass pass:throwaway --key-pass pass:throwaway \
      --out "$WORK_DIR/wrong-key.apk" "$WORK_DIR/n1.apk" >/dev/null 2>&1; then
    UPDATE_PREP_ERROR="the wrongly signed APK could not be made"
    return 1
  fi
}

# Serves $1 as the release eldershell-$2.apk (with a checksum file) on 127.0.0.1:UPDATE_PORT.
start_update_server() {
  stop_update_server
  : >"$WORK_DIR/server.log"
  java "$SCRIPT_DIR/UpdateTestServer.java" --port "$UPDATE_PORT" --apk "$1" --code "$2" --checksum \
    >"$WORK_DIR/server.log" 2>&1 </dev/null &
  UPDATE_SERVER_PID=$!
  poll 60 1 grep -q '^listening' "$WORK_DIR/server.log"
}

stop_update_server() {
  if [[ -n $UPDATE_SERVER_PID ]]; then
    kill "$UPDATE_SERVER_PID" 2>/dev/null || true
    wait "$UPDATE_SERVER_PID" 2>/dev/null || true
    UPDATE_SERVER_PID=""
  fi
}

# Points the app at the test server with fresh update state. Returns 1 if a hook does not answer.
use_update_server() {
  if [[ $UPDATE_REVERSED -eq 0 ]]; then
    adb_dev reverse "tcp:$UPDATE_PORT" "tcp:$UPDATE_PORT" >/dev/null || return 1
    UPDATE_REVERSED=1
  fi
  UPDATE_TOUCHED=1
  uhook update_reset '^update_reset: done' &&
    uhook update_base_url '^update_base_url: ok=true' --es url "http://127.0.0.1:$UPDATE_PORT"
}

# "Update now" for versionCode $1, like the admin area. A call that ended less than 5 minutes ago (check 11d), or an
# app process that has watched calls for less than 5 minutes, holds it back: then it asks again every 20 s, for up
# to 7 minutes. Leaves the last outcome in UPDATE_OUTCOME (empty if
# the hook did not answer, which also happens when the install replaced the process before it could log).
UPDATE_OUTCOME=""
update_now_until_quiet() {
  local deadline=$((SECONDS + 420))
  while true; do
    UPDATE_OUTCOME=""
    UHOOK_TIMEOUT=180 uhook update_now '^update_now: code=' --el code "$1" || return 0
    UPDATE_OUTCOME=$(grep -E '^update_now: code=' <<<"$HOOK_OUT" | tail -n 1 | sed -E 's/^update_now: code=[0-9]+ //')
    case $UPDATE_OUTCOME in
      *"kind=BLOCKED, reason=call_recent"* | *"kind=BLOCKED, reason=call_active"*) ;;
      *"kind=BLOCKED, reason=call_unknown"*) ;;
      *) return 0 ;;
    esac
    [[ $SECONDS -lt $deadline ]] || return 0
    sleep 20
  done
}

# Empties the event log, so the update events of an earlier check or run do not count.
clear_events() {
  dev am broadcast -n "$DEBUG_RECEIVER" -a events_clear >/dev/null || return 1
  sleep 1
}

# The update events in the log (the events hook writes the whole ring to logcat).
update_events() {
  local since
  since=$(device_time) || return 1
  dev am broadcast -n "$DEBUG_RECEIVER" -a events >/dev/null || return 1
  sleep 2
  dev logcat -d -v raw -T "$since" -s ElderShellEvents:I | grep -oE ' UPDATE_[A-Z_]+ x[0-9]+ .*' | sort -u || true
}

check_update_wrong_key() {
  local name="12a Self-update refuses another key"
  skip_without_owner "$name" && return 0
  if ! prepare_update_apks; then
    record FAIL "$name" "$UPDATE_PREP_ERROR"
    return 0
  fi
  if ! start_update_server "$WORK_DIR/wrong-key.apk" "$N1_CODE"; then
    record FAIL "$name" "test server does not start: $(tail -n 2 "$WORK_DIR/server.log" | tr '\n' ' ')"
    return 0
  fi
  if ! use_update_server; then
    record FAIL "$name" "debug hook update_reset/update_base_url does not answer"
    return 0
  fi
  clear_events || true
  OLD_PID=$(app_pid)
  update_now_until_quiet "$N1_CODE"
  local problems=() events
  [[ $UPDATE_OUTCOME == *"kind=FAILED, reason=verify_signer"* ]] || problems+=("outcome: ${UPDATE_OUTCOME:-no answer}")
  installed_is "$N_CODE" || problems+=("versionCode is $(installed_code), not $N_CODE")
  [[ $(app_pid) == "$OLD_PID" ]] || problems+=("the app process changed")
  local enforced_out
  enforced_out=$(enforced_problems) || problems+=("$enforced_out")
  grep -q '^GET /cdn/eldershell-' "$WORK_DIR/server.log" || problems+=("the APK was never downloaded")
  events=$(update_events)
  grep -qE "UPDATE_VERIFY_FAILED x[0-9]+( \\(first [^)]*\\))? $N1_CODE signer" <<<"$events" || problems+=("no event UPDATE_VERIFY_FAILED $N1_CODE signer")
  ! grep -q 'UPDATE_INSTALL_STARTED' <<<"$events" || problems+=("an install was started")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "N+1 ($N1_CODE) with a throwaway key: downloaded, refused (verify_signer), still $N_CODE, same process, owner, 8 restrictions, HOME, guard; event UPDATE_VERIFY_FAILED"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

# What the app's "Only over Wi-Fi" rule says now (debug hook update_network): "null" (traffic may start) or the
# reason id. Fails if the hook does not answer.
network_problem() {
  uhook update_network '^update_network: problem=' || return 1
  grep -E '^update_network: problem=' <<<"$HOOK_OUT" | tail -n 1 | sed -E 's/^update_network: problem=([^ ]*).*$/\1/'
}

network_problem_is() {
  [[ $(network_problem) == "$1" ]]
}

# The network requirement of the update job (id 3701) as dumpsys jobscheduler shows it; empty without the job.
update_job_network() {
  dev dumpsys jobscheduler |
    awk '/^  JOB #[^/ ]+\/3701: .*dev\.eldershell\.app\//{f=1; next} /^  JOB #/{f=0} f && !p && /Network type:/{print; p=1}'
}

update_job_unmetered() {
  [[ $(update_job_network) == *NOT_METERED* ]]
}

update_job_any_network() {
  local network
  network=$(update_job_network)
  [[ -n $network && $network != *NOT_METERED* ]]
}

# Sets the metered override of the saved Wi-Fi network WIFI_ID (true, false or undefined) and checks that it is
# stored. The Device Owner's no_config_wifi keeps it from being stored: maintenance mode must be on. The id goes
# quoted through the device's shell.
set_wifi_metered() {
  local want=$1 quoted
  [[ $want != undefined ]] || want=none
  printf -v quoted '%q' "$WIFI_ID"
  [[ $(dev cmd netpolicy set metered-network "$quoted" "$1") != *rror* ]] || return 1
  poll 10 1 wifi_metered_is "$want"
}

wifi_metered_is() {
  local list
  list=$(dev cmd netpolicy list wifi-networks)
  grep -qxF "$WIFI_ID;$1" <<<"$list"
}

# Puts the earlier metered state of WIFI_ID back (nothing to do if it was not changed). With the Device Owner, in
# maintenance mode once the restrictions are lifted (the caller ends it).
restore_wifi_metered() {
  [[ $METERED_TOUCHED -eq 1 ]] || return 0
  if is_owner; then
    hook start_maintenance '^start_maintenance: crash_escape ' || true
    poll 10 1 restrictions_all_lifted || true
  fi
  set_wifi_metered "$WIFI_METERED_BEFORE" || return 1
  METERED_TOUCHED=0
}

# The first saved Wi-Fi network as "id;metered" (cmd netpolicy list wifi-networks); empty without one.
first_wifi_network() {
  local list
  list=$(dev cmd netpolicy list wifi-networks)
  printf '%s\n' "${list%%$'\n'*}"
}

# "Only over Wi-Fi" (default on): the update job waits for an unmetered network, and a run on a metered one makes no
# request at all. The emulator's Wi-Fi is unmetered; for this check it is marked metered (cmd netpolicy, in maintenance
# mode: the Device Owner's no_config_wifi keeps the mark from being stored otherwise) and then put back. The runs
# themselves go outside maintenance mode, so only the network holds them back. Check 12b afterwards runs on the
# unmetered Wi-Fi again.
check_update_waits_for_wifi() {
  local name="12m Self-update waits for Wi-Fi"
  skip_without_owner "$name" && return 0
  if ! prepare_update_apks; then
    record FAIL "$name" "$UPDATE_PREP_ERROR"
    return 0
  fi
  if ! start_update_server "$WORK_DIR/n1.apk" "$N1_CODE"; then
    record FAIL "$name" "test server does not start: $(tail -n 2 "$WORK_DIR/server.log" | tr '\n' ' ')"
    return 0
  fi
  if ! use_update_server; then
    record FAIL "$name" "debug hook update_reset/update_base_url does not answer"
    return 0
  fi
  local problems=() line outcome gets events
  # Preconditions first, before anything is changed: a SKIP here hides no recorded problem.
  if ! network_problem_is null; then
    record SKIP "$name" "the app does not see the emulator's network as unmetered: $(network_problem || echo no answer)"
    return 0
  fi
  line=$(first_wifi_network)
  WIFI_ID=${line%;*}
  WIFI_METERED_BEFORE=${line##*;}
  [[ $WIFI_METERED_BEFORE != none ]] || WIFI_METERED_BEFORE=undefined
  if [[ -z $WIFI_ID || $line != *";"* ]]; then
    record SKIP "$name" "no saved Wi-Fi network to mark as metered ('$line')"
    return 0
  fi
  # With a source set, a settings change schedules the job again with the setting's network requirement.
  settings_set only_unmetered_network false || problems+=("debug hook settings_set does not answer")
  poll 15 1 update_job_any_network || problems+=("update job with only_unmetered_network=false: '$(update_job_network)'")
  settings_set only_unmetered_network true || problems+=("debug hook settings_set does not answer")
  poll 15 1 update_job_unmetered || problems+=("update job with the default (on): '$(update_job_network)'")
  if ! hook start_maintenance '^start_maintenance: crash_escape ' || ! poll 10 1 restrictions_all_lifted; then
    problems+=("maintenance mode does not lift the restrictions")
    hook end_maintenance '^end_maintenance: crash_escape ' || true
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
    return 0
  fi
  METERED_TOUCHED=1
  local stored=1
  set_wifi_metered true || stored=0
  # The mark stays stored after maintenance mode; the runs below go with every restriction in place.
  hook end_maintenance '^end_maintenance: crash_escape ' || problems+=("debug hook end_maintenance does not answer")
  poll 10 1 restrictions_all_active || problems+=("restrictions not back after maintenance mode")
  if [[ $stored -eq 0 ]]; then
    problems+=("cmd netpolicy set metered-network $WIFI_ID true not stored: $(dev cmd netpolicy list wifi-networks | tr '\n' ' ')")
  elif ! poll 30 2 network_problem_is no_unmetered_network; then
    problems+=("the app does not see the metered Wi-Fi: $(network_problem || echo no answer)")
  else
    clear_events || true
    gets=$(grep -c '^GET ' "$WORK_DIR/server.log" || true)
    UHOOK_TIMEOUT=60 uhook update_now '^update_now: code=' --el code "$N1_CODE" || true
    outcome=$(grep -E '^update_now: code=' <<<"$HOOK_OUT" | tail -n 1)
    [[ $outcome == *"kind=BLOCKED, reason=no_unmetered_network"* ]] || problems+=("update_now: ${outcome:-no answer}")
    UHOOK_TIMEOUT=60 uhook update_check '^update_check: ' || true
    outcome=$(grep -E '^update_check: ' <<<"$HOOK_OUT" | tail -n 1)
    [[ $outcome == *"kind=BLOCKED, reason=no_unmetered_network"* ]] || problems+=("update_check: ${outcome:-no answer}")
    [[ $(grep -c '^GET ' "$WORK_DIR/server.log" || true) == "$gets" ]] || problems+=("requests to the server over the metered network")
    installed_is "$N_CODE" || problems+=("versionCode is $(installed_code), not $N_CODE")
    events=$(update_events)
    [[ -z $events ]] || problems+=("update events: $(tr '\n' ' ' <<<"$events")")
    # "Update now" confirmed over mobile data: that one run may use it. Code 0 is never the available version, so
    # it checks and installs nothing (the download itself is check 12b's).
    UHOOK_TIMEOUT=60 uhook update_now '^update_now: code=' --el code 0 --ez metered true || true
    outcome=$(grep -E '^update_now: code=' <<<"$HOOK_OUT" | tail -n 1)
    [[ $outcome == *"kind=REFUSED, reason=changed"* ]] || problems+=("update_now metered: ${outcome:-no answer}")
    [[ $(grep -c '^GET /repos/' "$WORK_DIR/server.log" || true) -ge 1 ]] || problems+=("no check with the allowance")
    # The allowance was for that one run: the next one without it waits again and fetches nothing.
    gets=$(grep -c '^GET ' "$WORK_DIR/server.log" || true)
    UHOOK_TIMEOUT=60 uhook update_now '^update_now: code=' --el code "$N1_CODE" || true
    outcome=$(grep -E '^update_now: code=' <<<"$HOOK_OUT" | tail -n 1)
    [[ $outcome == *"kind=BLOCKED, reason=no_unmetered_network"* ]] || problems+=("update_now after the allowance: ${outcome:-no answer}")
    [[ $(grep -c '^GET ' "$WORK_DIR/server.log" || true) == "$gets" ]] || problems+=("requests after the allowance")
    installed_is "$N_CODE" || problems+=("versionCode after the allowance is $(installed_code), not $N_CODE")
  fi
  restore_wifi_metered || problems+=("the metered state of $WIFI_ID was not restored")
  hook end_maintenance '^end_maintenance: crash_escape ' || problems+=("debug hook end_maintenance does not answer")
  poll 10 1 restrictions_all_active || problems+=("restrictions not back after maintenance mode")
  poll 30 2 network_problem_is null || problems+=("the app does not see the unmetered Wi-Fi again: $(network_problem || echo no answer)")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "job 3701 follows only_unmetered_network (any network / NOT_METERED); Wi-Fi $WIFI_ID marked metered: update_now and update_check BLOCKED no_unmetered_network, no request, no update event, still $N_CODE; update_now with the metered allowance checks, the next one without it is BLOCKED again with no request; metered override restored ($WIFI_METERED_BEFORE), unmetered again"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

check_update_self() {
  local name="12b Self-update N -> N+1"
  skip_without_owner "$name" && return 0
  if ! prepare_update_apks; then
    record FAIL "$name" "$UPDATE_PREP_ERROR"
    return 0
  fi
  if ! start_update_server "$WORK_DIR/n1.apk" "$N1_CODE"; then
    record FAIL "$name" "test server does not start: $(tail -n 2 "$WORK_DIR/server.log" | tr '\n' ' ')"
    return 0
  fi
  # Fresh state: the refused attempt of 12a would otherwise wait for a new check.
  if ! use_update_server; then
    record FAIL "$name" "debug hook update_reset/update_base_url does not answer"
    return 0
  fi
  clear_events || true
  OLD_PID=$(app_pid)
  local since
  since=$(device_time) || since=""
  update_now_until_quiet "$N1_CODE"
  local problems=()
  # COMMITTED, or no answer because the new version replaced the process first.
  [[ -z $UPDATE_OUTCOME || $UPDATE_OUTCOME == *"kind=COMMITTED"* ]] || problems+=("outcome: $UPDATE_OUTCOME")
  if ! poll 120 2 installed_is "$N1_CODE"; then
    problems+=("versionCode is $(installed_code), not $N1_CODE")
  elif ! poll 60 2 app_restarted; then
    problems+=("$(enforced_problems)")
  fi
  local replaced=0 status_ok=0 events
  if [[ -n $since ]]; then
    replaced=$(dev logcat -d -v raw -T "$since" -s ElderShellGuard:I | grep -c 'MY_PACKAGE_REPLACED' || true)
    status_ok=$(dev logcat -d -v raw -T "$since" -s ElderShellUpdate:I | grep -c '^install status session=[0-9]* status=0' || true)
  fi
  [[ $replaced -ge 1 ]] || problems+=("no MY_PACKAGE_REPLACED")
  [[ $status_ok -ge 1 ]] || problems+=("no install status 0 in the new process")
  app_policies_untouched || problems+=("app hidden or notifications denied: $(app_policies_left)")
  events=$(update_events)
  local kind
  for kind in UPDATE_DOWNLOAD_STARTED UPDATE_INSTALL_STARTED UPDATE_INSTALLED; do
    grep -qE "$kind x[0-9]+( \\(first [^)]*\\))? $N1_CODE" <<<"$events" || problems+=("no event $kind $N1_CODE")
  done
  ! grep '^GET ' "$WORK_DIR/server.log" | grep -qv ' ua=ElderShell-Updater$' || problems+=("a request with another User-Agent")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "update_now $N_CODE -> $N1_CODE: silent install, new process (MY_PACKAGE_REPLACED: $replaced, status 0), owner, 8 restrictions, HOME, guard; events DOWNLOAD_STARTED, INSTALL_STARTED, INSTALLED"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

# ---------------------------------------------------------------------------------------------------------------
# Automatic report (check 12r): a local stand-in for the Telegram Bot API (scripts/TelegramTestServer.java) on the
# host, reached from the emulator through adb reverse; the debug hooks of DebugReportReceiver point the target at it,
# save test credentials, switch the reports and start runs.

RHOOK_TIMEOUT=20
# Device time from which the report's own log lines (report run, report check) count.
REPORT_SINCE=""

# Like hook, for the report receiver (tag ElderShellReport). Waits up to RHOOK_TIMEOUT seconds.
rhook() {
  local action=$1
  HOOK_UNTIL=$2
  shift 2
  HOOK_OUT=""
  HOOK_SINCE=$(device_time) || return 1
  dev am broadcast -n "$REPORT_RECEIVER" -a "$action" "$@" >/dev/null || return 1
  poll "$RHOOK_TIMEOUT" 1 rhook_read
}

rhook_read() {
  HOOK_OUT=$(dev logcat -d -v raw -T "$HOOK_SINCE" -s ElderShellReport:I | grep -v '^--------- ' || true)
  grep -Eq "$HOOK_UNTIL" <<<"$HOOK_OUT"
}

# The last line of the hook output that starts with "debug $1: ".
rhook_line() {
  grep -E "^debug $1: " <<<"$HOOK_OUT" | tail -n 1
}

start_report_server() {
  stop_report_server
  : >"$WORK_DIR/telegram.log"
  java "$SCRIPT_DIR/TelegramTestServer.java" --port "$REPORT_PORT" --token "$REPORT_TOKEN" --chat "$REPORT_CHAT" \
    >"$WORK_DIR/telegram.log" 2>&1 </dev/null &
  REPORT_SERVER_PID=$!
  poll 60 1 grep -q '^listening' "$WORK_DIR/telegram.log"
}

stop_report_server() {
  if [[ -n $REPORT_SERVER_PID ]]; then
    kill "$REPORT_SERVER_PID" 2>/dev/null || true
    wait "$REPORT_SERVER_PID" 2>/dev/null || true
    REPORT_SERVER_PID=""
  fi
}

# GET $1 (path and query) from the test server on the host; prints the answer's body. Plain bash, no HTTP client.
report_server_get() {
  local fd reply
  { exec {fd}<>"/dev/tcp/127.0.0.1/$REPORT_PORT"; } 2>/dev/null || return 1
  printf 'GET %s HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n' "$1" >&"$fd"
  reply=$(timeout 5 cat <&"$fd" | tr -d '\r')
  exec {fd}>&-
  [[ $reply == "HTTP/1."?" 200"* ]] || return 1
  sed '1,/^$/d' <<<"$reply"
}

# Sets the server's answer mode ("ok", "401", "429&retry=300", ...).
report_server_mode() {
  [[ $(report_server_get "/mode?m=$1") == "mode="* ]]
}

# All Bot API requests the server has had ("total=<n>" of /count); empty and status 1 if it does not answer.
report_requests() {
  local body n
  body=$(report_server_get /count) || return 1
  n=$(sed -n 's/.* total=\([0-9]*\).*/\1/p' <<<"$body")
  [[ $n =~ ^[0-9]+$ ]] || return 1
  printf '%s\n' "$n"
}

# The server's request count is $1; false also if either count is not a number (nothing read is no match).
report_requests_are() {
  local n
  n=$(report_requests) || return 1
  [[ $1 =~ ^[0-9]+$ && $n == "$1" ]]
}

# Requests in the server's log matching the BRE $1 (one line per request).
report_logged() {
  grep -c -- "$1" "$WORK_DIR/telegram.log" || true
}

readonly REPORT_ALIVE='^POST sendMessage .* first="ElderShell alive'
readonly REPORT_ALERT='^POST sendMessage .* first="ElderShell: '
readonly REPORT_TEST='^POST sendMessage .* first="ElderShell test message'
readonly REPORT_DOCUMENT='^POST sendDocument '

# At least $2 requests matching $1 in the server's log.
report_logged_at_least() {
  [[ $(report_logged "$1") -ge $2 ]]
}

# The lines of report job $1 (3703 periodic, 3704 one-shot) in dumpsys jobscheduler; empty without the job. Status 1
# if the dump could not be read (adb failed, or no job list in it): then nothing is known about the job.
report_job_block() {
  local dump
  dump=$(adb_dev shell dumpsys jobscheduler 2>/dev/null | tr -d '\r') || return 1
  [[ $dump == *"Registered "* || $dump == *"  JOB #"* ]] || return 1
  awk -v id="$1" '$0 ~ ("^  JOB #[^/ ]+/" id ": .*dev\\.eldershell\\.app/") {f=1; print; next} /^  JOB #/{f=0} f {print}' <<<"$dump"
}

report_job_present() {
  local block
  block=$(report_job_block "$1") || return 1
  [[ -n $block ]]
}

# Job $1 is not pending, read from a dump that worked.
report_job_absent() {
  local block
  block=$(report_job_block "$1") || return 1
  [[ -z $block ]]
}

report_urgent_absent() {
  report_job_absent 3704
}

report_jobs_absent() {
  report_job_absent 3703 && report_job_absent 3704
}

# The network constraint of report job $1 (default 3703) in dumpsys jobscheduler; empty without the job.
report_job_network() {
  report_job_block "${1:-3703}" | grep -m 1 'Network type:' || true
}

report_job_unmetered() {
  [[ $(report_job_network "${1:-3703}") == *NOT_METERED* ]]
}

report_job_any_network() {
  local network
  network=$(report_job_network "${1:-3703}")
  [[ -n $network && $network != *NOT_METERED* ]]
}

# The minimum latency of report job $1 in seconds, from dumpsys ("Minimum latency: +5m0s0ms"); empty if not shown.
report_job_latency() {
  local d
  d=$(report_job_block "$1" | grep -m 1 -oE 'Minimum latency: \+?[0-9a-z]+' | sed -E 's/^Minimum latency: \+?//')
  if [[ $d =~ ^(([0-9]+)d)?(([0-9]+)h)?(([0-9]+)m)?(([0-9]+)s)?(([0-9]+)ms)?$ ]]; then
    printf '%s\n' "$((10#${BASH_REMATCH[2]:-0} * 86400 + 10#${BASH_REMATCH[4]:-0} * 3600 + 10#${BASH_REMATCH[6]:-0} * 60 + 10#${BASH_REMATCH[8]:-0} + 10#${BASH_REMATCH[10]:-0} / 1000))"
  fi
}

# Job 3704 is pending with a minimum latency of at least $1 seconds (and at most $2, if given).
report_urgent_waits() {
  local latency
  latency=$(report_job_latency 3704)
  [[ -n $latency && $latency -ge $1 && ( -z ${2:-} || $latency -le ${2:-0} ) ]]
}

# The runs that ended since REPORT_SINCE: "report run <job id>: <KIND> <reason> <next run ms> <applied>" (ReportWork).
report_runs() {
  dev logcat -d -v raw -T "$REPORT_SINCE" -s ElderShellReport:I | grep -E '^report run [0-9]+: ' || true
}

# A run started through the debug hook report_run (job id 3799) with an outcome matching the ERE $1; a run of the
# app's own jobs does not count.
report_run_seen() {
  local runs
  runs=$(report_runs)
  grep -qE "^report run 3799: $1" <<<"$runs"
}

# A run of the app's own one-shot job 3704 (not the debug hook's 3799) with an outcome matching the ERE $1.
report_job_run_seen() {
  local runs
  runs=$(report_runs)
  grep -qE "^report run 3704: $1" <<<"$runs"
}

# Waits up to 180 s for a run of job 3704 with an outcome matching the ERE $1 since REPORT_SINCE: the automatic path
# (hook, check, JobScheduler, ReportJobService). If none came, a report_run (job id 3799) is started as a diagnostic
# only and its result left in REPORT_WAIT_NOTE; the wait fails either way.
REPORT_WAIT_NOTE=""
report_wait_run() {
  REPORT_WAIT_NOTE=""
  poll 180 2 report_job_run_seen "$1" && return 0
  if rhook report_run '^debug report_run: started' && poll 60 2 report_run_seen "$1"; then
    REPORT_WAIT_NOTE="no run of job 3704 within 180 s; a manual report_run did get '$1'"
  else
    REPORT_WAIT_NOTE="no run of job 3704 within 180 s; a manual report_run did not get '$1' either"
  fi
  return 1
}

# No new alert in the server's log (the count stays $2) while the host's SECONDS is below $1. False if an alert
# came, and also if the time had already passed (nothing watched).
report_no_alert_until() {
  [[ $SECONDS -lt $1 ]] || return 1
  while [[ $SECONDS -lt $1 ]]; do
    [[ $(report_logged "$REPORT_ALERT") -eq $2 ]] || return 1
    sleep 1
  done
}

# A check ended since REPORT_SINCE ("report check: ...", ReportWork).
report_check_seen() {
  local lines
  lines=$(dev logcat -d -v raw -T "$REPORT_SINCE" -s ElderShellReport:I)
  grep -qE '^report check: ' <<<"$lines"
}

# The deviations of "Device status" (debug hook admin_status) other than the report channel's own (REPORT:...), which
# the automatic report leaves out when it decides on the report file: their number on stdout. Fails if the hook does
# not answer.
report_other_deviations() {
  hook admin_status '^admin_status: drift=' || return 1
  local line list
  line=$(grep -E '^admin_status: drift=' <<<"$HOOK_OUT" | tail -n 1)
  list=${line#*[}
  list=${list%]*}
  # grep -c prints 0 for none (and then exits 1, which pipefail must not see).
  tr ',' '\n' <<<"$list" | sed 's/^ *//' | { grep -cv -e '^$' -e '^REPORT:' || true; }
}

# After a switch-on (REPORT_SINCE taken before it): a check ended since then and the runner has seen the switch on
# and owes no baseline, so an event recorded from now on is a new one.
report_on_settled() {
  report_check_seen || return 1
  rhook report_state '^debug report_state: ' || return 1
  local state
  state=$(rhook_line report_state)
  [[ $state == *" state_switch_on=true "* && $state == *" baseline_owed=false"* ]]
}

# report_reset with every part of it done: the switch off, both jobs cancelled, the credentials and then the test
# URL cleared, the report state cleared. The result line stays in HOOK_OUT (rhook_line report_reset).
report_reset_done() {
  rhook report_reset '^debug report_reset: ' || return 1
  [[ $(rhook_line report_reset) == "debug report_reset: switch_off=true jobs_cancelled=true credentials_cleared=true url_reset=true state_cleared=true "* ]]
}

# Streams the whole logcat (every tag) from now on into a private file, for the credential search of 12r.
start_report_logcat() {
  stop_report_logcat
  local since
  since=$(device_time) || return 1
  REPORT_LOGCAT_FILE=$(mktemp "$WORK_DIR/logcat.XXXXXX") || return 1
  adb -s "$SERIAL" logcat -v raw -T "$since" >"$REPORT_LOGCAT_FILE" 2>/dev/null </dev/null &
  REPORT_LOGCAT_PID=$!
  sleep 1
  kill -0 "$REPORT_LOGCAT_PID" 2>/dev/null
}

# The capture is still running (no gap since it started).
report_logcat_alive() {
  [[ -n $REPORT_LOGCAT_PID ]] && kill -0 "$REPORT_LOGCAT_PID" 2>/dev/null
}

# Ends the capture and waits for its process; the file stays for the search.
end_report_logcat() {
  if [[ -n $REPORT_LOGCAT_PID ]]; then
    kill "$REPORT_LOGCAT_PID" 2>/dev/null || true
    wait "$REPORT_LOGCAT_PID" 2>/dev/null || true
    REPORT_LOGCAT_PID=""
  fi
}

# Writes the unique line $1 into logcat and waits until the capture holds it: everything logged before it is in the
# file. Never prints the file's lines.
report_logcat_mark() {
  dev log -p i -t ElderShellAcceptance "$1" >/dev/null || return 1
  poll 30 1 grep -qxF -- "$1" "$REPORT_LOGCAT_FILE"
}

stop_report_logcat() {
  end_report_logcat
  if [[ -n $REPORT_LOGCAT_FILE ]]; then
    rm -f "$REPORT_LOGCAT_FILE"
    REPORT_LOGCAT_FILE=""
  fi
}

# Fresh report state, then the test server's URL and the test credentials. Returns 1 if a hook does not answer.
use_report_server() {
  if [[ $REPORT_REVERSED -eq 0 ]]; then
    adb_dev reverse "tcp:$REPORT_PORT" "tcp:$REPORT_PORT" >/dev/null || return 1
    REPORT_REVERSED=1
  fi
  REPORT_TOUCHED=1
  report_reset_done &&
    rhook report_base_url '^debug report_base_url: ok=true' --es url "http://127.0.0.1:$REPORT_PORT" &&
    rhook report_credentials '^debug report_credentials: saved=true' --es token "$REPORT_TOKEN" --es chat "$REPORT_CHAT"
}

report_switch() {
  rhook report_switch "^debug report_switch: on=$1 stored=true" --ez on "$1"
}

# A test message like the admin area's button ($1: metered allowed); leaves its result line in REPORT_TEST_LINE.
REPORT_TEST_LINE=""
report_test_send() {
  REPORT_TEST_LINE=""
  RHOOK_TIMEOUT=150 rhook report_test '^debug report_test: ' --ez metered "$1" || return 1
  REPORT_TEST_LINE=$(rhook_line report_test)
}

# The automatic report against the test server, sub-steps a-j. The emulator's network reaches the host's server
# through adb reverse; jobs are read from dumpsys jobscheduler, outcomes from the report's log lines, requests from
# the server's log and its /count. Not covered here (JVM tests instead): the alert cool-down and daily cap, the
# coalescing of many events into one alert, the 10-failure limit, and the stall, redirect, 5xx and 400 answers.
check_reports() {
  local name="12r Telegram reports end to end"
  skip_without_owner "$name" && return 0
  local problems=() notes=() line before since content next leaked
  local metered_ran=0 capture=1 reset_ok=0
  # a. The default (switch off): no report job.
  report_jobs_absent || problems+=("a: report jobs with the switch off by default: $(report_job_block 3703 | head -n 1) $(report_job_block 3704 | head -n 1)")
  if ! start_report_server; then
    record FAIL "$name" "test server does not start: $(tail -n 2 "$WORK_DIR/telegram.log" | tr '\n' ' ')"
    return 0
  fi
  # From before the first credential operation: every logcat line, for e.
  start_report_logcat || capture=0
  if ! use_report_server; then
    record FAIL "$name" "debug hook report_reset/report_base_url/report_credentials does not answer: $(tail -n 3 <<<"$HOOK_OUT" | tr '\n' ' ')"
    return 0
  fi
  # b, c. An important event while the switch is off, then on (first switch-on): job 3703, and the 3704 run right
  # after sends the alive notice, but no alert for the event from before; the report file only if "Device status"
  # shows a deviation (other than the report channel's own), as no file was sent before.
  rhook report_event '^debug report_event: recorded' || problems+=("debug hook report_event does not answer")
  REPORT_SINCE=$(device_time) || REPORT_SINCE=""
  report_switch true || problems+=("b: debug hook report_switch true does not answer")
  poll 15 1 report_job_present 3703 || problems+=("b: no job 3703 after switching on")
  poll 15 1 report_job_unmetered || problems+=("b: job 3703 with only_unmetered_network=true (default): '$(report_job_network)'")
  settings_set only_unmetered_network false || problems+=("debug hook settings_set does not answer")
  poll 15 1 report_job_any_network || problems+=("b: job 3703 with only_unmetered_network=false: '$(report_job_network)'")
  settings_set only_unmetered_network true || problems+=("debug hook settings_set does not answer")
  poll 15 1 report_job_unmetered || problems+=("b: job 3703 with only_unmetered_network=true: '$(report_job_network)'")
  # Sent by job 3704 itself (the automatic path), not by a manual run.
  report_wait_run 'SENT ' || problems+=("c: $REPORT_WAIT_NOTE: $(report_runs | tr '\n' ' ')")
  report_logged_at_least "$REPORT_ALIVE" 1 || problems+=("c: no alive notice after the first switch-on")
  local deviations
  if ! deviations=$(report_other_deviations) || [[ ! $deviations =~ ^[0-9]+$ ]]; then
    problems+=("c: debug hook admin_status does not answer")
  elif [[ $deviations -gt 0 ]]; then
    notes+=("c: $deviations deviation(s), a report file expected")
    [[ $(report_logged "$REPORT_DOCUMENT") -eq 1 ]] || problems+=("c: $(report_logged "$REPORT_DOCUMENT") documents after the first switch-on with $deviations deviation(s), not 1")
  else
    notes+=("c: no deviation, no report file expected")
    [[ $(report_logged "$REPORT_DOCUMENT") -eq 0 ]] || problems+=("c: $(report_logged "$REPORT_DOCUMENT") documents after the first switch-on without a deviation, not 0")
  fi
  [[ $(report_logged "$REPORT_ALERT") -eq 0 ]] || problems+=("c: an alert for an event from before the switch-on")
  # An alert owed for that event would only go out after the coalescing wait; the runner's decision shows now: nothing
  # owed, the baseline set, and no one-shot run left waiting (one would be for that alert).
  if rhook report_state '^debug report_state: '; then
    line=$(rhook_line report_state)
    [[ $line == *" owed_alert={} baseline_owed=false"* ]] || problems+=("c: state after the first run: $line")
  else
    problems+=("c: debug hook report_state does not answer")
  fi
  poll 20 1 report_urgent_absent || problems+=("c: job 3704 still pending after the first run (an alert owed?)")
  report_switch false || problems+=("b: debug hook report_switch false does not answer")
  poll 15 1 report_jobs_absent || problems+=("b: report jobs left after switching off: $(report_job_block 3703 | head -n 1) $(report_job_block 3704 | head -n 1)")
  # d. On again (the alive notice is not due yet): a new important event alerts once after the coalescing wait (30 s),
  # through job 3704, and the document follows. Only that event: the one from before is behind the baseline.
  # The event must come after the runner has seen the switch on (else it is part of the baseline): a check ended
  # and the state shows the switch on with no baseline owed.
  REPORT_SINCE=$(device_time) || REPORT_SINCE=""
  report_switch true || problems+=("d: debug hook report_switch true does not answer")
  poll 60 3 report_on_settled || problems+=("d: the runner did not settle on the switch-on: $(rhook_line report_state)")
  local messages documents alerts event_at
  messages=$(report_logged '^POST sendMessage ')
  documents=$(report_logged "$REPORT_DOCUMENT")
  alerts=$(report_logged "$REPORT_ALERT")
  REPORT_SINCE=$(device_time) || REPORT_SINCE=""
  event_at=$SECONDS
  rhook report_event '^debug report_event: recorded' || problems+=("d: debug hook report_event does not answer")
  # The event's check leaves job 3704 pending for the coalescing wait (30 s), and no alert goes out before it.
  poll 15 1 report_urgent_waits 20 35 || problems+=("d: job 3704 after the event: latency '$(report_job_latency 3704)' s, not 20-35 s")
  # "Only over Wi-Fi" is on again since b: the one-shot waits for an unmetered network as well.
  report_job_unmetered 3704 || problems+=("d: job 3704 with only_unmetered_network=true: '$(report_job_network 3704)'")
  report_no_alert_until $((event_at + 25)) "$alerts" || problems+=("d: alert count $(report_logged "$REPORT_ALERT") (was $alerts) within 25 s of the event, before the coalescing wait (or not watched)")
  report_wait_run 'SENT ' || problems+=("d: $REPORT_WAIT_NOTE: $(report_runs | tr '\n' ' ')")
  # Nothing more may follow: the run's line comes after its sends, and no one-shot is left waiting.
  poll 20 1 report_urgent_absent || problems+=("d: job 3704 still pending after the alert's run")
  [[ $(report_logged "$REPORT_ALERT") -eq 1 ]] || problems+=("d: $(report_logged "$REPORT_ALERT") alerts, not 1")
  grep -q '^POST sendMessage .* first="ElderShell: 1 important event" ' "$WORK_DIR/telegram.log" || problems+=("d: alert: $(grep "$REPORT_ALERT" "$WORK_DIR/telegram.log" | tail -n 1)")
  [[ $(report_logged '^POST sendMessage ') -eq $((messages + 1)) ]] || problems+=("d: $(($(report_logged '^POST sendMessage ') - messages)) messages after the event, not 1")
  [[ $(report_logged "$REPORT_DOCUMENT") -eq $((documents + 1)) ]] || problems+=("d: $(($(report_logged "$REPORT_DOCUMENT") - documents)) documents after the event, not 1")
  grep "$REPORT_DOCUMENT" "$WORK_DIR/telegram.log" | tail -n 1 | grep -qE ' file=eldershell-report-[0-9]{8}-[0-9]{4}\.txt size=[1-9][0-9]* ' ||
    problems+=("d: document: $(grep "$REPORT_DOCUMENT" "$WORK_DIR/telegram.log" | tail -n 1)")
  # i. The export has the switch (on) and neither credential.
  # A fresh file only: an older one is removed first, and the export must say it wrote. The contents are never
  # printed (they would show a leaked credential).
  local file="acceptance-report-settings.txt"
  dev rm -f "$SETTINGS_FILE_DIR/$file" >/dev/null || true
  if ! hook settings_export '^settings_export: ' --es file "$file"; then
    problems+=("i: debug hook settings_export does not answer")
  elif ! grep -qE '^settings_export: ok=true ' <<<"$HOOK_OUT"; then
    problems+=("i: settings_export did not write the file: $(grep -E '^settings_export: ' <<<"$HOOK_OUT" | tail -n 1 | cut -d ' ' -f 1-3)")
  elif ! content=$(dev cat "$SETTINGS_FILE_DIR/$file") || [[ -z $content ]]; then
    problems+=("i: the settings export could not be read")
  else
    grep -qx 'telegram_auto_send=true' <<<"$content" || problems+=("i: export without telegram_auto_send=true")
    ! grep -qF -e "$REPORT_TOKEN" -e "${REPORT_TOKEN#*:}" -e "$REPORT_CHAT" <<<"$content" || problems+=("i: a credential in the settings export")
  fi
  dev rm -f "$SETTINGS_FILE_DIR/$file" >/dev/null || true
  # f. The Bot API refuses the token (401): the run stops (SETUP_NEEDED), the next run sends nothing, and a test
  # message that goes through lifts the stop: the alive notice follows.
  if use_report_server && report_server_mode 401; then
    REPORT_SINCE=$(device_time) || REPORT_SINCE=""
    report_switch true || problems+=("f: debug hook report_switch true does not answer")
    report_wait_run 'SETUP_NEEDED http_401 ' || problems+=("f: no run SETUP_NEEDED http_401: $REPORT_WAIT_NOTE: $(report_runs | tr '\n' ' ')")
    before=$(report_requests) || before=""
    REPORT_SINCE=$(device_time) || REPORT_SINCE=""
    # The second run on purpose through the hook: the stopped runner asks for none.
    rhook report_run '^debug report_run: started' || problems+=("f: debug hook report_run does not answer")
    poll 30 1 report_run_seen 'SETUP_NEEDED ' || problems+=("f: second run: $(report_runs | tr '\n' ' ')")
    report_requests_are "$before" || problems+=("f: requests before the run after the stop '$before', after '$(report_requests || echo unreadable)'")
    report_server_mode ok || problems+=("f: server mode ok not set")
    before=$(report_logged "$REPORT_ALIVE")
    REPORT_SINCE=$(device_time) || REPORT_SINCE=""
    report_test_send false || problems+=("f: debug hook report_test does not answer")
    [[ $REPORT_TEST_LINE == "debug report_test: ok result=Ok "* ]] || problems+=("f: test message: ${REPORT_TEST_LINE:-no answer}")
    report_wait_run 'SENT ' || problems+=("f: no run SENT after the test message: $REPORT_WAIT_NOTE: $(report_runs | tr '\n' ' ')")
    report_logged_at_least "$REPORT_ALIVE" $((before + 1)) || problems+=("f: no alive notice after the test message")
  else
    problems+=("f: test server mode 401 or the report hooks do not answer")
  fi
  # g. 429 with retry_after 300 (above the first back-off step, 2 min plus jitter): the outcome asks for the next run
  # in 300 s or more, and job 3704 waits about that long (at least 280 s: a check right after the run asks for what is
  # left of the back-off).
  if use_report_server && report_server_mode '429&retry=300'; then
    REPORT_SINCE=$(device_time) || REPORT_SINCE=""
    report_switch true || problems+=("g: debug hook report_switch true does not answer")
    if report_wait_run 'RETRY_LATER http_429 '; then
      line=$(report_runs | grep -E '^report run [0-9]+: RETRY_LATER http_429 ' | tail -n 1)
      next=$(awk '{print $6}' <<<"$line")
      [[ $next =~ ^[0-9]+$ && $next -ge 300000 ]] || problems+=("g: next run after a 429 with retry_after 300: '$line'")
      poll 15 1 report_urgent_waits 280 || problems+=("g: job 3704 after the 429: latency '$(report_job_latency 3704)' s: $(report_job_block 3704 | tr -s ' ' | tr '\n' ' ' | cut -c 1-600)")
    else
      problems+=("g: no run RETRY_LATER http_429: $REPORT_WAIT_NOTE: $(report_runs | tr '\n' ' ')")
    fi
    report_server_mode ok || true
  else
    problems+=("g: test server mode 429 or the report hooks do not answer")
  fi
  # h. "Only over Wi-Fi" on and the Wi-Fi marked metered (as in 12m): a run sends nothing (HELD_BACK), a test message
  # without the allowance neither; with it (confirmed mobile data) it goes out.
  # A mark 12m could not take back yet is restored first: its saved state must not be replaced by the marked one.
  local mark_left=0
  if [[ $METERED_TOUCHED -eq 1 ]]; then
    restore_wifi_metered || mark_left=1
    hook end_maintenance '^end_maintenance: crash_escape ' || problems+=("h: debug hook end_maintenance does not answer")
    poll 10 1 restrictions_all_active || problems+=("h: restrictions not back after maintenance mode")
  fi
  if [[ $mark_left -eq 0 ]]; then
    line=$(first_wifi_network)
    WIFI_ID=${line%;*}
    WIFI_METERED_BEFORE=${line##*;}
    [[ $WIFI_METERED_BEFORE != none ]] || WIFI_METERED_BEFORE=undefined
  fi
  if [[ $mark_left -eq 1 ]]; then
    notes+=("h skipped: the earlier metered mark of $WIFI_ID is not restored yet (the cleanup tries again)")
  elif ! network_problem_is null; then
    notes+=("h skipped: the app does not see the network as unmetered")
  elif [[ -z $WIFI_ID || $line != *";"* ]]; then
    notes+=("h skipped: no saved Wi-Fi network")
  elif ! hook start_maintenance '^start_maintenance: crash_escape ' || ! poll 10 1 restrictions_all_lifted; then
    problems+=("h: maintenance mode does not lift the restrictions")
    hook end_maintenance '^end_maintenance: crash_escape ' || true
  else
    METERED_TOUCHED=1
    metered_ran=1
    local stored=1
    set_wifi_metered true || stored=0
    hook end_maintenance '^end_maintenance: crash_escape ' || problems+=("h: debug hook end_maintenance does not answer")
    poll 10 1 restrictions_all_active || problems+=("h: restrictions not back after maintenance mode")
    if [[ $stored -eq 0 ]]; then
      problems+=("h: cmd netpolicy set metered-network $WIFI_ID true not stored")
    elif ! poll 30 2 network_problem_is no_unmetered_network; then
      problems+=("h: the app does not see the metered Wi-Fi: $(network_problem || echo no answer)")
    elif use_report_server && report_server_mode ok; then
      REPORT_SINCE=$(device_time) || REPORT_SINCE=""
      report_switch true || problems+=("h: debug hook report_switch true does not answer")
      poll 30 1 report_check_seen || problems+=("h: no check after the switch-on")
      # Both jobs wait for an unmetered network ("Only over Wi-Fi" on; the one-shot cannot start on this one).
      poll 15 1 report_job_unmetered 3703 || problems+=("h: job 3703 with only_unmetered_network=true: '$(report_job_network 3703)'")
      poll 15 1 report_job_unmetered 3704 || problems+=("h: job 3704 with only_unmetered_network=true: '$(report_job_network 3704)'")
      before=$(report_requests) || before=""
      REPORT_SINCE=$(device_time) || REPORT_SINCE=""
      # The run through the hook on purpose: job 3704 waits for an unmetered network and would not start.
      rhook report_run '^debug report_run: started' || problems+=("h: debug hook report_run does not answer")
      poll 60 2 report_run_seen 'HELD_BACK ' || problems+=("h: run over the metered Wi-Fi: $(report_runs | tr '\n' ' ')")
      report_requests_are "$before" || problems+=("h: requests before the run over the metered Wi-Fi '$before', after '$(report_requests || echo unreadable)'")
      report_test_send false || problems+=("h: debug hook report_test does not answer")
      [[ $REPORT_TEST_LINE == *" result=HeldBack "* ]] || problems+=("h: test message without the allowance: ${REPORT_TEST_LINE:-no answer}")
      report_requests_are "$before" || problems+=("h: the test message without the allowance sent a request")
      before=$(report_logged "$REPORT_TEST")
      report_test_send true || problems+=("h: debug hook report_test does not answer")
      [[ $REPORT_TEST_LINE == "debug report_test: ok result=Ok "* ]] || problems+=("h: test message with the allowance: ${REPORT_TEST_LINE:-no answer}")
      [[ $(report_logged "$REPORT_TEST") -eq $((before + 1)) ]] || problems+=("h: $(($(report_logged "$REPORT_TEST") - before)) test messages with the allowance, not 1")
      # The allowance was for that one message: the next one without it is held back again.
      before=$(report_requests) || before=""
      report_test_send false || problems+=("h: debug hook report_test does not answer")
      [[ $REPORT_TEST_LINE == *" result=HeldBack "* ]] || problems+=("h: test message without the allowance after one with it: ${REPORT_TEST_LINE:-no answer}")
      report_requests_are "$before" || problems+=("h: the test message without the allowance after one with it sent a request")
    else
      problems+=("h: the report hooks do not answer")
    fi
    # No report job may wait for the Wi-Fi when it is unmetered again.
    report_reset_done || problems+=("h: report_reset: $(rhook_line report_reset || true)")
    restore_wifi_metered || problems+=("h: the metered state of $WIFI_ID was not restored")
    hook end_maintenance '^end_maintenance: crash_escape ' || problems+=("h: debug hook end_maintenance does not answer")
    poll 10 1 restrictions_all_active || problems+=("h: restrictions not back after maintenance mode")
  fi
  # Every request carried the test token in its path and the test chat id.
  ! grep -E '^POST send' "$WORK_DIR/telegram.log" | grep -qv ' token=ok chat=ok ' || problems+=("a request with another token or chat id: $(grep -E '^POST send' "$WORK_DIR/telegram.log" | grep -v ' token=ok chat=ok ' | head -n 1)")
  # e. Neither credential in the event log (logcat: after the cleanup's reset, the last credential operation, below).
  since=$(device_time) || since=""
  if [[ -n $since ]] && dev am broadcast -n "$DEBUG_RECEIVER" -a events >/dev/null; then
    sleep 2
    content=$(dev logcat -d -v raw -T "$since" -s ElderShellEvents:I)
    grep -q 'GUARD_SETUP_FAILED' <<<"$content" || problems+=("e: the events dump has not the recorded GUARD_SETUP_FAILED")
    ! grep -qF -e "$REPORT_TOKEN" -e "${REPORT_TOKEN#*:}" -e "$REPORT_CHAT" <<<"$content" || problems+=("e: a test credential in the event log")
  else
    problems+=("e: events dump not read")
  fi
  # j. The cleanup leaves nothing: no job, no credentials, no test base URL, the switch off.
  # Every part of the reset done, and the runner's state empty; the cleanup flags go only once that holds.
  if report_reset_done; then
    reset_ok=1
  else
    problems+=("j: report_reset: $(rhook_line report_reset || true)")
  fi
  if rhook report_state '^debug report_state: '; then
    line=$(rhook_line report_state)
    if [[ $line != "debug report_state: switch=false credentials=not_configured test_url=false jobs=[] "* ||
      $line != *" state_switch_on=false alive_sent=false report_sent=false alerts=0 setup_needed=- fail_level=0 "* ]]; then
      problems+=("j: after report_reset: $line")
      reset_ok=0
    fi
  else
    problems+=("j: debug hook report_state does not answer")
    reset_ok=0
  fi
  if ! poll 15 1 report_jobs_absent; then
    problems+=("j: report jobs left after report_reset")
    reset_ok=0
  fi
  [[ $reset_ok -eq 0 ]] || REPORT_TOUCHED=0
  # e. Neither credential anywhere in logcat since the check began (every tag), up to after the cleanup's reset.
  # The capture must have run all along, hold the credential save and a unique end mark written after the reset; it is
  # ended and its process reaped before the finished file is searched. The matches are counted, never printed.
  local mark="eldershell-12r-end-$$-$RANDOM-$SECONDS"
  if [[ $capture -eq 0 ]] || ! report_logcat_alive; then
    problems+=("e: the logcat capture did not start or stopped: credentials in logcat not searched")
  elif ! report_logcat_mark "$mark"; then
    end_report_logcat
    problems+=("e: the logcat capture does not hold the end mark: credentials in logcat not searched")
  else
    end_report_logcat
    if ! grep -q '^debug report_credentials: saved=true' "$REPORT_LOGCAT_FILE"; then
      problems+=("e: the logcat capture does not hold the credential save: credentials in logcat not searched")
    else
      local status=0
      # Android 17's adbd logs every shell command, so also this script's own report_credentials broadcast: only that
      # line is left out.
      leaked=$(awk -v a="${REPORT_TOKEN#*:}" -v b="$REPORT_TOKEN" -v c="${REPORT_CHAT#-}" '
        index($0, "adbd service requested ") == 1 && index($0, "DebugReportReceiver -a report_credentials ") { next }
        index($0, a) || index($0, b) || index($0, c) { n++ }
        END { print n + 0 }
      ' "$REPORT_LOGCAT_FILE") || status=$?
      if [[ $status -ne 0 || ! $leaked =~ ^[0-9]+$ ]]; then
        problems+=("e: the logcat capture could not be searched")
      elif [[ $leaked -ne 0 ]]; then
        problems+=("e: $leaked logcat lines with a test credential")
      fi
    fi
  fi
  stop_report_logcat
  stop_report_server
  if [[ $REPORT_REVERSED -eq 1 ]]; then
    if adb_dev reverse --remove "tcp:$REPORT_PORT" >/dev/null 2>&1; then
      REPORT_REVERSED=0
    else
      problems+=("j: adb reverse tcp:$REPORT_PORT not removed")
    fi
  fi
  local detail="jobs 3703/3704 follow the switch and only_unmetered_network; first switch-on: alive notice, a document only with a deviation, no alert owed for older events; a new event: one alert (1 event) and one document; export telegram_auto_send=true without credentials; 401: SETUP_NEEDED, next run 0 requests, test message lifts it; 429 retry_after 300: next run >= 300 s, job 3704 waits"
  [[ $metered_ran -eq 0 ]] || detail+="; metered Wi-Fi: run HELD_BACK with 0 requests, test message only with the allowance"
  detail+="; no credential in logcat or events; reset leaves nothing"
  if [[ ${#notes[@]} -gt 0 ]]; then
    local IFS=';'
    detail+=" (${notes[*]})"
  fi
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "$detail"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

check_release() {
  local name="12 Device Owner removal"
  skip_without_owner "$name" && return 0
  local problems=() present staged=0
  # What an earlier version left must be gone after the release too: the release runs the clean-up once more.
  if package_installed "$CLEANUP_TEST_PACKAGE"; then
    if stage_old_app_policies; then
      staged=1
    else
      problems+=("precondition: staging failed: $(old_policy_line old_app_policies_stage)")
    fi
  else
    record SKIP "12 Clean-up on removal" "$CLEANUP_TEST_PACKAGE is not installed on this emulator"
  fi
  # Another app on the home page: its blocks must go with the owner too.
  local home_app=0
  if package_installed "$HOME_APP_B"; then
    if settings_set home_app_package "$HOME_APP_B" && uninstall_blocked_has "$HOME_APP_B"; then
      home_app=1
    else
      problems+=("precondition: $HOME_APP_B not blocked as the home app")
    fi
  fi
  if ! hook release '^release: crash_escape '; then
    record FAIL "$name" "debug hook release does not answer"
    return 0
  fi
  local result
  result=$(grep -E '^release: released=' <<<"$HOOK_OUT" | tail -n 1)
  [[ $result == "release: released=true failed=[]" ]] || problems+=("app reports: ${result:-nothing}")
  [[ $(owner_state) == none ]] || problems+=("dpm list-owners: $(owner_state)")
  present=$(present_restrictions)
  [[ -z $present ]] || problems+=("restrictions still active: $(joined "$present")")
  [[ -n $(dev pm path "$PACKAGE") ]] || problems+=("app no longer installed")
  local blocked_detail=""
  if [[ $home_app -eq 1 ]]; then
    local rc=0
    uninstall_blocked_has "$HOME_APP_B" || rc=$?
    [[ $rc -eq 1 ]] || problems+=("$HOME_APP_B still uninstall-blocked (or list unreadable: $rc)")
    rc=0
    uninstall_blocked_has "$PACKAGE" || rc=$?
    [[ $rc -eq 1 ]] || problems+=("own uninstall block left (or list unreadable: $rc)")
    blocked_detail=", nothing uninstall-blocked (own package and $HOME_APP_B as the home app)"
    # The setting stays with the app's data; back to the default for the next run.
    settings_set home_app_package "''" || problems+=("debug hook settings_set does not answer")
  fi
  local apps_detail=""
  if app_policies_untouched; then
    CLEANUP_STAGED=0
    [[ $staged -eq 0 ]] || apps_detail=", the staged hidden app shown and its notification grant reset first"
  else
    problems+=("left after the removal: $(app_policies_left)")
  fi
  # HOME is no longer pinned (the resolver may show): start the app by component.
  dev am start -W -n "$HOME_COMPONENT" >/dev/null || true
  poll 15 1 home_in_front || problems+=("app does not start: $(focused_window)")
  if [[ ${#problems[@]} -eq 0 ]]; then
    record PASS "$name" "removed through the app (debug hook release, released=true failed=[]): no owner, restrictions gone$blocked_detail, app installed and starts$apps_detail (HOME now: $(resolved_home))"
  else
    local IFS=';'
    record FAIL "$name" "${problems[*]}"
  fi
}

run_check() {
  local fn=$1
  "$fn" || record FAIL "$fn" "check aborted unexpectedly"
}

list_checks() {
  local fn
  for fn in "${SETUP_CHECKS[@]}" "${CHECKS[@]}"; do
    printf '%s\n' "${fn#check_}"
  done
}

# The checks chosen with --only (function names); empty: all of them.
SELECTED=()

# Adds the comma-separated ids $1 to SELECTED; dies on an id that is not a check.
select_checks() {
  local id fn known c
  local -a ids
  IFS=',' read -r -a ids <<<"$1"
  [[ ${#ids[@]} -gt 0 ]] || die "--only needs a check id (see --list)."
  for id in "${ids[@]}"; do
    fn="check_${id#check_}"
    known=0
    for c in "${SETUP_CHECKS[@]}" "${CHECKS[@]}"; do
      if [[ $c == "$fn" ]]; then known=1; fi
    done
    [[ $known -eq 1 ]] || die "unknown check id: '$id' (see --list)."
    SELECTED+=("$fn")
  done
}

selected() {
  local fn
  [[ ${#SELECTED[@]} -gt 0 ]] || return 0
  for fn in "${SELECTED[@]}"; do
    if [[ $fn == "$1" ]]; then return 0; fi
  done
  return 1
}

# Stops the whole run after TIME_LIMIT seconds: SIGUSR1 to the script, whose trap ends it (the cleanup still runs).
start_watchdog() {
  [[ $TIME_LIMIT -gt 0 ]] || return 0
  trap 'info "ERROR: the time limit of $TIME_LIMIT s is over; cleaning up."; exit 124' USR1
  (
    sleep "$TIME_LIMIT" &
    sleeper=$!
    trap 'kill "$sleeper" 2>/dev/null; exit 0' TERM
    wait "$sleeper" && kill -USR1 "$$"
  ) &
  WATCHDOG_PID=$!
}

main() {
  while [[ $# -gt 0 ]]; do
    case $1 in
      --serial)
        [[ $# -ge 2 ]] || die "--serial needs a value."
        SERIAL=$2
        shift
        ;;
      --apk)
        [[ $# -ge 2 ]] || die "--apk needs a value."
        APK=$2
        shift
        ;;
      --update-apk)
        [[ $# -ge 2 ]] || die "--update-apk needs a value."
        UPDATE_APK=$2
        shift
        ;;
      --keep) KEEP=1 ;;
      --list)
        list_checks
        exit 0
        ;;
      --only)
        [[ $# -ge 2 ]] || die "--only needs a value (see --list)."
        select_checks "$2"
        shift
        ;;
      --time-limit)
        [[ $# -ge 2 && $2 =~ ^[0-9]{1,6}$ ]] || die "--time-limit needs a number of seconds."
        TIME_LIMIT=$2
        shift
        ;;
      -h | --help)
        usage
        exit 0
        ;;
      *)
        usage >&2
        exit 2
        ;;
    esac
    shift
  done

  preflight
  WORK_DIR=$(mktemp -d)
  CHECKS_STARTED=1
  trap cleanup EXIT
  trap 'exit 130' INT TERM
  start_watchdog

  local started=$SECONDS
  save_device_values || info "WARNING: the device values could not be read; they are not restored at the end."
  info ""
  local fn
  for fn in "${SETUP_CHECKS[@]}"; do
    run_check "$fn"
  done
  for fn in "${CHECKS[@]}"; do
    if selected "$fn"; then run_check "$fn"; fi
  done

  local duration=$((SECONDS - started))
  info ""
  info "Summary: $PASSED PASS, $FAILED FAIL, $SKIPPED SKIP; duration $((duration / 60)) min $((duration % 60)) s"
  if [[ $FAILED -gt 0 ]]; then
    info "Failed: $(printf '%s, ' "${FAILED_NAMES[@]}" | sed 's/, $//')"
    return 1
  fi
}

if [[ ${BASH_SOURCE[0]} == "$0" ]]; then
  main "$@"
fi
