# Administration

For the person who looks after the phone: the admin area, the per-device settings with export and import, the
admin PIN, the device values the app keeps and the event log.

## Home page and admin area

The admin area has no visible hint on the home page. To open it, hold the clock for 3 seconds (a short vibration
confirms the hold if touch feedback is on), then enter the PIN (unless the PIN prompt is switched off, see
[Setting the admin PIN](#setting-the-admin-pin)). It looks like a
normal Android settings page.

At the top, the "Device status" card counts the deviations and names them, or reports "Everything as configured".
It covers the restrictions, permissions, the volume guard and volumes, the device values, the settings file, a
version the self-update marked faulty and, while Telegram reports are on, the Telegram status. Maintenance mode and a
missing Device Owner appear as a notice, not as a deviation. Under the card a row of links ("Jump to") scrolls to each of the sections below. They are:

- **Device and restrictions:** Device Owner yes/no, each restriction with expected and actual state and a "managed"
  switch and "Maintenance mode" with the remaining time.
- **Apps:** "Manage apps" and shortcuts to the Play Store, Settings, the Phone and Contacts apps and the notification
  access list (for the app button marker and for opening a single conversation directly).
- **Volume:** the volume guard's state, the minimum volumes, "Protect call volume", "Restart volume guard".
- **Configuration:** "Change PIN", "Ask for PIN", "App on the home page", the switches listed under Per-device
  settings, the "Please charge" threshold, "Export settings", "Import settings", and "Fixed values" that only a new
  app version changes.
- **Device values:** the system settings the app keeps (see [Device values](#device-values)).
- **Updates:** source, version, channel, waiting time, installation time, "Only over Wi-Fi", "Check for updates now"
  and "Update now" (see [Updates](updates.md#updates)). Without an update source, "Only over Wi-Fi" is in "Reports".
- **Reports:** Telegram reports, bot, status and test message (see
  [Reports over Telegram](reports.md#reports-over-telegram)).
- **Diagnostics:** permissions, versions, the state of the settings, "Settings as text" and "Events" (see
  [Event log](#event-log)).
- **Danger zone (Device Owner only):** "Remove Device Owner".

A restriction that differs from its expected value is marked red as "Deviation"; in maintenance mode the lifted ones
show as "paused". The apps protected from uninstall, force stop and clear data are under "Fixed values" without a
switch; an imported settings file can still change that list, although the screen calls the group "Built in".

**Manage apps** lists the launchable apps with a switch and a search field. This app is left out, and so is the app
on the home page unless it is already switched on. An app switched on goes to the end of the Apps page at once.
Selected apps that are no longer installed stay in the list so they can be removed.

**App on the home page** picks the app of the home page's app button from the launchable apps; Signal is the default.
The button shows the app's own name, or the name stored when it was chosen if the app is missing (then the button is
greyed out). The marker, the direct opening of a single conversation (see
[Opening apps](user-guide.md#opening-apps)) and the default block of uninstall, force stop and clear data follow the
chosen app. The marker rule is tested with Signal only; the direct opening was tested on the emulator with a test app
only, not with Signal.

After leaving the area, or if the app goes to the background during a PIN check, the PIN is asked again (if the
prompt is on). Contacts are edited in the system's Contacts app ("Open Contacts app"); the app reloads them when it
is back in front.

**Order of the favourite tiles:** tiles keep their place. A newly starred contact goes to the end, even if it would
come earlier alphabetically. A contact that loses its star leaves; starred again, it goes to the end. A contact
missing for a while (for example while an account syncs) keeps its place invisibly and returns to it. On the first
start the order is alphabetical; "All contacts" is alphabetical, missed callers first.

To change the order: in the Contacts app remove the star from the contacts that should move back, bring the app to
the foreground once (only then does it forget their places), then star them again in the wanted order and open the
app briefly after each star. "Clear storage" resets the order and the app selection, but only without a Device
Owner; as Device Owner it is blocked (see [Restrictions](device-owner.md#restrictions-device-owner-only)).

## Per-device settings

One APK serves several phones; what differs between them is set in the admin area of each phone. The defaults are
in `Config.kt`.

| Setting | Range / default | Section |
|---|---|---|
| Minimum ringtone and notification volume | 30 to 100 %, default 70 % | Volume |
| Protect call volume | on | Volume |
| Minimum call volume; volume at call start | 30 to 100 %, default 60 %; at least the minimum, default 80 % | Volume |
| App on the home page | Signal | Configuration |
| Ask before calling, mark missed calls, mark the app button | on | Configuration |
| Photos on the contact tiles | off | Configuration |
| Hide SIM contacts, home screen after a call | on | Configuration |
| "Please charge" hint below | 10 to 50 %, default 20 % | Configuration |
| Each settings restriction managed | managed | Device and restrictions |
| Channel (Stable / Beta / Off) | Stable | Updates |
| Waiting time (stable) | 1 to 30 days, default 7 | Updates |
| Installation time | 1 to 8 hours within 20:00 to 08:00, default 02:00 to 05:00 | Updates |
| Only over Wi-Fi (the app's own traffic waits for an unmetered network) | on | Updates |
| Send reports via Telegram (bot token and chat ID are not settings) | off | Reports |
| Keep Emergency SOS off, "power button ends a call", auto-rotate off | kept | Device values |
| Font size the app keeps | not managed; 100, 115 or 130 % | Device values |

Most changed values show "changed (default ...)" and offer "Reset to default"; a restriction shows "not managed"
instead. Every change applies at once.

Changes that make the phone less protected ask first: a minimum volume below 50 %, "Protect call volume" off, "Ask
before calling" off, "Hide SIM contacts" off, early (beta) updates, a shorter update waiting time, "Only over Wi-Fi"
off (mobile data can cost money), letting go of Emergency SOS off or "power button ends a call", and a restriction
that is no longer managed (factory reset, safe mode, airplane mode and mobile networks with an extra warning).

**What "not managed" means:** the app lifts that restriction on this phone and keeps it lifted; it counts neither as
active nor as a deviation. Switched back to managed, it is set again at once. Maintenance mode, the crash-loop escape
and the removal of the Device Owner treat all restrictions as usual, whatever the settings say. The fixed home
screen, the app's own protection, its permissions and the ringtone and notification minimums cannot be switched off.

**Storage:** only changed values are stored, so a new default in an app update reaches every phone where the value
was not changed. The settings survive app updates and removing the Device Owner; "Clear storage" or uninstalling
deletes them. If they cannot be read, the app leaves the restrictions as they are rather than act on defaults that
may be wrong, and says so in the admin area.

### Export and import

"Export settings" (Configuration) saves the settings of this phone through the system file picker as a small text
file, for example to "Downloads" or a cloud drive, to set up another phone the same way. It holds the changed values
as `key=value` lines: no PIN or PIN hash, no event log, no contacts, and no Telegram bot token or chat ID.

"Import settings" reads such a file. A malformed file, one larger than 16 KiB or one from a newer app version
("update the app first") is refused as a whole. Unknown keys are listed and not applied; unusable values are adjusted
and listed. Before anything changes, a confirmation lists every change, old -> new, with the ones that lower the
protection first and in red. An import replaces the settings: a value that is not in the file goes back to its
default. If the settings changed while the confirmation was open, nothing is imported.

The file picker is another app, so opening it closes the admin area. When it returns a file, the app asks for the PIN
again before it writes or reads the file; with the PIN prompt off it opens the admin area and goes on.

### Setting the admin PIN

The PIN from the build is the initial PIN: 1 to 8 digits, because the PIN pad has only digits and 8 places. Any other
value, a trailing space included, makes the build fail. Debug builds use `1234` if nothing is set; a release build
fails if the PIN is not set or is `1234`. The PIN of your own build belongs not in the repository but in
`~/.gradle/gradle.properties`:

```
eldershell.adminPin=<your PIN>
```

or once on the command line: `-Peldershell.adminPin=<your PIN>`. The APK contains only a salted hash of the PIN.

**Changing the PIN:** "Configuration" > "Change PIN": the current PIN, then the new one twice. The new PIN has 4 to 8
digits; `1234` and `0000` are not allowed. It also applies before the first unlock after a reboot. If it cannot be
stored, the previous PIN stays in force and the admin area says so. After 3 wrong attempts there is a 30-second
pause; the counter starts again when the app restarts.

**Switching the PIN prompt off:** "Configuration" > "Ask for PIN", after a confirmation. Then holding the clock opens
the admin area without a PIN, and "Remove Device Owner" and a picked settings file need none either; "Change PIN" is
unavailable. Switching it on again restores the last PIN. The switch belongs to the phone: an export does not
carry it.

**Recovery:** the build PIN always stays valid, also after a change (the admin area calls it the built-in PIN).
Whoever forgets the changed PIN gets in with the build PIN and sets a new one. In your own build only you know the
build PIN; it does not belong on the phone or on a note next to it. So a changed PIN never protects more than the
build PIN: it helps when someone saw the PIN being typed. A short or easily guessed build PIN makes even a good
changed PIN worthless. The changed PIN is kept when the Device Owner is removed and during the crash-loop escape; it
is deleted only with the app data or on uninstall.

**Honest about security:** a PIN of 4 to 8 digits can be recovered from the hash in the APK or the app data by trying
all possibilities in a short time. The hash only stops the PIN from being read off directly. It protects against
accidental opening, not against someone who takes the APK apart.

#### The project's releases

The APKs in the project's GitHub Releases are built, from version 0.2.3 on, with the build PIN `82973515`. It is
public on purpose: everyone can use these APKs, and nobody is locked out by a forgotten PIN. On a phone that runs
them, the admin PIN keeps the person who uses the phone, or a visitor, from changing something by accident. It does
not stop anyone who has read this page and holds the unlocked phone: that person can open the admin area, lift the
restrictions and remove the Device Owner. If that is not enough, build the app yourself with a PIN only you know
(above, and [Release signing](updates.md#release-signing)).

## Device values

Besides the restrictions, the app keeps four system settings at a wanted value: Emergency SOS gesture off, power
button ends a call, auto-rotate off (all kept by default) and the font size (not managed by default). A Device Owner
cannot write them through its own API, so the app writes them itself with two grants that `scripts/provision.sh`
gives over adb after every installation (app updates keep them, a new installation such as debug to release does not):

```
adb shell pm grant dev.eldershell.app android.permission.WRITE_SECURE_SETTINGS
adb shell appops set dev.eldershell.app WRITE_SETTINGS allow
```

Switching the SOS gesture off only removes the call that five quick presses of the power button start, which an
elderly person can trigger by accident; emergency numbers stay dialable from the dial pad and the Phone app. Nobody
tests the gesture itself, on any device, and no emergency number is ever dialled for a test.

"Not managed" means the app neither reads nor writes a value; the phone's own value stays. Letting go of the SOS
gesture or the power button asks first; auto-rotate and font size do not, because they are comfort, not protection.

**Font size** is not managed by default because it changes every screen, the home screen included; the choice stops
at 130 % until the home screen has been checked at larger sizes. The clock grows only up to 115 %, the PIN pad and
the tile markers not at all. Picking or importing a size closes the admin area: open it again to see the result.

**When the app writes:** only as Device Owner, outside maintenance mode and the crash-loop escape, and only when a
value differs from the wanted one; it checks whenever it enforces the restrictions, also on the volume guard's
30-second check. A failure shows in the admin area and never crashes the app:

- Without its grant a value shows "permission missing" with the adb command.
- If the phone refuses a write or does not keep the value, the row shows a deviation; the app retries after an hour.
- If something outside the app keeps changing a value back, the app leaves it alone for the rest of the hour.
- A release build cannot read the Emergency SOS setting and writes it without reading; the row then says "set to off
  by the app; this app version cannot read it back".

For the SOS gesture and the power button the app sees only the stored value, never its effect. In maintenance mode
the values are "paused" and may be changed by hand; they are set again when it ends. Removing the Device Owner and
the crash-loop escape do not write the earlier values back, because the app does not know them; to undo them, change
them in the phone's settings.

**Only seen on the emulator so far.** On the real phone it is still open whether HyperOS's Emergency SOS follows the
setting (look at its switch under Settings > Safety & emergency; never press the power button five times to test it),
whether the power button ends a call (a test call placed by hand), whether HyperOS keeps the values, the font sizes
its slider offers, and the home screen at 130 %. That HyperOS needs "USB debugging (Security settings)" for the two
grants is assumed from experience, not documented.

## Event log

The app keeps the last 50 events: crashes (native crashes and "App not responding" (ANR) are recorded at the
next start of the app), the crash-loop escape, maintenance mode, failures of the volume guard and of restrictions,
app updates and the self-update's steps, phone starts, a changed admin PIN (never the PIN itself)
and its prompt switched on or off, every settings change with old -> new, and the removal of the Device Owner. To
see them: admin area -> Diagnostics -> "Events", newest first. Besides the log there is an archive of the last 2000
entries; "Clear all events" empties both.

**Share events** sends a report file through Android's share sheet (mail, messenger): app version, whether the
volume guard runs, battery level, the current deviations, the last phone start and the whole archive. Nothing is sent
unless the admin taps it and picks an app; the automatic reports are in
[Reports over Telegram](reports.md#reports-over-telegram). Only the picked app may read the file; it is deleted after
the next reboot, or at an app start at least 10 minutes after the share.

**Privacy:** the log contains only IDs (restrictions, package names), the class names of errors and, for crashes, the
top 5 lines of the stack trace, never the text of an error message. Such texts can contain phone numbers or names
(for example a dialled `tel:` address); that is why there are no contact names, numbers or notification contents in
the log or the report.
