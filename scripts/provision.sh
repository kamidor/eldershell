#!/usr/bin/env bash
# Installs the app on one phone and makes it Device Owner (or, with --no-device-owner, only installs and starts it).
# As Device Owner it also gives the app notification access and the two grants for the device values
# (WRITE_SECURE_SETTINGS, the WRITE_SETTINGS app-op); the app then sets those system settings itself
# (docs/administration.md, "Device values"). The script itself changes nothing else on the phone: no factory reset, no account removal, no settings.
set -euo pipefail

readonly DEFAULT_PACKAGE="dev.eldershell.app"
readonly ADMIN_CLASS=".policy.AdminReceiver"
readonly ADMIN_COMPONENT="$DEFAULT_PACKAGE/$ADMIN_CLASS"
readonly MAIN_ACTIVITY=".HomeActivity"
# Listener of the app button marker, in the flattened form Android stores in enabled_notification_listeners.
readonly LISTENER_COMPONENT="$DEFAULT_PACKAGE/$DEFAULT_PACKAGE.markers.SignalNotificationListener"

usage() {
  cat <<'EOF'
Usage: scripts/provision.sh [options] <apk> [serial]

  <apk>             the APK to install (a signed release APK; app-debug.apk only on an emulator)
  [serial]          required if more than one device is attached (see "adb devices"). If it is missing,
                    ANDROID_SERIAL is used if set.

Options:
  --dry-run          only print the commands; run nothing and do not talk to any device
  --allow-test-only  allows a testOnly and debuggable APK (debug build). A Device Owner set with it can be
                     removed again with "adb shell dpm remove-active-admin". Meant for emulators. An APK that
                     is debuggable but not testOnly is refused even with it.
  --yes              no "YES" confirmation before setting the Device Owner (only relevant for a non-testOnly APK)
  --no-device-owner  only install and start (fallback without Device Owner); prints the manual steps.
                     The check for accounts and users is skipped.
  --owner-only       only make the already installed app Device Owner: no install, no start. For the
                     acceptance test of "Device Owner set while the app is running". Only on an emulator;
                     the flags of the installed app (not of <apk>) decide about the confirmation.
  --allow-owner-only-on-phone
                     allows --owner-only on a device that is not an emulator
  -h, --help         this help

The script never does a factory reset, never removes accounts and never changes device settings.
EOF
}

OWNER_SET=0
# 1 when the installation failed on a phone where the app already was Device Owner (print_resume_owner words it).
INSTALL_STOPPED=0

die() {
  printf 'ERROR: %s\n' "$*" >&2
  if [[ $OWNER_SET -eq 1 ]]; then
    print_resume_owner >&2
    print_followups_owner >&2
  fi
  exit 1
}

info() {
  printf '%s\n' "$*"
}

DRY_RUN=0
ALLOW_TEST_ONLY=0
ASSUME_YES=0
DEVICE_MODEL=""
NO_DEVICE_OWNER=0
OWNER_ONLY=0
ALLOW_OWNER_ONLY_ON_PHONE=0
SERIAL=""
APK=""
PACKAGE="$DEFAULT_PACKAGE"
# Flags of the APK file (aapt2) and, with --owner-only, of the installed app (dumpsys package); 1 = set.
TEST_ONLY=0
DEBUGGABLE=0
INSTALLED_TEST_ONLY=0
INSTALLED_DEBUGGABLE=0

# Last non-empty line of $1, without carriage returns.
last_line() {
  tr -d '\r' <<<"$1" | awk 'NF { last = $0 } END { print last }'
}

# True if adb's stdout $1 reports a successful install: "Success" as the last non-empty line, or directly before the
# footer "Install command complete in <n> ms" that an incremental install adds.
install_succeeded() {
  tr -d '\r' <<<"$1" | awk '
    NF { prev = last; last = $0 }
    END { exit !(last == "Success" || (prev == "Success" && last ~ /^Install command complete in [0-9]+ ms$/)) }
  '
}

