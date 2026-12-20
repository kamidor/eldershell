#!/usr/bin/env bash
# Builds the APK fixtures of the instrumented ApkVerifierTest: tiny APKs without code, linked with aapt2 and signed
# with the debug key or with a throwaway key created in the build directory (never in the repository). Called by the
# Gradle task updateFixtures:
#   make-update-fixtures.sh <aapt2> <apksigner> <android.jar> <debug keystore> <output dir> <work dir>
set -euo pipefail

if [[ $# -ne 6 ]]; then
  echo "usage: $0 <aapt2> <apksigner> <android.jar> <debug keystore> <output dir> <work dir>" >&2
  exit 2
fi
aapt2=$1
apksigner=$2
android_jar=$3
debug_keystore=$4
out=$5
work=$6

mkdir -p "$out" "$work"
rm -f "$out"/*.apk
throwaway="$work/throwaway.p12"
if [[ ! -f $throwaway ]]; then
  keytool -genkeypair -keystore "$throwaway" -storetype PKCS12 -storepass throwaway -keypass throwaway \
    -alias throwaway -keyalg RSA -keysize 2048 -validity 2 -dname "CN=ElderShell throwaway test key" >/dev/null
fi

# The signing lineage of a key rotation from the throwaway key to the debug key (both kept in the work dir).
# Made anew each time: it must match the current throwaway key.
lineage="$work/throwaway-to-debug.lineage"
rm -f "$lineage"
"$apksigner" rotate --out "$lineage" \
  --old-signer --ks "$throwaway" --ks-pass pass:throwaway --key-pass pass:throwaway \
  --new-signer --ks "$debug_keystore" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android
debug_signer=(--ks "$debug_keystore" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android)
throwaway_signer=(--ks "$throwaway" --ks-pass pass:throwaway --key-pass pass:throwaway)

# fixture <name> <package> <versionCode> <debug|throwaway|rotated|two|none> <debuggable and testOnly: true|false>
#   [<elements inside <application>, e.g. the update repository's meta-data>]
#   rotated: signed with the debug key after a rotation from the throwaway key (same signer, longer history)
#   two: signed by the debug and the throwaway key together (multiple signers, no lineage)
fixture() {
  local name=$1 package=$2 code=$3 key=$4 debug=$5 inner=${6:-}
  local dir="$work/$name"
  mkdir -p "$dir"
  cat >"$dir/AndroidManifest.xml" <<MANIFEST
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$package"
    android:versionCode="$code" android:versionName="fixture">
    <uses-sdk android:minSdkVersion="33" android:targetSdkVersion="36" />
    <application android:hasCode="false" android:debuggable="$debug" android:testOnly="$debug">$inner</application>
</manifest>
MANIFEST
  "$aapt2" link --manifest "$dir/AndroidManifest.xml" -I "$android_jar" -o "$dir/unsigned.apk"
  local sign=("$apksigner" sign --v4-signing-enabled false --out "$out/$name.apk")
  case $key in
    none) cp "$dir/unsigned.apk" "$out/$name.apk" ;;
    debug) "${sign[@]}" "${debug_signer[@]}" "$dir/unsigned.apk" ;;
    throwaway) "${sign[@]}" "${throwaway_signer[@]}" "$dir/unsigned.apk" ;;
    rotated)
      "${sign[@]}" "${throwaway_signer[@]}" --next-signer "${debug_signer[@]}" --lineage "$lineage" \
        "$dir/unsigned.apk"
      ;;
    two) "${sign[@]}" --v3-signing-enabled false "${debug_signer[@]}" --next-signer "${throwaway_signer[@]}" \
      "$dir/unsigned.apk" ;;
    *)
      echo "unknown key $key" >&2
      exit 2
      ;;
  esac
}

fixture newer dev.eldershell.app 1000000 debug false
fixture newer_debuggable dev.eldershell.app 1000000 debug true
fixture other_key dev.eldershell.app 1000000 throwaway false
fixture lower dev.eldershell.app 1 debug false
fixture other_package dev.eldershell.fixture 1000000 debug false
fixture unsigned dev.eldershell.app 1000000 none false
fixture rotated dev.eldershell.app 1000000 rotated false
fixture two_signers dev.eldershell.app 1000000 two false
repo='<meta-data android:name="dev.eldershell.updateRepository" android:value="owner/repo" />'
fixture repository dev.eldershell.app 1000000 debug false "$repo"
fixture repository_twice dev.eldershell.app 1000000 debug false "$repo$repo"
fixture repository_empty dev.eldershell.app 1000000 debug false \
  '<meta-data android:name="dev.eldershell.updateRepository" android:value="" />'
fixture repository_elsewhere dev.eldershell.app 1000000 debug false \
  '<activity android:name="x.A"><meta-data android:name="dev.eldershell.updateRepository" android:value="a/b" /></activity>'
