# Updates and releases

How the app updates itself from GitHub Releases, and how a release is signed, numbered and published.

## Updates

The app can update itself from the GitHub Releases of one repository; installing needs Device Owner. The updater and
the [Telegram reports](reports.md#reports-over-telegram) (off by default) are the app's only uses of the network.

**Switching it off.** The repository is fixed at build time with the Gradle property `eldershell.updateRepository`
(`owner/name`, for example in `~/.gradle/gradle.properties` or with `-P`). Empty, the default, means updates are off
and the updater never connects to anything. Packaging a release without a repository fails unless
`-Peldershell.noUpdates=true` says this is intended: such a release would never look for an update again on the
phones it reaches. On one phone, updates are switched off in the admin area: Updates -> "Channel" -> "Off: no
updates". An imported settings file can change the update settings, never the repository. Private repositories are
not supported.

**What is contacted and what is sent.** About every 6 hours the app loads the list of releases from `api.github.com`;
only when a version is about to be installed does it download the optional checksum file and the APK. It sends no
account, token, device ID or version; GitHub sees the phone's IP address, the time and the updater's name, like for any
download. Only HTTPS to `api.github.com` and hosts ending in `.githubusercontent.com` is allowed, also for redirects,
and download sizes are bounded.

### Only over Wi-Fi

The per-device setting "Only over Wi-Fi" is on by default, because the person has no data flat rate and a debug APK
is about 33 MB. While it is on, updates and Telegram reports wait for a network that Android does not count as
metered, and each request stays bound to that network, so it cannot fall over to mobile data.

The app relies on Android's metered flag. Mobile data is normally metered, and so is a Wi-Fi network marked as
metered in Android's Wi-Fi settings. Android usually marks another phone's hotspot as metered by itself; a mobile
Wi-Fi router counts as Wi-Fi unless it is marked as metered by hand (as Device Owner, only in maintenance mode).
Limits: a little data can still go over mobile data before Android reports a network change, and a VPN that hides
its underlying network is judged by its own metered flag. Over a metered network, "Check for updates now" and
"Update now" ask first; confirming allows that one check or run only. Data roaming is never touched.

### Which version is installed

"Stable" (the default) takes releases not marked as pre-release, once they have
been published for the waiting time (1 to 30 days per phone, default 7; a wrong phone clock cannot shorten it).
"Beta" takes pre-releases too, without the waiting time. The highest versionCode above the installed one wins.

Before installing, the downloaded APK must be the same package with exactly the versionCode of its file name, newer
than the installed version, and signed with exactly the same certificate (a changed or rotated key is refused). It
must be built for the same update repository (see [Moving the update repository](#moving-the-update-repository)),
must not be debuggable or test-only unless the installed app is, and must match the release's checksum if it has
one. Android checks the signature again when it installs.

### When it is installed

Automatically only within the installation time at night (default 02:00 to 05:00, adjustable per phone), with
the screen off, at least 10 minutes after the phone started, and with the phone's clock within 2 hours
of GitHub's. Always required, also for "Update now": the app is Device Owner, maintenance mode is not active, the
phone was unlocked since it started, no call is going on or ended less than 5 minutes ago, the battery is at least
30 % (charging or not), and there is enough free storage. The conditions are checked again right before
the install starts.

The install is silent; the app restarts by itself and keeps Device Owner, restrictions, home screen and settings.
"Update now" in the admin area installs the available version at once, also by day, after a
confirmation; it runs only while the admin stays in the admin area. Without Device Owner nothing is checked or
downloaded and the admin area says "Updates paused"; updates go on once the app is Device Owner again.

### If something goes wrong

The steps are in the event log, and the admin area's Updates section shows the installed and available version, the
last check, the next planned installation, and the last result and error in words.

- **Giving a version up.** A version whose download, verification or installation fails 3 times for reasons of its
  own is not tried again automatically; failures such as no network or server errors do not count. The installer's
  generic error (which Android also reports for problems of the phone itself) is counted apart: a version is given up
  after 5 of them, each after its own check, so this takes several nights. A lower version is still tried, so an
  unreachable newest release does not block an older good one. While nothing else is to install, "Update now" offers
  the given-up version for one more try by hand; a faulty version (see "Trial") is never offered.
- **Trial.** For 48 hours after an update the new version is on trial. If it crashes 3 times or triggers the
  crash-loop escape in that time, it is marked faulty and never installed again. A phone clock that is wrong at the
  install or after a restart can stretch or end the trial early.
- **There is no rollback.** Android cannot go back to the previous version without deleting the app's data, so a
  faulty version stays until a newer one replaces it: publish a fixed release with a higher versionCode. Such a
  release is also installed during the [crash-loop escape](device-owner.md#crash-loop-escape), under the same
  conditions. The escape ends with "Turn restrictions back on" or by itself under the conditions listed there.

### Moving the update repository

Phones accept a release built for another repository only if their installed build names it:

1. In the old repository, publish a release built with `-Peldershell.updateRepositorySuccessor=<new owner>/<new name>`
   (next to the old `eldershell.updateRepository`) and wait until the phones run it.
2. Publish the first release built for the new repository in the old repository as well (the phones still read the
   old one). They accept it, and from then on they read the new repository.

Without the transitional release, a move needs a visit to every phone.

### Publishing a release

1. Raise `appVersionCode` (see [Raising the version](#raising-the-version)), add the version to `CHANGELOG.md`, commit,
   build and sign the release APK with the same key as the installed app (see [Release signing](#release-signing)), with
   `-Peldershell.updateRepository=<owner>/<name>` (the name as GitHub shows it, without `.git`; the build refuses
   anything else).
2. Create a GitHub release with any tag (for example `v0.3.0`; it is only shown). Attach the APK as exactly
   `eldershell-<versionCode>.apk`, for example `eldershell-7.apk`. One such APK per release; drafts are ignored,
   two releases with the same versionCode are both ignored.
3. Optional: attach `eldershell-<versionCode>.apk.sha256` containing the SHA-256 in hex (the output of `sha256sum`
   is fine).
   Steps 2 and 3 on the command line, with GitHub's `gh` from the Nix shell (once: `gh auth login`):
   `gh release create v0.3.0 eldershell-7.apk eldershell-7.apk.sha256 --notes-file notes.md`.
4. Mark it as pre-release (`--prerelease`) to reach only phones on "Beta"; otherwise phones on "Stable"
   install it after their waiting time (at the next installation time after that).

`scripts/release.sh` does the build of step 1 after the commit: it builds the APK, checks it (signed with the same
key as an earlier release, version, size, not a debug build, not the default PIN, the update repository, built from
the commit) and stores it with its checksum, and writes the release notes (the text of the version's CHANGELOG.md section) next
to it as `eldershell-<versionCode>.notes.md`. It publishes nothing; it prints the commands for the tag and for steps 2
to 4, with `--notes-file`. `./gradlew check` fails if the newest CHANGELOG.md entry is not the version in
`app/build.gradle.kts`. `scripts/release.sh --help` lists the options.

With the default waiting time a stable release reaches the phones 7 to 8 days after publication. A stable release
that turns out faulty cannot be undone on phones that already installed it: publish it as pre-release first and test
it on one phone on "Beta".

### Testing the updater

A debug build can point the updater at a local test server instead of GitHub (loopback addresses only); a release
build cannot. The server serves one release; the emulator reaches it through `adb reverse`:

```sh
java scripts/UpdateTestServer.java --port 8765 --apk <apk> --code <versionCode> [--checksum] [--prerelease]
adb reverse tcp:8765 tcp:8765
```

The debug hooks are listed in `app/src/debug/kotlin/dev/eldershell/app/update/DebugUpdateReceiver.kt`. A test APK
for N+1 is built with `-Peldershell.versionCode=<N+1> -Peldershell.debugTestOnly=false`.

Against the real GitHub, a release build installed the next release by itself on the emulator and twice on
the Redmi (HyperOS; the first time on the charger). Not verified: how conditional requests count against the rate
limit. Not tested on One UI, or on HyperOS without the charger: battery management may delay the hourly job.

## Raising the version

For every release APK, raise `appVersionCode` by 1 at the top of `app/build.gradle.kts` (Android only installs an
update with a higher code) and adjust `appVersionName` (e.g. `0.2.0` -> `0.3.0`), then commit and only then build.
The commit hash is shown under Diagnostics -> "Commit"; `-dirty` means that uncommitted changes were included in the
build, `unknown` that no git was available.

The version name is only shown; the project's releases choose it like this:

- last number (`0.2.4` -> `0.2.5`): fixes and small additions that change nothing on a phone already set up,
- middle number (`0.2.5` -> `0.3.0`): a new function or a new schema version of the settings file,
- `1.0.0`: once a phone runs in daily use with the person it is meant for.

## Release signing

Without a key, release builds are unsigned and cannot be installed. The person who looks after the phone signs with
their own key, outside the repository; no key must ever be checked in. The build reads four Gradle properties, for
example from `~/.gradle/gradle.properties`:

```
eldershell.signing.storeFile=/path/to/key.jks
eldershell.signing.storePassword=...
eldershell.signing.keyAlias=...
eldershell.signing.keyPassword=...
```

A key can be created once with `keytool` from the Nix shell, outside the repository, for example:

```sh
nix develop -c keytool -genkeypair -keystore /path/to/key.jks -alias eldershell \
  -keyalg RSA -keysize 2048 -validity 10000
```

It asks for one password (twice) and for name and place details (any values; answer `yes` at the end). With this
command, `keyAlias` is `eldershell` and the one password is both `storePassword` and `keyPassword`.

**Keep the key file and the password safe and back them up.** Every later update must be signed with this key, and
Android refuses an update signed with another one (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).

If none of the four properties is set, release APKs stay unsigned. If only some are set, the build fails and names
the missing ones. A release APK signed with a throwaway key was built, provisioned, updated by hand and removed again
on the Android 15 emulator; not yet on a real phone.