# Installs $APK with the flags given as arguments. Prints the command; executes it unless --dry-run. Success means exit
# code 0 and "Success" as the last line on stdout; then adb's own output is passed through unchanged (stdout and
# stderr). Otherwise the script stops with an ERROR line: a refusal by the package manager ("Failure [...]" as adb's
# last line) changed nothing on the device; anything else (lost connection, no result) leaves the result unknown.
install_apk() {
  local arg
  printf '+ adb -s %s install' "${SERIAL:-<serial>}"
  for arg in "$@" "$APK"; do printf ' %q' "$arg"; done
  printf '\n'
  if [[ $DRY_RUN -eq 1 ]]; then
    return 0
  fi
  # The app was Device Owner before this run: die() then also prints the recovery steps (INSTALL_STOPPED words them).
  [[ $OWNER_SET -eq 0 ]] || INSTALL_STOPPED=1
  local out err errfile rc=0
  errfile=$(mktemp) || die "No temporary file for the output of 'adb install'. Nothing was changed on the device."
  out=$(adb -s "$SERIAL" install "$@" "$APK" 2>"$errfile") || rc=$?
  err=$(cat -- "$errfile" 2>/dev/null) || err="(the error output of adb install could not be read)"
  rm -f -- "$errfile" 2>/dev/null || true
  if [[ $rc -eq 0 ]] && install_succeeded "$out"; then
    INSTALL_STOPPED=0
    [[ -z $out ]] || printf '%s\n' "$out"
    [[ -z $err ]] || printf '%s\n' "$err" >&2
    return 0
  fi
  local said=$'\n'"Output of adb install (exit code $rc):"
  [[ -z $out ]] || said+=$'\n'"$out"
  [[ -z $err ]] || said+=$'\n'"$err"
  # adb ends with the package manager's answer; an incremental attempt that failed before a fallback comes earlier.
  # Only a complete "Failure [<code>...]" reply, alone or behind adb's "adb: failed to install <apk>: ", is a refusal
  # by the phone; anything else leaves the result unknown.
  local final code=""
  final=$(last_line "$err")
  [[ -n $final ]] || final=$(last_line "$out")
  final=${final#"adb: failed to install $APK: "}
  if [[ $final =~ ^Failure\ \[([A-Za-z0-9_-]+)(:.*)?\]$ ]]; then
    code=${BASH_REMATCH[1]}
  fi
  case $code in
    INSTALL_FAILED_UPDATE_INCOMPATIBLE)
      die "Installation refused: the APK is signed with a different key than the app already on the phone
(INSTALL_FAILED_UPDATE_INCOMPATIBLE). Android only installs an update signed with the same key. Build the APK again
with the original key (docs/updates.md, \"Release signing\"). Without that key the app can only be replaced by removing the
Device Owner in the admin area, uninstalling the app and provisioning again (no accounts on the phone).
Nothing was changed on the device.$said"
      ;;
    INSTALL_FAILED_VERSION_DOWNGRADE)
      die "Installation refused: the APK is older (lower version code) than the app already on the phone
(INSTALL_FAILED_VERSION_DOWNGRADE). Use the newest APK, or build one with a higher version code (docs/updates.md, \"Raising
the version\"). Nothing was changed on the device.$said"
      ;;
    ?*)
      die "Installation refused by the phone (the reason is in adb's output below). Nothing was changed on the
device.$said"
      ;;
    "")
      die "The result of the installation is unknown: adb did not report \"Success\" (connection lost?). The app on
the phone may or may not have been installed or updated. Connect the phone again (nix develop -c adb devices) and
check which version is installed before you continue:
  nix develop -c adb -s $SERIAL shell dumpsys package $PACKAGE | grep versionCode
or in the admin area, Diagnostics, \"App version\". Then run the same command again.$said"
      ;;
  esac
}

# Like query, but a failed adb call stops the script with an ERROR line and adb's stdout (a remote error lands there).
# Carriage returns are removed.
must_query() {
  local out
  if ! out=$(query "$@"); then
    die "'adb -s ${SERIAL:-<serial>} $*' failed (cable unplugged, or USB debugging no longer allowed?).
Nothing was changed on the device.${out:+
Output: $out}"
  fi
  tr -d '\r' <<<"$out"
}

# adb against the chosen device. Stdout is captured by callers; in a dry run nothing is executed.
adb_dev() {
  # </dev/null: `adb shell` would otherwise swallow the typed confirmation from stdin.
  adb -s "$SERIAL" "$@" </dev/null
}

# Read-only query on the device. Echoes the command to stderr; returns the output on stdout (empty in a dry run).
query() {
  printf '+ adb -s %s %s\n' "${SERIAL:-<serial>}" "$*" >&2
  if [[ $DRY_RUN -eq 0 ]]; then
    adb_dev "$@"
  fi
}

# Number of accounts, summed over all users, read from `dumpsys account` on stdin.
# The relevant lines look like "  Accounts: 0" (one per user). Prints "unknown" if no such line exists.
count_accounts() {
  awk '
    /^[[:space:]]*Accounts: [0-9]+[[:space:]]*$/ { sum += $2; seen = 1 }
    END { if (seen) print sum + 0; else print "unknown" }
  '
}

# Number of users, read from `pm list users` on stdin (lines with "UserInfo{<id>:<name>:<flags>}").
count_users() {
  awk '/UserInfo\{[0-9]/ { n++ } END { if (n > 0) print n; else print "unknown" }'
}

