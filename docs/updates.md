# Updates and releases

How the app updates itself from GitHub Releases, and how a release is signed, numbered and published.

## Updates

The app can update itself from the GitHub Releases of one repository. This and the Telegram reports (see [Reports over Telegram](reports.md#reports-over-telegram),
off by default) are the app's only uses of the network (permission `INTERNET`); without a repository
in the build the updater never connects to anything.

**Switching it off.** The repository is fixed at build time with the Gradle property `eldershell.updateRepository`
(`owner/name`, for example in `~/.gradle/gradle.properties` or with `-P`). Empty (the default) means updates are
off: the admin area says "None in this build: updates are off" and no job is scheduled. Packaging a release without
a repository fails unless `-Peldershell.noUpdates=true` says that this is intended (such a release would never look
for an update again on the phones it reaches). On one phone they can also
be switched off in the admin area: Updates -> "Which versions" -> "Off: no updates". An imported settings file can
change the channel, the waiting time, the installation time and "Only over Wi-Fi", never the repository. Private
repositories are not supported.

**Only over Wi-Fi.** The per-device setting "Only over Wi-Fi" (key `only_unmetered_network`, settings schema 4,
default on: the person has no data flat rate, and a debug APK is about 33 MB) makes the app's own network traffic
wait for an unmetered network: the network Android uses at that moment must have `NET_CAPABILITY_NOT_METERED`. The
app relies on Android's metered flag and has no hotspot detection of its own. Mobile data is normally metered, and so is
a Wi-Fi network marked as metered in Android's Wi-Fi settings. Android usually marks another Android phone's hotspot
as metered by itself, but a mobile Wi-Fi router, or any hotspot Android does not recognise as one, counts as Wi-Fi
unless it is marked as metered by hand in Android's Wi-Fi settings; with ElderShell as Device Owner that marking needs
maintenance mode (the Wi-Fi restriction `no_config_wifi` keeps it from being stored, seen on the emulator). No network
at all, or one whose state cannot be read, holds the traffic back as well (reason `no_network`). Data roaming is not
touched (the app never changes it). The rule is one small pure function (`net.NetworkUse`), which the Telegram
reports follow as well; it is asked right before each request (the release list, the checksum file, the APK).
While it holds (setting on, no allowance from the admin), every connection of a request is opened on the very
unmetered network the rule allowed (`net.SystemNetwork.route`: `Network.openConnection`), including every redirect
hop, so neither the DNS lookup nor the TCP connection can fall over to mobile data; the rule is asked again before
each hop and between the blocks of every body (at the end of a body with a fresh look at the network, as a body
cut short by a change may end like a whole one), and a network callback (registered for the request's lifetime,
always unregistered after it) stops the transfer at once when that network is lost or loses `NOT_METERED`: the open
connection is disconnected. A look at the network every second, and the updater's own every 5 seconds during the
download, are the backstop. What can still go over a metered network in the worst case: what arrives between the
change and Android's report of it, plus the one block being read (the rule is asked before every block of 64 KB);
the redirect or the headers of a request already opened may still complete; and everything a VPN carries if the VPN
does not report its underlying network to Android (then Android, and so the app, sees only the VPN's own metered
flag). That the disconnect also ends a read that is waiting for data was only tested with a stand-in connection on
the JVM, not on a phone. With the setting off, or for a run the admin allowed over mobile data, the default network
is used as Android chooses it. The hourly job (`JobInfo.NETWORK_TYPE_UNMETERED` while the setting is on,
`NETWORK_TYPE_ANY` while it is off; a change of the setting replaces the scheduled job, and so does the first load
of the settings after a start that could not read them) only starts on such a network, but a job constraint only
holds at its start and the admin's actions do not go through the job, hence the check in the run itself. A run held
back this way is "blocked" (reason `no_unmetered_network` or `no_network`, never a network name): no check is
recorded, no failed attempt counted, the back-off stays as it was. The same holds for a request that fails because
the network was lost or became metered meanwhile (the release list, the checksum file, the APK): the run waits, the
partial file is deleted, and nothing counts as a failure. The admin area shows in the Updates section why updates
wait: on mobile data "Waiting for Wi-Fi"; on a Wi-Fi marked as metered that this Wi-Fi is marked as metered and how
to go on (unmark it in Android's Wi-Fi settings, in maintenance mode, or switch "Only over Wi-Fi" off); without a
network "No network". "Check for updates now" and "Update now" over a metered network ask first ("Check" says that
only the small list of versions is loaded; "Update now" names the size of the APK); confirming allows exactly that
one check or run over it (never stored), declining does nothing. What the question says is fixed when it opens: a
refresh of the screen meanwhile can only take the allowance away. Without a network nothing offers mobile data; the
check or run is held back and says "no network". A check held back this way leaves no "last try waited" line, as it
was no install try. Switching the setting off asks first. Settings that cannot be read count as on.

**What is contacted, when, and what is sent.**

- About every 6 hours, only over Wi-Fi unless "Only over Wi-Fi" is off (an hourly job asks whether a check is due; errors wait 30 minutes, doubling up to 24 hours;
  a GitHub rate limit waits as long as GitHub says, 1 to 24 hours): `GET
  https://api.github.com/repos/<owner>/<name>/releases?per_page=10`. Only when a version is about to be installed:
  the optional checksum file and then the APK as release assets (`/repos/<owner>/<name>/releases/assets/<id>`), which
  GitHub redirects to its download host.
- Sent: the fixed User-Agent `ElderShell-Updater`, the headers `Accept` and `X-GitHub-Api-Version`, and the `ETag`
  of the last answer (`If-None-Match`). No account, token, device ID, version or other data. GitHub sees the
  phone's IP address and the time, like for any download.
- Only HTTPS on port 443 to `api.github.com` and hosts ending in `.githubusercontent.com`, with the system's
  certificate authorities; every redirect is checked against the same list (at most 3). Sizes are bounded (list
  1 MiB, checksum 1 KiB, APK 64 MiB and exactly the size the release announces).

**Which version is installed.** "Tested versions only" (technically the `stable` channel, the default) takes
releases that are not marked as pre-release, and only once they have been published for the waiting time (1 to 30
days per phone, default 7; the time is the earlier of the phone's clock and GitHub's clock at the last check, so a
wrong phone clock cannot shorten it). "Also early versions" (`beta`) takes pre-releases too, at once. The highest
versionCode above the installed one wins. Switching to early versions or shortening the waiting time asks first.

**Before installing,** the downloaded APK must be the same package, carry exactly the versionCode of its file name,
be newer than the installed one and be signed with exactly the same certificate as the installed app (a changed or
rotated key is refused, and so is an APK with several signers). A debuggable or test-only APK is installed only if the installed app is
debuggable or test-only as well: the two flags are read by the app's own bounds-checked reader straight from the
`AndroidManifest.xml` in the APK file (never from a cache), only after package, versionCode and certificate passed; a
manifest that cannot be read, or that names another package or versionCode, counts as both set.
An installed build with a repository also refuses an APK built for another
repository (a typo, a fork, a renamed repository, `-Peldershell.noUpdates=true`) or for none: the repository is a
`<meta-data>` entry of the APK's manifest, read like the flags (compared without regard to case, like GitHub names);
otherwise such a release would end updates on every phone it reaches. Such a refusal counts towards giving the version up.

**Moving the update repository.** Phones accept a release built for another repository only if their installed build
names it: first publish, in the old repository, a release built with
`-Peldershell.updateRepositorySuccessor=<new owner>/<new name>` (next to the old `eldershell.updateRepository`) and
wait until the phones run it. Then publish the first release built for the new repository in the old repository as
well (the phones still read the old one): they accept it, and from then on they read the new repository. Without
the transitional release a move needs a visit to every phone.

If the release has a checksum (the asset digest GitHub reports, a `.sha256` file, or both), each must match; the
`.sha256` file is fetched before the APK, so a release whose checksum file is gone costs no APK download. Android
checks the signature again when it installs (it never installs a differently signed update over an app); it refuses
a lower versionCode but would accept the same one, so the strictly higher versionCode is the app's own rule.

**When it is installed.** Automatically only within the installation time at night (default 02:00 to 05:00, per
phone between 20:00 and 08:00, 1 to 8 hours), while charging, screen off, at least 10 minutes after the phone
started, and with the phone's clock within 2 hours of GitHub's. Always: the app is Device Owner, maintenance mode
is not active (an unreadable maintenance state counts as active), the phone was unlocked since it started, no call is going on (phone
or internet call, or a SIM ringing or in a call) or ended less than 5 minutes ago (calls are watched from the start
of the app's process, independent of the volume guard; a process that started less than 5 minutes ago waits until 5
minutes have passed, and the hourly job then tries once more within the same run, so a process started by the job
at night still installs), battery at least 30 % while
charging (50 % without), and free storage at least three times the APK plus 50 MiB before the download (two times
plus 50 MiB once the APK is downloaded and takes its own share). Copying the APK into the install session takes
seconds, so all conditions of the run (those of "Update now" for "Update now") are asked again after the copy and
once more right before the install starts, after the "install started" event was written, except the storage rule
(the copy took its own share); while "Remove Device Owner" is under way, the app counts as no Device Owner. A
condition that no longer holds then gives the copy up. A run stopped once the APK is downloaded (by a condition, or
because it was given up) writes to the event log that the install did not start, with the reason (not counted); a
run stopped before (no network, given up during the download) counts nothing either and leaves its "download started"
entry as the last one. Once the APK download has begun, a stopped run downloads again only after the next
successful check, as after a failure: at most one APK download per check, also when a condition comes and goes
("Update now" makes that check itself, unless the last check is less than a minute ago). The next check comes only at
its normal time (hours later): a phone that has Wi-Fi and the install conditions only in a narrow window at night gets
about one download attempt per night while something keeps stopping it. The install is silent (the app is Device Owner, `PackageInstaller`); the app restarts by
itself afterwards and keeps Device Owner, restrictions, home screen and settings. "Update now" in the admin area
installs the available version at once, also by day and without charger, after a confirmation that names the
version; the conditions in the "always" list still apply (right after the app started, "Update now" says so and
asks to try again in a few minutes). It runs only while the admin waits: if another update step is queued or
running it reports "busy" instead of queueing; leaving the admin area (Home, power button, a call) gives the run up,
and nothing is installed after that, unless the app's call to the system that starts the install had already begun
(the one short window left; the same holds for a stopped job and for a call that starts at that moment).

**If something goes wrong.** Every step is in the event log (check result when it changes, download started,
verification refused, install started (written to disk before the install session is committed, which may end the
process at once; the write waits at most 3 x 0.3 s for the log's locks and never holds the install back), installed,
failed, faulty version). A failure that cannot be stored (the app's storage full) is not counted and has no "failed"
entry (a refused verification has its own entry with the cause); a later step resets the try without an entry,
records it as interrupted or tries it again, and an install still unresolved ends as `no_result` only if the version
is not installed and there is no active install session or the app cannot verify that it is still within the
allowed install time. A version whose own download (its
APK or its checksum file answers HTTP 404 or 410, the APK announces another length or sends more bytes than the release
says, the checksum file is larger than 1 KiB), verification (package, version, certificate, flags, checksum) or
installation fails 3 times is not tried again (failures that are not the version's fault, such as no network,
timeouts, a transfer that ends early, server errors, rate limits, a refused redirect or a blocked condition, do not
count; after any failure the next try waits for the next successful
check: "Update now" makes that check itself, also when the last check failed, unless the last check is less than a
minute ago or GitHub's rate limit still runs, which the admin area says in words, with when to try again). The app remembers at most 20 such given-up versions (the one given up longest ago is forgotten first, whatever
its versionCode, and versions at or below the installed one are dropped); a lower version than a given-up one is still
tried, so an unreachable newest release does not block an older good one. Another installed version (by the update
or any other way, including the first start of a build that keeps this record after one that did not) or another
repository starts this afresh: the given-up versions, the counted failures and the
stored release list are dropped, and the next run checks at once (unless the last check failed and its waiting time
still runs), so the new build judges every release itself (for example one built for the next repository, see
"Moving the update repository"). For 48 hours after an update the new version is on trial
(measured with the phone's uptime clock until the next restart, so a corrected phone clock does not end it early;
after a restart with the phone's clock behind the install time, the trial goes on until the clock has caught up or
the phone has been running for 48 hours since that restart). The end of the trial is taken from GitHub's clock when
a check in the same phone start gave one, so a phone clock far ahead at the install does not stretch it. Once the
app sees the trial over (at every start of the app, every update run or check, every refresh of the admin area's
screens, every look of the crash-loop escape's own job, and at a crash), it stores that before the escape may end on
it, so a later restart with a wrong clock (a phone whose battery ran empty) never puts the version on trial again. A
trial whose start could not tell the phone start (its count unreadable then) also ends once the uptime clock has gone
on by 48 hours since the start; one whose start could not read the uptime clock ends by the phone's clock only. A
version with 3 counted crashes whose faulty mark could not be stored is never recorded as passed and keeps the
crash-loop escape; while the trial runs the next crash tries the mark again, once it is over the next of these looks
other than a crash does (never on the way to lifting the restrictions). Limits: a
phone clock ahead at the install with no GitHub time in that phone start stretches the stored end; a phone that is
then restarted again and again before 48 hours keeps the trial until its clock reaches that end. A phone clock
wrongly ahead after a restart ends the trial for good. If the end cannot be stored (the app's storage full), the
admin area can still show the trial as over; after a restart with the clock behind, the trial can run again, and its
crashes count if their count can be stored. The end date the admin area shows is the stored one: off by as
much as the phone clock was wrong at the install. If a version on trial crashes 3 times or triggers the crash-loop escape, it is marked faulty and never installed again. Crashes
right after the update, before the app has registered the install, count as well (the crash handler and the
install registration share one lock, which the registration holds only for its write, or its two writes when the
version is already marked faulty, and the updater only to drop the trial of a version no longer installed or to
record that a trial is over; the crash
handler waits
for it at most 0.3 seconds); a version already marked faulty is never on trial again. An install session that a
killed process left behind (with its copy of the APK) is abandoned at the next start of the app. **There is no rollback:** Android
cannot go back to the previous version without deleting the app's data, so a faulty version stays until a newer one
replaces it (publish a fixed release with a higher versionCode). The crash-loop escape does not stop updates: such a
fixed release is installed during the escape as well, at night or with "Update now", under the same conditions
(only a version higher than the installed one, never a faulty or given-up one; the escape itself marks the crashing
version faulty if it is on trial). The escape stays active after the update until "Turn restrictions back on" in the
admin area, or until the new version has passed its trial without a crash (see [Crash-loop escape](device-owner.md#crash-loop-escape): then it ends by
itself). A higher version installed another way while
an install was pending (`adb install -r`) ends that install as `superseded`: the target is not recorded as installed,
counts no failure and gets no trial; a trial of a version that is no longer installed is dropped. The admin area
(Updates) shows the source, the installed version and commit, channel, waiting time, installation time, last check,
the available version ("none" only after a successful check of this version found no newer one; otherwise that updates are
off, that it is unknown because nothing was checked yet or the last check failed, or that the newer versions are
skipped), the next planned installation and what last held it back, "Only over Wi-Fi" and whether updates wait for
Wi-Fi now, the last result and error (in words, with the technical id as a detail), the installed version if it is
marked faulty (red, counted in "Device status") and earlier faulty versions that a newer one replaced (history,
without a red mark; the event log keeps them).

**Without Device Owner** nothing can be installed, so nothing is checked or downloaded either: every run of the hourly
job, "Check for updates now" and "Update now" stop before any request (`not_device_owner`; Device Owner that cannot be
read counts as missing; never stored as the reason a try waited), and the admin area says "Updates paused", plans no
installation and offers neither button (an owner check that failed reads "could not be checked", not "not Device
Owner"). The job itself stays scheduled (also after "Remove Device Owner"), so updates go on at its next run once the
app is Device Owner again. The one thing a run or check still does then is to delete a candidate APK that a start
before the first unlock could not delete; that happens at the first unlock anyway. Limit: if the first unlock cannot
tell whether that APK is still there, nothing looks again by itself; a later run of the job, "Check for updates now",
"Update now" or a start of the app after the unlock can resolve it (with "Only over Wi-Fi" on, a new run of the job
needs an unmetered network).

**Publishing a release.**

1. Raise `appVersionCode` (see "Raising the version"), commit, build and sign the release APK with the same key as
   the installed app (see "Release signing"), with `-Peldershell.updateRepository=<owner>/<name>` (the name as
   GitHub shows it, without `.git`; the build refuses anything else).
2. Create a GitHub release with any tag (for example `v0.3.0`; it is only shown). Attach the APK as exactly
   `eldershell-<versionCode>.apk`, for example `eldershell-7.apk`. One such APK per release; drafts are ignored,
   two releases with the same versionCode are both ignored.
3. Optional: attach `eldershell-<versionCode>.apk.sha256` containing the SHA-256 in hex (the output of `sha256sum`
   is fine).
4. Mark it as pre-release to reach only phones with "Also early versions"; otherwise phones on "Tested versions
   only" install it after their waiting time (at the next installation time after that).

Cadence: phones check about 4 times a day; with the default waiting time a stable release reaches them 7 to 8 days
after publication. Publishing a stable release that turns out faulty cannot be undone on phones that already
installed it; publish it as pre-release first and test it on one phone with "Also early versions".

**Testing (debug builds only).** A debug build may point the updater at a local test server instead of GitHub
(loopback addresses only, plain HTTP allowed only there; a release build has no such switch and refuses anything but
the HTTPS hosts above, which a unit test of the release configuration checks). `scripts/UpdateTestServer.java` serves
one release (`java scripts/UpdateTestServer.java --port 8765 --apk <apk> --code <versionCode> [--checksum]
[--prerelease]`); the emulator reaches it with `adb reverse tcp:8765 tcp:8765`. The debug hooks (tag
`ElderShellUpdate` in logcat), each as `adb shell am broadcast -n dev.eldershell.app/.update.DebugUpdateReceiver -a
<action>`: `update_base_url --es url http://127.0.0.1:8765`, `update_base_url_reset`, `update_status`,
`update_check [--ez metered true]`, `update_now --el code <versionCode> [--ez metered true]` (like "Check for
updates now" and "Update now"; `metered`: as if the admin confirmed this one check or run over mobile data),
`update_network` (the kind of active network and what the "Only over Wi-Fi" rule says now), `update_run`
(like the hourly job) and `update_reset` (forgets the stored update state). A test APK for N+1 is built with `-Peldershell.versionCode=<N+1>
-Peldershell.debugTestOnly=false` (Android refuses to install a test-only APK through `PackageInstaller`; release
builds refuse the version override).

Not verified against the real GitHub (only against a local test server): the exact redirect host of asset
downloads, whether the release list reports the `digest` field, and how GitHub counts conditional (304) requests
against the rate limit. Not tested on HyperOS or One UI, whose battery management may delay the hourly job.

## Raising the version

For every release APK, raise `appVersionCode` by 1 at the top of `app/build.gradle.kts` (Android only installs an
update with a higher code) and adjust `appVersionName` (e.g. `0.2.0` -> `0.3.0`), then commit and only then build.
The commit hash is filled in at build time and shown under Diagnostics -> "Commit"; `-dirty` means that uncommitted
changes were included in the build, `unknown` that no git was available.

## Release signing

Without a key, release builds are unsigned and cannot be installed. The signing is done by the person who looks
after the phone, with their own key, outside the repository. There is no key in the repository and none must ever be
checked in. The build reads four Gradle properties, for example from `~/.gradle/gradle.properties`:

```
eldershell.signing.storeFile=/path/to/key.jks
eldershell.signing.storePassword=...
eldershell.signing.keyAlias=...
eldershell.signing.keyPassword=...
```

A key can be created once with `keytool` from the Nix shell, outside the repository, for example:

```sh
nix develop -c keytool -genkeypair -keystore /path/to/key.jks -alias eldershell -keyalg RSA -keysize 2048 -validity 10000
```

It asks for one password (twice) and for name and place details (any values; answer `yes` at the end). With this
command, `eldershell.signing.keyAlias` is `eldershell` and the one password is both `storePassword` and
`keyPassword`. Keep the file and the password safe and back them up: every later update must be signed with this
key, and Android refuses an update signed with another one (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).

If none of the four properties is set, everything stays as before (debug build and unsigned release APK work). If
only some are set (or a value is empty), the build fails with a message naming the missing `eldershell.signing.*`
properties. If all four are set, the release APK is signed. No key exists in the repository on purpose. A release
APK signed with a throwaway key (all properties given with `-P`) was built, provisioned, updated by hand and removed
again on the Android 15 emulator; not yet on a real phone.
