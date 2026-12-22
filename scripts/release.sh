#!/usr/bin/env bash
# Builds the release APK of the committed version, checks it and stores it with its checksum (docs/updates.md,
# "Publishing a release"). Nothing leaves this machine: the tag, the push and the GitHub release stay steps by hand,
# and the script prints them. It never reads or handles the signing key: Gradle signs the APK with the
# eldershell.signing.* properties of the person who runs it.
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: scripts/release.sh --repository <owner>/<name> --out <dir>
                          (--previous <apk> | --first-release) [options]

Run it in the Nix shell, on the commit to release: branch main, nothing uncommitted, the version raised in
app/build.gradle.kts and listed in CHANGELOG.md as "## <versionName> (<versionCode>)". No other Gradle build may
run at the same time.

  --repository <owner>/<name>  the GitHub repository whose releases the phones read (eldershell.updateRepository)
  --out <dir>                  where eldershell-<versionCode>.apk and its .sha256 are stored; an existing file is
                               never overwritten
  --previous <apk>             the APK of an earlier release: the new one must carry the same signing certificate,
                               or no phone installs it
  --first-release              there is no earlier release to compare the certificate with

Options:
  --admin-pin <digits>  builds with this admin PIN and checks that it opens the APK. Only for a PIN that is public
                        anyway (other users of this machine can see the command line); keep a secret PIN in
                        ~/.gradle/gradle.properties and leave this out.
  --verify-only <apk>   build nothing: run the checks on this APK against the current commit and version and store
                        nothing (--out is not needed)
  -h, --help            this text
EOF
}

die() {
  echo "release.sh: $*" >&2
  exit 1
}

REPOSITORY=""
OUT_DIR=""
PREVIOUS=""
FIRST_RELEASE=false
ADMIN_PIN=""
VERIFY_ONLY=""

need_value() {
  [[ $# -ge 2 && -n $2 ]] || die "$1 needs a value (see --help)."
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --repository) need_value "$@"; REPOSITORY=$2; shift 2 ;;
    --out) need_value "$@"; OUT_DIR=$2; shift 2 ;;
    --previous) need_value "$@"; PREVIOUS=$2; shift 2 ;;
    --first-release) FIRST_RELEASE=true; shift ;;
    --admin-pin) need_value "$@"; ADMIN_PIN=$2; shift 2 ;;
    --verify-only) need_value "$@"; VERIFY_ONLY=$2; shift 2 ;;
    -h | --help) usage; exit 0 ;;
    *) die "unknown argument: $1 (see --help)." ;;
  esac
done

[[ $REPOSITORY =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]] || die "--repository must be <owner>/<name>."
if [[ -n $PREVIOUS && $FIRST_RELEASE == true ]]; then die "--previous and --first-release contradict each other."; fi
if [[ -z $PREVIOUS && $FIRST_RELEASE == false ]]; then die "give --previous <apk>, or --first-release."; fi
if [[ -n $PREVIOUS && ! -f $PREVIOUS ]]; then die "--previous: no such file: $PREVIOUS"; fi
if [[ -n $ADMIN_PIN && ! $ADMIN_PIN =~ ^[0-9]{1,8}$ ]]; then die "--admin-pin must be 1 to 8 digits."; fi
if [[ -n $VERIFY_ONLY ]]; then
  [[ -f $VERIFY_ONLY ]] || die "--verify-only: no such file: $VERIFY_ONLY"
else
  [[ -n $OUT_DIR ]] || die "--out <dir> is missing."
fi

cd "$(dirname "$0")/.."

for tool in git java sha256sum; do
  command -v "$tool" >/dev/null || die "$tool is not on the PATH. Run this inside nix develop."