# Classifies `dpm list-owners` output on stdin for our admin component. Fixed-string matching only.
# The last line must be "exit=<status>" of the command. Prints ours (our device owner, nothing else), none, other (any
# profile owner or other device owner), or unknown (anything unparseable). None is "no owners" on Android 15 and no
# output at all on Android 17. Without "exit=0" everything is unknown.
classify_owners() {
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
  '
}

# "<testOnly> <debuggable>" (each 0 or 1) from `aapt2 dump badging` on stdin. aapt2 prints testOnly='<n>' only for
# a set attribute (-1 for true) and the line "application-debuggable" only for a debuggable APK.
badging_flags() {
  awk '
    /^testOnly=\047/ {
      v = $0; sub(/^testOnly=\047/, "", v); sub(/\047.*$/, "", v)
      if (v != "0" && v != "false") t = 1
    }
    $0 == "application-debuggable" { d = 1 }
    END { print t + 0, d + 0 }
  '
}

# "<testOnly> <debuggable>" (each 0 or 1) from the first pkgFlags line of `dumpsys package <package>` on stdin, e.g.
# "    pkgFlags=[ DEBUGGABLE HAS_CODE ALLOW_CLEAR_USER_DATA TEST_ONLY ]". Prints "unknown" without such a line.
installed_flags() {
  awk '
    /^[[:space:]]*pkgFlags=\[/ && !seen {
      seen = 1
      for (i = 1; i <= NF; i++) {
        if ($i == "TEST_ONLY") t = 1
        if ($i == "DEBUGGABLE") d = 1
      }
    }
    END { if (seen) print t + 0, d + 0; else print "unknown" }
  '
}

yes_no() {
  if [[ $1 -eq 1 ]]; then echo yes; else echo no; fi
}

# Refuses a debug or test build: $1 names it ("The APK", "The installed app"), $2 testOnly, $3 debuggable (0/1).
# Debuggable without testOnly is refused always; testOnly or debuggable only without --allow-test-only.
refuse_debug_flags() {
  local what=$1 test_only=$2 debuggable=$3
  if [[ $debuggable -eq 1 && $test_only -eq 0 ]]; then
    die "$what is debuggable but not testOnly (a debug build made with -Peldershell.debugTestOnly=false, like
the N+1 APK of the acceptance test). It is refused, also with --allow-test-only: a Device Owner set with it could
never be removed again via adb, and a debug build carries the debug hooks (adb broadcasts that change the policy
and the updater) and, unless a PIN was set when it was built, the default PIN 1234. Use the signed release APK.
Nothing was changed on the device."
  fi
  if [[ ($test_only -eq 1 || $debuggable -eq 1) && $ALLOW_TEST_ONLY -eq 0 ]]; then
    die "$what is a debug build (testOnly: $(yes_no "$test_only"), debuggable: $(yes_no "$debuggable")). A Device
Owner with it can be removed again via adb, and it carries the debug hooks: it is meant for emulators, not for the
real phone. Either use a signed release APK or pass --allow-test-only on purpose. Nothing was changed on the device."
  fi
}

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

inspect_apk() {
  [[ -f $APK ]] || die "APK not found: $APK"
  local aapt2 apksigner badging sigout
  aapt2=$(find_build_tool aapt2) || die "aapt2 not found. Please run it in the Nix shell: nix develop -c scripts/provision.sh ..."
  apksigner=$(find_build_tool apksigner) || die "apksigner not found. Please run it in the Nix shell: nix develop -c scripts/provision.sh ..."
  badging=$("$aapt2" dump badging "$APK" 2>/dev/null) || die "The APK could not be read: $APK"
  PACKAGE=$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$badging" | head -n 1)
  [[ -n $PACKAGE ]] || die "Package name of the APK not readable."
  [[ $PACKAGE == "$DEFAULT_PACKAGE" ]] ||
    die "Wrong APK: the package name is $PACKAGE, expected $DEFAULT_PACKAGE. Nothing was changed on the device."
  read -r TEST_ONLY DEBUGGABLE <<<"$(badging_flags <<<"$badging")"
  info "APK: $APK ($PACKAGE, testOnly: $(yes_no "$TEST_ONLY"), debuggable: $(yes_no "$DEBUGGABLE"))"

  refuse_debug_flags "The APK" "$TEST_ONLY" "$DEBUGGABLE"
  if [[ $TEST_ONLY -eq 1 ]]; then
    if [[ $NO_DEVICE_OWNER -eq 1 ]]; then
      info "Debug build allowed (--allow-test-only): meant for emulators and tests only."
    else
      info "Debug build allowed (--allow-test-only): the Device Owner stays removable with 'adb shell dpm remove-active-admin $ADMIN_COMPONENT'."
    fi
  fi

  # An unsigned release APK cannot be installed; say so before touching the phone. apksigner needs Java, so its
  # own message is shown rather than guessing.
  sigout=$("$apksigner" verify "$APK" 2>&1) ||
    die "The signature check with apksigner failed. Output:
$sigout
(An unsigned release APK must first be signed with your own key, see docs/updates.md.)"
}

choose_device() {
  if [[ -z $SERIAL && -n ${ANDROID_SERIAL:-} ]]; then
    SERIAL=$ANDROID_SERIAL
    info "Serial from ANDROID_SERIAL: $SERIAL"
  fi
  if [[ $DRY_RUN -eq 1 ]]; then
    info "(Dry run: the device is not queried${SERIAL:+, $SERIAL would be used})"
    return 0
  fi
  command -v adb >/dev/null 2>&1 || die "adb not found. Please run it in the Nix shell: nix develop -c scripts/provision.sh ..."
  local raw devices state
  raw=$(adb devices) || die "'adb devices' failed."
  # Only lines after the header, "<serial>\t<state>"; the state keeps its full text, e.g.
  # "no permissions (missing udev rules?)". Offline or unauthorized devices count as attached.
  devices=$(awk -F'\t' '/^List of devices attached/ { seen = 1; next } seen && NF >= 2 { print $1 "\t" $2 }' <<<"$raw")
  if [[ -n $SERIAL ]]; then
    state=$(awk -F'\t' -v s="$SERIAL" '$1 == s { print $2; exit }' <<<"$devices")
    [[ -n $state ]] || die "Device $SERIAL is not attached (see 'adb devices')."
    [[ $state == device ]] || die "Device $SERIAL is not ready (state: $state). Confirm USB debugging on the phone?"
  else
    local count
    count=$(grep -c . <<<"$devices" || true)
    if [[ $count -eq 0 ]]; then
      die "No device attached."
    elif [[ $count -gt 1 ]]; then
      printf '%s\n' "$devices" >&2
      die "More than one device attached. Please give the serial as the second argument (or set ANDROID_SERIAL)."
    fi
    SERIAL=$(cut -f1 <<<"$devices")
    state=$(cut -f2 <<<"$devices")
    [[ $state == device ]] || die "Device $SERIAL is not ready (state: $state)."
  fi
}

show_device() {
  local release sdk manufacturer model
  manufacturer=$(must_query shell getprop ro.product.manufacturer)
  model=$(must_query shell getprop ro.product.model)
  release=$(must_query shell getprop ro.build.version.release)
  sdk=$(must_query shell getprop ro.build.version.sdk)
  if [[ $DRY_RUN -eq 1 ]]; then
    return 0
  fi
  DEVICE_MODEL="$manufacturer $model"
  info "Device: $SERIAL, $DEVICE_MODEL, Android $release (SDK $sdk)"
  if [[ ! $sdk =~ ^[0-9]+$ ]]; then
    die "The Android version could not be read."
  fi
  if [[ $sdk -lt 33 ]]; then
    die "Android $release is too old (the app needs at least SDK 33, Android 13)."
  fi
}

check_clean_device() {
  local accounts users
  local raw
  raw=$(must_query shell dumpsys account)
  accounts=$(count_accounts <<<"$raw")
  raw=$(must_query shell pm list users)
  users=$(count_users <<<"$raw")
  if [[ $DRY_RUN -eq 1 ]]; then
    return 0
  fi
  if [[ $accounts == unknown || $users == unknown ]]; then
    die "Accounts or users could not be read. To be safe, the script does not continue."
  fi
  if [[ $accounts -gt 0 ]]; then
    die "The device still has $accounts account(s) set up (Google, Mi account, ...). Android does not allow
'set-device-owner' while accounts exist. Please remove all accounts in Settings
(including the Mi account) and run the script again. The script removes nothing itself."
  fi
  if [[ $users -ne 1 ]]; then
    die "The device has $users users (Second Space, guest, Dual Apps or similar). Android does not allow
'set-device-owner' with further users. Please delete the extra users in Settings."
  fi
  info "No accounts, only one user: fine."
}