done
[[ -n ${ANDROID_HOME:-} ]] || die "ANDROID_HOME is not set. Run this inside nix develop."
BUILD_TOOLS=$(find -L "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)
AAPT2="$BUILD_TOOLS/aapt2"
APKSIGNER="$BUILD_TOOLS/apksigner"
[[ -x $AAPT2 && -x $APKSIGNER ]] || die "aapt2 or apksigner not found in $ANDROID_HOME/build-tools."

# --- The commit and the version -------------------------------------------------------------------------------------

[[ -z $(git status --porcelain) ]] || die "there are uncommitted changes. Commit first: the APK names its commit."
COMMIT=$(git rev-parse --short HEAD)

VERSION_CODE=$(sed -n 's/^val appVersionCode = \([0-9][0-9]*\)$/\1/p' app/build.gradle.kts)
VERSION_NAME=$(sed -n 's/^val appVersionName = "\([0-9A-Za-z._-][0-9A-Za-z._-]*\)"$/\1/p' app/build.gradle.kts)
[[ -n $VERSION_CODE && -n $VERSION_NAME ]] || die "appVersionCode or appVersionName not found in app/build.gradle.kts."
# The updater reads eldershell-<versionCode>.apk only with one to nine digits and no leading zero (Releases.kt).
[[ $VERSION_CODE =~ ^[1-9][0-9]{0,8}$ ]] || die "versionCode $VERSION_CODE: the updater reads 1 to 999999999 only."
TAG="v$VERSION_NAME"
APK_NAME="eldershell-$VERSION_CODE.apk"

# The lines of this version's CHANGELOG.md section: the text of the GitHub release.
release_notes() {
  awk -v heading="## $VERSION_NAME ($VERSION_CODE)" '
    index($0, heading) == 1 { inside = 1; next }
    inside && /^## / { exit }
    inside { print }
  ' CHANGELOG.md | sed -e '/./,$!d'
}

# The signing certificate's SHA-256 of an APK; fails if the APK is unsigned or its signature does not verify.
certificate_of() {
  local certs
  certs=$("$APKSIGNER" verify --print-certs "$1" 2>/dev/null) || return 1
  certs=$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<<"$certs")
  [[ -n $certs ]] || return 1
  echo "$certs"
}

# The updater skips a larger APK (ReleaseJson.MAX_APK_BYTES).
readonly MAX_APK_BYTES=$((64 * 1024 * 1024))