# Prints ours, none or other (see classify_owners). A failed query or unparseable output aborts.
owner_state() {
  local owners state
  printf '+ adb -s %s shell dpm list-owners\n' "${SERIAL:-<serial>}" >&2
  if [[ $DRY_RUN -eq 1 ]]; then
    echo none
    return 0
  fi
  owners=$(adb_dev shell 'dpm list-owners; echo "exit=$?"' 2>&1) || die "'dpm list-owners' failed:
$owners"
  state=$(tr -d '\r' <<<"$owners" | classify_owners) || die "The output of 'dpm list-owners' could not be evaluated."
  if [[ $state == unknown ]]; then
    die "The output of 'dpm list-owners' is not readable:
$owners"
  fi
  echo "$state"
}

# True if $1, the colon-separated output of `settings get secure enabled_notification_listeners`, contains the
# App button marker's listener (long or short class form). Fixed-string comparison only.
listener_enabled() {
  local entry entries=()
  IFS=':' read -r -a entries <<<"$(tr -d '\r\n' <<<"$1")"
  for entry in "${entries[@]}"; do
    if [[ $entry == "$LISTENER_COMPONENT" || $entry == "$DEFAULT_PACKAGE/.markers.SignalNotificationListener" ]]; then
      return 0
    fi
  done
  return 1
}

# Notification access for the app button marker. An app cannot grant it itself, also not as Device Owner. Idempotent:
# an existing grant is left alone. Verified with `settings get secure enabled_notification_listeners`. A failure only
# warns: without the access just the app button marker is missing, and the setup must not stop half-way for it.
allow_notification_listener() {
  local enabled out
  info "Allowing notification access (app button marker) ..."
  enabled=$(query shell settings get secure enabled_notification_listeners) || enabled=""
  if [[ $DRY_RUN -eq 0 ]] && listener_enabled "$enabled"; then
    info "Notification access is already allowed."
    return 0
  fi
  printf '+ adb -s %s shell cmd notification allow_listener %s\n' "${SERIAL:-<serial>}" "$LISTENER_COMPONENT"
  if [[ $DRY_RUN -eq 1 ]]; then
    printf '+ adb -s %s shell settings get secure enabled_notification_listeners\n' "${SERIAL:-<serial>}"
    return 0
  fi
  if ! out=$(adb_dev shell cmd notification allow_listener "$LISTENER_COMPONENT" 2>&1 | tr -d '\r'); then
    warn_listener "'cmd notification allow_listener' failed:
$out"
    return 0
  fi
  [[ -z $out ]] || info "$out"
  # The system writes the setting asynchronously: give it a few seconds.
  local _
  for _ in 1 2 3 4 5; do
    enabled=$(query shell settings get secure enabled_notification_listeners) || enabled=""
    if listener_enabled "$enabled"; then
      break
    fi
    sleep 1
  done
  if ! listener_enabled "$enabled"; then
    warn_listener "Notification access is still not set afterwards."
    return 0
  fi
  info "Notification access is allowed."
}

# True if `dumpsys package` output on stdin shows WRITE_SECURE_SETTINGS granted (the install-time permission line
# "android.permission.WRITE_SECURE_SETTINGS: granted=true"; the requested-permissions list alone does not count).
secure_settings_granted() {
  grep -Fq 'android.permission.WRITE_SECURE_SETTINGS: granted=true'
}

# True if `appops get <package> WRITE_SETTINGS` output on stdin says allow.
write_settings_allowed() {
  grep -Eq '^WRITE_SETTINGS: allow'
}

# The two grants for the device values (docs/administration.md, "Device values"): WRITE_SECURE_SETTINGS (emergency SOS gesture,
# power button in a call) and the WRITE_SETTINGS app-op (auto-rotate, font size). A Device Owner cannot give them to
# itself. Each is verified afterwards. Never fatal: without a grant the app only shows "permission missing" for the
# values that need it; the setup must not stop half-way for it. A reinstall (debug -> release) drops them: the
# script gives them after every installation.
grant_device_values() {
  local out
  info "Granting the device-value permissions (WRITE_SECURE_SETTINGS, WRITE_SETTINGS) ..."
  printf '+ adb -s %s shell pm grant %s android.permission.WRITE_SECURE_SETTINGS\n' "${SERIAL:-<serial>}" "$PACKAGE"
  printf '+ adb -s %s shell appops set %s WRITE_SETTINGS allow\n' "${SERIAL:-<serial>}" "$PACKAGE"
  if [[ $DRY_RUN -eq 1 ]]; then
    printf '+ adb -s %s shell dumpsys package %s (WRITE_SECURE_SETTINGS: granted=true)\n' "${SERIAL:-<serial>}" "$PACKAGE"
    printf '+ adb -s %s shell appops get %s WRITE_SETTINGS\n' "${SERIAL:-<serial>}" "$PACKAGE"
    return 0
  fi
  out=$(adb_dev shell pm grant "$PACKAGE" android.permission.WRITE_SECURE_SETTINGS 2>&1 | tr -d '\r') || true
  [[ -z $out ]] || info "$out"
  # Read first, then matched: grep -q stopping early must not fail the pipe (pipefail).
  out=$(adb_dev shell dumpsys package "$PACKAGE" 2>/dev/null | tr -d '\r') || out=""
  if secure_settings_granted <<<"$out"; then
    info "WRITE_SECURE_SETTINGS is granted."
  else
    warn_device_values "WRITE_SECURE_SETTINGS is not granted (emergency SOS gesture, power button ends a call)." \
      "adb -s $SERIAL shell pm grant $PACKAGE android.permission.WRITE_SECURE_SETTINGS"
  fi
  out=$(adb_dev shell appops set "$PACKAGE" WRITE_SETTINGS allow 2>&1 | tr -d '\r') || true
  [[ -z $out ]] || info "$out"
  out=$(adb_dev shell appops get "$PACKAGE" WRITE_SETTINGS 2>/dev/null | tr -d '\r') || out=""
  if write_settings_allowed <<<"$out"; then
    info "WRITE_SETTINGS is allowed."
  else
    warn_device_values "WRITE_SETTINGS is not allowed (auto-rotate, font size)." \
      "adb -s $SERIAL shell appops set $PACKAGE WRITE_SETTINGS allow"
  fi
}

warn_device_values() {
  printf 'WARNING: %s\n' "$1" >&2
  printf '%s\n' "The setup continues; the admin area shows these device values as \"permission missing\" and the app
does not set them. Xiaomi/HyperOS refuses such grants unless \"USB debugging (Security settings)\" is on in the
developer options. Then run:
  $2" >&2
}

warn_listener() {
  printf 'WARNING: %s\n' "$1" >&2
  printf '%s\n' "The setup continues; only the marker on the app button is missing. Allow it by hand:
Settings > Apps > Special app access > Notification access, or in the admin area
\"Open notification access\"." >&2
}

# --owner-only: only on an emulator (serial emulator-* and ro.kernel.qemu or ro.boot.qemu = 1, as in
# scripts/acceptance.sh) unless --allow-owner-only-on-phone is given, and only for an installed app. Its flags
# (INSTALLED_TEST_ONLY, INSTALLED_DEBUGGABLE) are what becomes Device Owner, so they decide, not those of <apk>.
check_owner_only_target() {
  local qemu_kernel="" qemu_boot="" path="" dump="" flags
  printf '+ adb -s %s shell pm path %s\n' "${SERIAL:-<serial>}" "$PACKAGE" >&2
  printf '+ adb -s %s shell dumpsys package %s (pkgFlags)\n' "${SERIAL:-<serial>}" "$PACKAGE" >&2
  if [[ $DRY_RUN -eq 1 ]]; then
    info "(Dry run: --owner-only is refused unless the device is an emulator or --allow-owner-only-on-phone is given; the installed app's flags decide about the confirmation.)"
    return 0
  fi
  if [[ $ALLOW_OWNER_ONLY_ON_PHONE -eq 0 ]]; then
    qemu_kernel=$(query shell getprop ro.kernel.qemu | tr -d '\r') || qemu_kernel=""
    qemu_boot=$(query shell getprop ro.boot.qemu | tr -d '\r') || qemu_boot=""
    if [[ $SERIAL != emulator-* || ($qemu_kernel != 1 && $qemu_boot != 1) ]]; then
      die "--owner-only is meant for emulators (acceptance check 1a), and $SERIAL is not one. It makes whatever
is installed Device Owner without installing anything. Pass --allow-owner-only-on-phone on purpose to use it on a
phone. Nothing was changed on the device."
    fi
  fi
  path=$(adb_dev shell pm path "$PACKAGE" 2>/dev/null | tr -d '\r') || path=""
  [[ -n $path ]] || die "--owner-only: $PACKAGE is not installed. Nothing was changed on the device."
  dump=$(adb_dev shell dumpsys package "$PACKAGE" 2>/dev/null | tr -d '\r') || dump=""
  flags=$(installed_flags <<<"$dump")
  [[ $flags != unknown ]] ||
    die "--owner-only: the flags of the installed $PACKAGE are not readable ('dumpsys package'). To be safe, the script does not continue."
  read -r INSTALLED_TEST_ONLY INSTALLED_DEBUGGABLE <<<"$flags"
  info "Installed app: testOnly: $(yes_no "$INSTALLED_TEST_ONLY"), debuggable: $(yes_no "$INSTALLED_DEBUGGABLE")"
  refuse_debug_flags "The installed app" "$INSTALLED_TEST_ONLY" "$INSTALLED_DEBUGGABLE"
}