# Prints one line per problem of the APK $1; returns 1 if there is any.
verify_apk() {
  local apk=$1 problems=0 badging manifest certificate previous_certificate previous_code built_for size
  problem() {
    echo "PROBLEM: $*"
    problems=$((problems + 1))
  }

  if certificate=$(certificate_of "$apk"); then
    if [[ -n $PREVIOUS ]]; then
      if ! previous_certificate=$(certificate_of "$PREVIOUS"); then
        problem "the signature of --previous does not verify: $PREVIOUS"
      elif [[ $certificate != "$previous_certificate" ]]; then
        problem "signed with another key than --previous: no phone would install this update"
      fi
      previous_code=$("$AAPT2" dump badging "$PREVIOUS" 2>/dev/null | sed -n "1s/.* versionCode='\([0-9]*\)' .*/\1/p")
      if [[ ! $previous_code =~ ^[0-9]{1,9}$ ]]; then
        problem "the versionCode of --previous cannot be read: $PREVIOUS"
      elif ((10#$previous_code >= 10#$VERSION_CODE)); then
        problem "--previous has versionCode $previous_code, not below $VERSION_CODE: it is no earlier release"
      fi
    fi
  else
    problem "the APK is unsigned or its signature does not verify (release signing: docs/updates.md)"
  fi

  if badging=$("$AAPT2" dump badging "$apk" 2>/dev/null); then
    grep -q "^package: name='dev.eldershell.app' versionCode='$VERSION_CODE' versionName='$VERSION_NAME' " \
      <<<"$badging" || problem "not dev.eldershell.app $VERSION_NAME ($VERSION_CODE): $(head -n 1 <<<"$badging")"
  else
    problem "aapt2 cannot read the APK"
  fi

  size=$(stat -c %s "$apk")
  if ((size > MAX_APK_BYTES)); then problem "the APK has $size bytes: the updater skips one over $MAX_APK_BYTES"; fi

  if manifest=$("$AAPT2" dump xmltree --file AndroidManifest.xml "$apk" 2>/dev/null); then
    if grep -Eq 'android:(testOnly|debuggable)\([^)]*\)=true' <<<"$manifest"; then
      problem "the APK is testOnly or debuggable (a debug build?)"
    fi
    # The repository the installed app compares an update with (meta-data dev.eldershell.updateRepository).
    built_for=$(grep -A 1 'android:name([^)]*)="dev.eldershell.updateRepository"' <<<"$manifest" |
      sed -n 's/.*android:value([^)]*)="\([^"]*\)".*/\1/p')
    if [[ $built_for != "$REPOSITORY" ]]; then
      problem "built for the update repository \"$built_for\", not $REPOSITORY"
    fi
  else
    problem "aapt2 cannot read the manifest"
  fi

  if [[ -n $ADMIN_PIN ]]; then
    java scripts/ReleaseApkCheck.java "$apk" "$REPOSITORY" "$COMMIT" "$ADMIN_PIN" || problems=$((problems + 1))
  else
    java scripts/ReleaseApkCheck.java "$apk" "$REPOSITORY" "$COMMIT" || problems=$((problems + 1))
  fi

  [[ $problems -eq 0 ]]
}

if [[ -n $VERIFY_ONLY ]]; then
  if verify_apk "$VERIFY_ONLY"; then
    echo "OK: $VERIFY_ONLY passes the checks for $VERSION_NAME ($VERSION_CODE), commit $COMMIT."
    exit 0
  fi
  die "$VERIFY_ONLY does not pass the checks."
fi

# --- Before the build: everything that would make the release useless -----------------------------------------------

[[ $(git rev-parse --abbrev-ref HEAD) == main ]] || die "not on branch main."
[[ -n $(release_notes) ]] || die "CHANGELOG.md has no section \"## $VERSION_NAME ($VERSION_CODE)\" with text."
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  die "the tag $TAG exists already. Raise the version (docs/updates.md, \"Raising the version\")."
fi
if [[ -e $OUT_DIR/$APK_NAME || -e $OUT_DIR/$APK_NAME.sha256 ]]; then
  die "$OUT_DIR/$APK_NAME (or its .sha256) exists already: it is not overwritten."
fi

# --- Build and check ------------------------------------------------------------------------------------------------

BUILT="app/build/outputs/apk/release/app-release.apk"
rm -f "$BUILT"
gradle_args=(assembleRelease "-Peldershell.updateRepository=$REPOSITORY")
if [[ -n $ADMIN_PIN ]]; then gradle_args+=("-Peldershell.adminPin=$ADMIN_PIN"); fi
./gradlew "${gradle_args[@]}"
[[ -f $BUILT ]] || die "the build made no $BUILT. Without release signing it is only app-release-unsigned.apk \
(docs/updates.md, \"Release signing\")."
[[ -z $(git status --porcelain) ]] || die "the working tree changed during the build."

verify_apk "$BUILT" || die "the built APK does not pass the checks. Nothing was stored."

# Stored without overwriting, and compared with the checked APK afterwards.
mkdir -p "$OUT_DIR"
stored_is_checked() {
  cmp -s "$BUILT" "$OUT_DIR/$APK_NAME" &&
    [[ $(cut -d ' ' -f 1 "$OUT_DIR/$APK_NAME.sha256") == "$(sha256sum <"$BUILT" | cut -d ' ' -f 1)" ]]
}
cp --no-clobber "$BUILT" "$OUT_DIR/$APK_NAME"
(
  set -o noclobber
  cd "$OUT_DIR" && sha256sum "$APK_NAME" >"$APK_NAME.sha256"
) || die "$OUT_DIR/$APK_NAME.sha256 appeared during the build: it is not overwritten."
stored_is_checked || die "$OUT_DIR/$APK_NAME is not the APK that was just checked (did it appear during the build?)."
echo "Built and checked: $OUT_DIR/$APK_NAME ($VERSION_NAME, versionCode $VERSION_CODE, commit $COMMIT)."
NOTES_FILE="$OUT_DIR/eldershell-$VERSION_CODE.notes.md"
if [[ -e $NOTES_FILE ]]; then
  echo "Release notes: $NOTES_FILE exists already and is not overwritten; check that it is this version's text."
else
  release_notes >"$NOTES_FILE"
  echo "Release notes of $VERSION_NAME written to $NOTES_FILE (the text of its CHANGELOG.md section)."
fi
cat <<EOF
Nothing was tagged, pushed or published. To publish (docs/updates.md, "Publishing a release"):
  git tag -s $TAG -m "ElderShell $VERSION_NAME" $COMMIT
  git push origin main $TAG
  gh release create $TAG --repo $REPOSITORY --verify-tag --prerelease --title "ElderShell $VERSION_NAME" \\
    --notes-file $(printf '%q' "$NOTES_FILE") $(printf '%q' "$OUT_DIR/$APK_NAME") $(printf '%q' "$OUT_DIR/$APK_NAME.sha256")
Leave out --prerelease for a release that phones on "Stable" install too.
EOF