# The Device Owner of a release APK cannot be removed via adb. Ask for an explicit "YES" first. $1 names what becomes
# Device Owner ("This APK", "The installed app").
confirm_irreversible() {
  if [[ $ASSUME_YES -eq 1 ]]; then
    return 0
  fi
  if [[ $DRY_RUN -eq 1 ]]; then
    info "(Dry run: here the script would ask whether to really continue; typing YES is needed, unless --yes is given.)"
    return 0
  fi
  local answer=""
  cat <<TEXT

WARNING: $1 is not testOnly. The Device Owner can then NOT be removed via adb, only in the
app's admin area ("Remove Device Owner").
  Device:   $DEVICE_MODEL ($SERIAL)
  Package:  $PACKAGE
TEXT
  printf 'Type YES to continue: '
  read -r answer || answer=""
  [[ $answer == YES ]] || die "Cancelled (no confirmation). Nothing was changed on the device."
}

# After a failure with the Device Owner already set: how to finish, and the remaining steps as commands.
print_resume_owner() {
  local serial=${SERIAL:-<serial>}
  if [[ $INSTALL_STOPPED -eq 1 ]]; then
    printf '\n%s\n' "Device Owner was already set before this run. The steps after the installation were skipped; they
may still be needed if an earlier run stopped half-way. Fix the cause above (for example plug the cable in"
  else
    printf '\n%s\n' "Device Owner is already set; the device is only partly set up. Fix the cause above (for example plug the cable in"
  fi
  cat <<EOF
again) and run the same command again: it sees that the app is already Device Owner and finishes the remaining
steps (no account check and no YES question this time). If that is not possible, run the steps that follow the
Device Owner by hand (each is safe to repeat; some may already be done):
  adb -s $serial shell cmd notification allow_listener $LISTENER_COMPONENT
  adb -s $serial shell pm grant $PACKAGE android.permission.WRITE_SECURE_SETTINGS
  adb -s $serial shell appops set $PACKAGE WRITE_SETTINGS allow
EOF
  if [[ $OWNER_ONLY -eq 0 ]]; then
    printf '  adb -s %s shell am start -n %s/%s\n' "$serial" "$PACKAGE" "$MAIN_ACTIVITY"
  fi
}

print_followups_owner() {
  cat <<EOF

Manual follow-up (cannot be automated):
  - Check on the phone: the app is the home screen, the restrictions are listed in the admin area
    (hold the clock for 3 seconds, enter the PIN).
  - Xiaomi/HyperOS: allow autostart for the app and set its battery setting to "No restrictions",
    otherwise the system may stop the volume guard. See docs/setup-guide.md.
  - The notice "This device belongs to your organization" is always shown with a Device Owner.
  - Admin area, "Device values": power button and auto-rotate "OK"; Emergency SOS "OK", or "unknown" with
    "set by the app" in a release build (it cannot read that key back); font size "not managed" unless one is
    chosen; "permission missing" for a value without its grant. Whether the phone acts on the keys is checked by
    hand (docs/administration.md, "Device values"): Emergency SOS by looking at its switch in
    the phone's settings only (never press the power button five times), the power button with a test call.
EOF
}

print_followups_fallback() {
  cat <<EOF

Without a Device Owner no restrictions are active. Needed by hand:
  1. Settings > Apps > Default apps > Home app: choose "Home screen" (this app).
  2. Allow "Do Not Disturb" access so that the volume guard may lift DND:
       adb -s ${SERIAL:-<serial>} shell cmd notification allow_dnd $PACKAGE
  3. Allow contacts, phone and call log with the "Allow access" button in the app (or in its app
     permissions), and notifications in the app's settings (Settings > Apps > Home screen >
     Notifications): the button does not ask for notifications.
  4. Xiaomi/HyperOS: allow autostart, battery on "No restrictions". See docs/setup-guide.md.
EOF
}

main() {
  local arg positional=()
  for arg in "$@"; do
    case $arg in
      --dry-run) DRY_RUN=1 ;;
      --allow-test-only) ALLOW_TEST_ONLY=1 ;;
      --no-device-owner) NO_DEVICE_OWNER=1 ;;
      --owner-only) OWNER_ONLY=1 ;;
      --allow-owner-only-on-phone) ALLOW_OWNER_ONLY_ON_PHONE=1 ;;
      --yes) ASSUME_YES=1 ;;
      -h | --help)
        usage
        exit 0
        ;;
      -*) usage >&2; die "Unknown option: $arg" ;;
      *) positional+=("$arg") ;;
    esac
  done
  [[ ${#positional[@]} -ge 1 && ${#positional[@]} -le 2 ]] || {
    usage >&2
    exit 2
  }
  APK=${positional[0]}
  SERIAL=${positional[1]:-}
  [[ $OWNER_ONLY -eq 0 || $NO_DEVICE_OWNER -eq 0 ]] || die "--owner-only and --no-device-owner exclude each other."
  [[ $ALLOW_OWNER_ONLY_ON_PHONE -eq 0 || $OWNER_ONLY -eq 1 ]] || die "--allow-owner-only-on-phone only goes with --owner-only."

  inspect_apk
  choose_device
  show_device

  # What becomes Device Owner: the APK, or with --owner-only the installed app.
  local owner_test_only=$TEST_ONLY owner_what="This APK"
  if [[ $OWNER_ONLY -eq 1 ]]; then
    check_owner_only_target
    owner_test_only=$INSTALLED_TEST_ONLY
    owner_what="The installed app"
  fi

  local owner=none
  if [[ $NO_DEVICE_OWNER -eq 0 ]]; then
    owner=$(owner_state)
    case $owner in
      other) die "Another Device Owner or a Profile Owner is already set on the device. The script does not change that." ;;
      ours)
        info "This app is already Device Owner: it is only updated and started."
        OWNER_SET=1
        ;;
      none) check_clean_device ;;
    esac
    if [[ $owner == none && $owner_test_only -eq 0 ]]; then
      confirm_irreversible "$owner_what"
    fi
  fi

  if [[ $OWNER_ONLY -eq 1 ]]; then
    info "--owner-only: not installing; the installed app is kept running."
  else
    local install_flags=(-r)
    if [[ $TEST_ONLY -eq 1 ]]; then install_flags+=(-t); fi
    info "Installing ..."
    install_apk "${install_flags[@]}"
  fi

  if [[ $NO_DEVICE_OWNER -eq 0 && $owner != ours ]]; then
    info "Setting Device Owner ..."
    local out
    printf '+ adb -s %s shell dpm set-device-owner %s\n' "${SERIAL:-<serial>}" "$ADMIN_COMPONENT"
    if [[ $DRY_RUN -eq 0 ]]; then
      out=$(adb_dev shell dpm set-device-owner "$ADMIN_COMPONENT" 2>&1 | tr -d '\r') || true
      info "$out"
      grep -q "^Success:" <<<"$out" || die "Device Owner could not be set (output above). The APK is already installed.
To remove it: adb -s $SERIAL uninstall $PACKAGE
Common reasons: accounts or further users on the device, a Device Owner already set, or (Xiaomi) the missing
permission 'USB debugging (Security settings)'."
      OWNER_SET=1
    fi
  fi

  if [[ $NO_DEVICE_OWNER -eq 0 ]]; then
    info "Checking Device Owner ..."
    if [[ $DRY_RUN -eq 1 ]]; then
      printf '+ adb -s %s shell dpm list-owners\n' "${SERIAL:-<serial>}"
    else
      local verified
      verified=$(owner_state)
      # The query itself worked and says we are not the owner: do not claim that Device Owner is set.
      [[ $verified == ours ]] || OWNER_SET=0
      [[ $verified == ours ]] || die "The app is not listed as the only Device Owner in 'dpm list-owners' (state: $verified)."
      info "Device Owner is set."
    fi
  fi

  allow_notification_listener
  # Only with a Device Owner: without it the app sets no device values, so the grants would do nothing.
  if [[ $NO_DEVICE_OWNER -eq 0 ]]; then
    grant_device_values
  fi

  if [[ $OWNER_ONLY -eq 1 ]]; then
    info "--owner-only: the app is not started."
    print_followups_owner
    return 0
  fi

  info "Starting the app ..."
  printf '+ adb -s %s shell am start -n %s/%s\n' "${SERIAL:-<serial>}" "$PACKAGE" "$MAIN_ACTIVITY"
  if [[ $DRY_RUN -eq 0 ]]; then
    local start_out
    # am start returns 0 even when it fails; the failure is only in its output.
    start_out=$(adb_dev shell am start -n "$PACKAGE/$MAIN_ACTIVITY" 2>&1) || die "The app could not be started:
$start_out"
    info "$start_out"
    if grep -q "Error" <<<"$start_out"; then
      die "The app could not be started (see output above)."
    fi
  fi

  if [[ $NO_DEVICE_OWNER -eq 1 ]]; then
    print_followups_fallback
  else
    print_followups_owner
  fi
  if [[ $DRY_RUN -eq 1 ]]; then
    info ""
    info "(Dry run: nothing was executed.)"
  fi
}

if [[ ${BASH_SOURCE[0]} == "$0" ]]; then
  main "$@"
fi
