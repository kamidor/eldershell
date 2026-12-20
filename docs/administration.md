# Administration

For the person who looks after the phone: the admin area, the per-device settings with export and import, the
admin PIN, the device values the app keeps and the event log.

## Home page and admin area

The admin area has no visible hint on the home page. Access: hold the clock for 3 seconds, then enter the PIN. The
area (screen title "Admin") is meant for the person who looks after the phone and looks like a normal Android
settings page (small text, list rows, switches). At the very top is the "Device status" card: it counts the
deviations and names them, or reports "Everything as configured". Maintenance mode and a missing Device Owner appear
there as a notice, not as a deviation. It counts the unreadable settings file, the policy rows, the permissions
(including "Do Not Disturb" and notification access), the volume guard, the volumes and the device values
(`admin.statusEntries`), a settings file with single unusable values (Diagnostics) included, and the installed
version when the self-update marked it faulty (Updates; a faulty version that a newer one replaced is shown there as
history, without a red mark, and is not counted), and, while Telegram reports are switched on, a red "Telegram
status" (Reports). The red "Home screen after a call" row (Diagnostics) has no entry of its own;
its causes count through the volume guard, its setup failure and the `READ_PHONE_STATE` row. Below it are eight
sections:

- **Device and restrictions:** Device Owner yes/no (or "could not be checked": then every policy row is unreadable
  and counts as a deviation, never as "No Device Owner", the maintenance switch says "could not be checked" too, and
  neither the status card's maintenance note nor the note on an automatic end of the escape appears), the restrictions with Expected and Actual (collapsed as
  "N of M active"; deviating restrictions stay visible), each with a "managed" switch (see "Per-device settings"),
  the "Maintenance mode" switch (with remaining time) and "Remove Device Owner" (asks for the PIN again). If a restriction deviates from the expected value, the row is
  marked red as "Deviation" and the count is shown at the top. While maintenance mode is on, the lifted settings
  restrictions count as "paused (maintenance mode)"; a restriction for an app that is not installed counts as
  "not applicable".
- **Apps:** "Manage apps", "Open Play Store", "Open Settings", "Open Phone app", "Open Contacts app",
  "Open notification access" (system list for the Signal marker). If an app cannot be opened, "This app could not be
  opened." appears.
- **Volume:** state of the volume guard, minimum and current volume, the editable minimum ringtone and notification
  volume, the call volume state, "Protect call volume" with the call volume at call start and the minimum call
  volume, "Restart volume guard".
- **Configuration:** "Change PIN", the editable switches (ask before calling, mark missed calls, mark the Signal
  button, photos on the contact tiles, hide SIM contacts, home screen after a call), the "Please charge" threshold, "Export settings" and
  "Import settings". Below the heading "Fixed values" the maintenance mode duration, the missed call marker duration
  and the app buttons, which only a new app version changes, and the apps protected from uninstall, force stop and
  clear data. That list is `Config.UNINSTALL_BLOCKED_PACKAGES` plus or minus the per-device keys
  `uninstall_blocked.add` and `uninstall_blocked.remove`: the admin area has no switch for it, but an imported
  settings file (or the debug hook) changes it, although the screen calls the group "Built in".
- **Device values:** the four system settings the app keeps, each with "Keep this value" or the font size choice
  (see "Device values").
- **Updates:** source, installed version, channel, waiting time, installation time, "Only over Wi-Fi", "Check for
  updates now" and "Update now" (see [Updates](updates.md#updates)). In a build without an update source the section shows only the source (and the installed
  version) and "Only over Wi-Fi" is in "Reports" instead; the row is on the screen once, never twice.
- **Reports:** "Send reports via Telegram", "Telegram bot" (bot token and chat ID, shown masked), "Telegram status"
  and "Send test message" (see [Reports over Telegram](reports.md#reports-over-telegram)).
- **Diagnostics:** permissions (including call log and "Notification access (Signal marker)"), app version, build
  type, commit, Android version, "Settings of this phone" (saved with its schema version, defaults, partly unusable
  or unreadable; for a saved file it shows that file's schema, so after an update that raises the schema it can show
  the older number until the app has rewritten the settings), "Settings as text" and "Events" with "Share events"
  (see "Event log").

"Manage apps" shows all launchable apps (except this app and Signal), each with a switch, and a search field for name
or package name. Apps that are turned on are listed at the top when the screen opens; the filter "Only turned on"
shows only them. Turning a switch on puts the app at the end of the Apps page (in addition to the fixed buttons).
Saved apps that are no longer installed are also in the list, so they can be removed. The selection is stored in the
app's SharedPreferences ("managed_apps") and applies at once, without a restart. If the list cannot be read, the
screen shows no apps and says so; a switch whose change fails says so and stays as it was.

After leaving the area, the PIN is needed again next time. A PIN check that is still running when the app goes to
the background (Home, screen off, a call) or the PIN screen is left opens nothing, also when its result comes later:
the PIN is asked again. The same holds for the PIN of "Remove Device Owner".

Contacts are not managed in the app but in the system's Contacts app (maintenance mode or admin area ->
"Open Contacts app"). The app reloads the list as soon as it is back in the foreground.

Order of the favourite tiles: the app remembers the order in which the favourites appeared (SharedPreferences
"favourite_order"). Existing tiles keep their place; a contact newly marked with a star goes to the end, even if it
would come earlier alphabetically. If several contacts are starred before the app is back in the foreground, they go
to the end in alphabetical order among themselves. Renaming or a new number does not move a tile. If a contact loses
its star, the tiles behind it move up one place; if it gets a star again later, it goes to the end. If a contact is
missing entirely (deleted, or briefly unreadable while an account syncs), the tiles behind it also move up, but the
app keeps its place free invisibly: if it reappears, it is back in the same place. At most 50 such reserved places
are remembered; the oldest are dropped first. On the first start (or if nothing readable is stored), the
alphabetical order applies. "All contacts" stays alphabetical.

Changing the order: in the Contacts app, remove the star from the contacts that should move further back, bring the
app to the foreground once (only then does it forget their places), then set the stars again in the desired order
and briefly open the app after each star. Without the intermediate step, a tile keeps its place. The app treats a
deleted and newly created contact as new. Resetting everything via the app's "Clear storage" only works without a
Device Owner (as Device Owner it is blocked, see [Restrictions](device-owner.md#restrictions-device-owner-only)); that also deletes the apps selection.

## Per-device settings

One APK serves several phones; what differs between them is set in the admin area of each phone. Values with a
default in `Config.kt` that can be changed per phone:

| Setting | Range / default | Where |
|---|---|---|
| Minimum ringtone and notification volume | 30 to 100 %, default 70 % | Volume |
| Protect call volume | on | Volume |
| Call volume at call start / minimum call volume | minimum 30 to 100 % (default 60 %), start value never below the minimum (default 80 %) | Volume |
| Ask before calling, mark missed calls, mark the Signal button | on | Configuration |
| Photos on the contact tiles | off | Configuration |
| Hide SIM contacts | on | Configuration |
| Home screen after a call | on | Configuration |
| "Please charge" hint below | 10 to 50 %, default 20 % | Configuration |
| Each settings restriction managed | managed | Device and restrictions |
| Which versions (tested versions / also early versions / off) | tested versions (`stable`) | Updates |
| Waiting time for tested versions | 1 to 30 days, default 7 | Updates |
| Installation time | within 20:00 to 08:00, 1 to 8 hours, default 02:00 to 05:00 | Updates |
| Only over Wi-Fi (the app's own network traffic waits for an unmetered network) | on | Updates; Reports in a build without update source |
| Send reports via Telegram (key `telegram_auto_send`, settings schema 6; bot token and chat ID are not settings) | off | Reports |
| Keep Emergency SOS off, keep "power button ends a call", keep auto-rotate off | kept | Device values |
| Font size the app keeps | not managed; 100, 115 or 130 % | Device values |

Changed values show "changed (default ...)" and have "Reset to default" in their dialog; it is off where a reset would
change nothing (the call volume at call start while the minimum call volume is above its default: the dialog's hint says
it is never below the minimum). Exceptions in "Updates":
only "Only over Wi-Fi" shows "changed"; the channel, waiting time and installation time rows show the value alone, the
waiting time and installation time dialogs have "Reset to default", and the channel dialog is a plain choice of the
three. A restriction shows "not managed" instead of "changed". Changes that make the phone
less protected ask first: a minimum volume (ring, notification, call) below 50 %, "Protect call volume" off, "Ask
before calling" off, "Hide SIM contacts" off, early (beta) updates, a shorter update waiting time, "Only over Wi-Fi"
off (mobile data can cost money), letting go of Emergency SOS off or of "power button ends a call" (see "Device
values"), and a restriction that is no longer managed (factory reset, safe mode,
airplane mode and mobile networks with an extra warning). Every change applies at once (the policy is enforced
again, the volume guard checks again, the home screen follows) and is written to the event log with what changed,
old -> new (never the PIN).

Storage: the file `device_settings` in device-protected storage (readable before the first unlock, where the boot
receiver and the volume guard need it). Only values that differ from their default are stored, plus a schema
version, so a new default in an app update reaches every phone on which the value was not changed. Unusable single
values fall back to their default (shown in Diagnostics). If the file cannot be read at all, the app leaves
restrictions, "Force stop" blocks and further uninstall blocks as they are rather than act on defaults that may be
wrong, keeps the fixed home screen, its own uninstall block and its permissions, and the volume guard keeps the
lowest minimum; the home screen shows no "Please charge" hint (its threshold is unknown). The admin area shows this
as a deviation ("Settings of this phone unreadable") and the event log records it. The settings survive app updates and removing the Device Owner (a later provisioning finds them again);
"Clear storage" or uninstalling deletes them. The admin PIN (see "Setting the admin PIN") is stored apart from them.

**What "not managed" means:** a restriction switched to "not managed" is lifted by the app on this phone and kept
lifted; it counts neither as active nor as a deviation (grey "not managed", and "N of M active" counts only the
managed ones). A lift that did not work (the restriction is still active, or cannot be read) is a deviation ("Expected:
not active"). Switched back to managed, it is set again at once. Maintenance mode, the crash-loop escape and the
removal of the Device Owner treat all 8 restrictions as before, whatever the settings say. The fixed home screen,
the app's own protection, its permissions and the ringtone and notification minimums cannot be switched off.

### Export and import

"Export settings" (Configuration) writes the settings of this phone through the system file picker as a small text
file, for example to "Downloads" or a cloud drive, to set up another phone the same way. The file has a header line
with app version and schema version, then the changed values as sorted `key=value` lines (the same text as
Diagnostics -> "Settings as text"). It contains only these settings: no PIN or PIN hash, no event log, no contacts, no
Telegram bot token or chat ID.
While the settings of this phone cannot be read, nothing is exported (a file of defaults would look like a backup).
If a newer app version left settings on this phone that this version does not know (after a downgrade), the export
says so, in the outcome and as a `# Not exported: ...` comment line in the file.

**Schema rule:** every new exportable setting (and every change of a setting's meaning) raises the schema version
(`SettingsCodec.SCHEMA_VERSION`); a unit test pins the exact keys of every schema version, so a new key without a new
version fails the build. An older app version therefore refuses a file from a newer one ("update the app first")
instead of importing it without the settings it does not know.

"Import settings" reads such a file. It is refused as a whole if it is larger than 16 KiB, not UTF-8 text, has no
ElderShell header, has a line that is not `key=value` or a key twice, has no schema version, or comes from a newer
app version (higher schema: update the app first). Keys this version does not know are listed and not applied;
unusable values (out of range, a call volume start value below the minimum) are adjusted and listed. Before anything
changes, a confirmation lists every value that would change, old -> new; changes that lower the protection (see
above, plus apps no longer protected from uninstall, force stop and clear data) come first and in red, a restriction
that would no longer be managed with the note that the app then lifts it and the warning of its switch. An import
replaces the settings: a value that is not in the file goes back to its default, and settings a newer app version
left on this phone are removed. It is applied as one change and one enforce, logged as `import`, and only if the
settings are still those the confirmation listed its changes against; if they changed meanwhile, nothing is imported
and the confirmation shows the changes against the current settings. While the settings of this phone cannot be
read, the confirmation offers no import.

The file picker is another app: starting it closes the admin area at once. When the picker returns a file, the app
asks for the PIN again; only then is the file written or read (nothing is opened before the PIN), and the admin area
waits for it (Back cancels it). Leaving the PIN screen or the admin area (Back, Home) drops the file. Cancelling the
picker returns to the home page. The restrictions and maintenance mode are not changed by the picker. In debug builds the adb hooks `settings_export` and `settings_import` run the same
export and import on a file in the app's external files directory (acceptance check 11c).

### Setting the admin PIN

The PIN from the build is the initial PIN. It consists of 1 to 8 digits (0-9), because the PIN pad only has these
keys and at most 8 places. Any other value (empty, more than 8 places, letters, a trailing space on the line in
`gradle.properties`) makes the build fail, because with such a PIN the admin area could never be opened. Debug builds
use `1234` if nothing is set. A release build fails when packaging the APK if the PIN is not set or is `1234`. The
real PIN does not belong in the repository but in `~/.gradle/gradle.properties`:

```
eldershell.adminPin=<your PIN>
```

or once on the command line: `-Peldershell.adminPin=<your PIN>`.

The APK does not contain the PIN itself, only a salted hash (PBKDF2-HMAC-SHA256, 10 000 rounds,
`BuildConfig.ADMIN_PIN_HASH`). The salt is derived from the app ID, so that the same build gives the same result.

**Changing the PIN:** in the admin area under "Configuration" > "Change PIN": first the current PIN, then the new PIN
twice. The new PIN must have 4 to 8 digits; `1234` and `0000` are not allowed. The changed PIN is stored as a salted
hash (random salt) in device-protected storage, like the state of the restrictions; so it also applies before the
first unlock after a reboot. If the new PIN cannot be stored (storage full), the previous PIN stays in force, in this
run and after a restart, and the admin area says so. Wrong entries are counted as before: after 3 wrong attempts a 30-second pause; the
counter lives only in memory and starts again after a restart of the app.

**Recovery:** the PIN from the build always stays valid, also after a change (fallback PIN; the admin area calls it
the built-in PIN). Whoever forgets the changed PIN gets back in with the build PIN and can set a new one there. Only
whoever builds the app knows the build PIN; it does not belong on the phone or on a note next to it. Consequence: the
changed PIN never protects more strongly than the build PIN. It helps if someone saw the PIN being typed: then set a
new one. A short or easily guessed build PIN makes even a good changed PIN worthless.

The changed PIN is kept when the Device Owner is removed and during the crash-loop escape (the build PIN applies
anyway). It is deleted only with the app data or on uninstall.

**Honest about security:** a PIN of 4 to 8 digits can be recovered from the hash in the APK (or from the app data) by
trying all possibilities in a short time. The hash only prevents the PIN from simply being read off when looking into
the APK. It protects against accidental opening, not against someone who takes the APK apart.

## Device values

Besides the restrictions, the app keeps four system settings at a wanted value. A Device Owner cannot write them
through its own API (Android 15 allows it only a handful of keys); the app writes them itself with two grants that
`scripts/provision.sh` gives once over adb, because a Device Owner cannot give them to itself:
`adb shell pm grant dev.eldershell.app android.permission.WRITE_SECURE_SETTINGS` and
`adb shell appops set dev.eldershell.app WRITE_SETTINGS allow`. App updates keep them; a new installation (for example
debug to release) does not, so the script gives them after every installation.

| Device value | Key and wanted value | Grant | Default |
|---|---|---|---|
| Emergency SOS gesture off | `secure emergency_gesture_enabled` = 0 (hidden key) | WRITE_SECURE_SETTINGS | kept |
| Power button ends a call | `secure incall_power_button_behavior` = 2 (1 = screen off; hidden key) | WRITE_SECURE_SETTINGS | kept |
| Auto-rotate off | `system user_rotation` = 0, then `system accelerometer_rotation` = 0 | WRITE_SETTINGS | kept |
| Font size | `system font_scale` = 1.0, 1.15 or 1.3 | WRITE_SETTINGS | not managed |

Switching the SOS gesture off only removes the call that five quick presses of the power button start, which an
elderly person can trigger by accident; emergency numbers stay dialable from the dial pad and the phone app. Nobody
tests the gesture itself, on no device, and no emergency number is ever dialled for a test.

Each value is a per-device setting ("Keep this value", or the font size choice) in the admin area section "Device
values". "Not managed" means the app neither reads nor writes the value: the phone's own value stays. Letting go of
the SOS gesture or of the power button asks first; auto-rotate and the font size do not (they are comfort, not
protection). The font size is not managed by default because it changes every screen, the home screen included; the
choice is limited to steps of the stock slider up to 130 % until the home screen has been checked at larger sizes.
The home screen's clock grows with the system font only up to 115 %, the PIN pad not at all (its keys must all fit on a
small screen); the tile markers do not grow (see [Markers](user-guide.md#markers-missed-calls-and-new-signal-messages));
the rest of the home screen follows the font size. Each write of the font size is a configuration change: Android
recreates the home screen, which never restores the admin area, so picking a size closes the admin area (open it
again to see the result; the font size hint says so), and a font size set back by the app while the person uses the
phone redraws the screen once (an open call confirmation is dropped, as on any recreation). The same holds for an
import that changes the font size: the import is applied, but the admin area closes before it can show "Settings
imported"; open it again to check.

When the app writes: every enforce of the restrictions (app start, the home screen's start, the volume guard's
30-second tick, every settings change) queues a pass of the device values on a background thread of their own, so
neither the guard's tick nor the home screen waits for these settings calls. Each pass checks for itself: only as
Device Owner, only outside maintenance mode and the crash-loop escape (asked again right before each write), and
only with the settings loaded (before they are, nothing is written rather than a default that may be wrong) and
still the same as when the pass began (also asked right before each write: a pass never writes a choice the admin
has just changed; the pass that change queues applies the new one). It writes a key only when its value differs and reads it back afterwards. A changed choice in the admin area (another
font size, a value kept or let go) is applied at once, also while a failed write of the old choice waits. A failure
is never a failure of the enforce and never a crash:

- without its grant a value is shown as "permission missing" (with the adb command), nothing is written, nothing is
  logged;
- a write that throws or does not hold (a vendor ROM may refuse or reset a key) is a deviation in the admin area
  ("the phone refused the change" / "did not keep the value"), is tried again only after an hour, and is recorded in
  the event log once per process;
- a value set back 5 times within an hour after changes from outside (`Config.DEVICE_VALUE_MAX_RESTORES`; the
  app's own choices do not count) is left alone for the rest of that hour ("something keeps changing it"), so the
  app does not fight a ROM every 30 seconds (for the font size each write is a configuration change of every app);
- `emergency_gesture_enabled` is not readable for apps (it lacks `@Readable` in AOSP): a release build gets a
  SecurityException when it reads it, does not try to read it again in that process, and writes it without knowing
  the value before: once per process, again after maintenance mode or the escape ends and after its grant came
  back. Only a write that went through shows "set to off by the app; this app version cannot read it back"
  (indicator "unknown", no deviation); a failed one is a deviation ("setting it failed"), tried again after an hour
  like any other. In maintenance mode the row says paused; during the escape it promises nothing. Debug builds are
  testOnly and can read it, so the emulator shows the real value.
- `user_rotation` that was never written counts as 0, as Android reads it.

The admin area shows per value the wanted and the actual value: "OK" when it holds (for the two hidden keys "set;
whether this phone acts on it is not checked": the app sees only the stored value, never the effect), a deviation
when it differs, "paused" in maintenance mode (changes by hand are allowed then; the value is set again when
maintenance mode ends), "not applicable" with the adb command while the grant is missing, "not managed", and "no
Device Owner" without one (also for a key it cannot read: nothing is promised then). A managed value says "could not be
checked" (indicator "unknown", no deviation) when the Device Owner check failed. After a settings change or the
end of maintenance mode the admin area loads its state once more shortly afterwards, so the result of the background
pass shows without waiting for the next refresh.

Removing the Device Owner and the crash-loop escape do not write the earlier values back: the app does not know them.
The values stay as they are; from the moment "Remove Device Owner" begins the app writes none of them any more (a
write already under way is waited for, at most 5 seconds; if the removal does not go through, they are kept again,
and after a removal they are written again only once an enforce finds the app Device Owner again, never while a
removal runs),
and the confirmation of "Remove Device Owner" says so. To undo them, change them in the phone's settings.

**To be checked on the real phone** (only seen on the emulator so far): whether HyperOS's own Emergency SOS reads
`emergency_gesture_enabled` (look at its switch under Settings > Safety & emergency; never press the power button
five times to test it), whether the power button ends a call with the phone's dialer (a test call placed by hand),
whether HyperOS keeps the values or resets them, the font sizes its slider offers, and the home screen at 130 %.
Whether HyperOS needs "USB debugging (Security settings)" for the two grants is assumed from experience, not
documented.

## Event log

The app keeps the last 50 events in device-encrypted storage (works also before the first unlock): crashes,
crash-loop escape triggered, ended and ended by itself, failed corrections and start failures of the volume guard, restrictions that
could not be set (and are set again), maintenance mode turned on, turned off or expired, start and result of the
Device Owner removal, app update, phone start, changed admin PIN (only that it was changed, never the PIN), call
volume that could not be held, the home screen brought to the front after a call (and such a start that did not
arrive), every change of the per-device settings (source `admin`, `import` or `debug`, then
each value as `key: old -> new`), settings that could not be read (and are readable again), and the self-update's
steps (see [Updates](updates.md#updates)). An uninstall block the removal could not look for (the look at all packages failed) is
recorded as a failed restriction with the message `release: uninstall sweep failed, configured packages only`. Every
event
has the time, the phone's boot number and the time since the start; the same event directly in a row is merged into
one entry with a count. Display: admin area -> Diagnostics -> "Events" (newest first, with "Clear all events"). The
event titles follow the app language; the detailed messages below them (for example `by admin`, `complete`) stay
English in every language, since they are technical details. In debug builds, `adb shell am broadcast -n
dev.eldershell.app/.policy.DebugPolicyReceiver -a events` writes the archive (below) to logcat (tag
`ElderShellEvents`), `-a events_clear` clears log and archive.

Every entry has a running number (`#12`). The highest number used is stored next to the log (prefs file `events`,
own key), so it goes on after "Clear all events" and after an unreadable log. Besides the log there is an archive
with the last 2000 entries (`Config.EVENT_ARCHIVE_CAPACITY`), its own file `events_archive` in the same
device-encrypted storage. The log is taken over into it by number at every app start and after about 25 new entries
(`Config.EVENT_ARCHIVE_TRANSFER_EVERY`), in the background; a merged repeat updates the archived entry. The crash path
writes only the log, never the archive. Numbers that never reached the archive (the log dropped them first) appear
there as "N entries lost"; if the numbering went back (the log's storage was lost), the archive notes that, keeps
both, and raises the counter above every number it has seen. "Clear all events" empties log and archive; only the
counter goes on. The emptied log is stored first; if that fails, nothing is deleted and the screen says the events are
still stored. If only the archive could not be emptied, the screen says so, and clearing again (also with an empty
log) finishes it. A failing archive is simply off; the log works without it. If the log's prefs file cannot be read,
the admin area says "Events unreadable", never "No events"; entries recorded meanwhile stay in memory and go after the
stored ones once the file can be read again, never over them; the first read that takes them over also stores them
(in the background; before the archive gets them). At most one background write of the log waits at a time. If the
store refuses a write (storage full), the guard tick and the admin refresh do not try to store such entries again until
`Config.EVENT_LOG_RETRY_COOLDOWN_MILLIS` (5 minutes, monotonic clock) has passed; a new entry and the archive transfer
still write at once.

"Share events" (admin area -> Diagnostics -> "Events") sends a report through Android's share sheet (mail,
messenger) as a file, `eldershell-report.txt`; the message itself carries only the status lines. The report's first
line names the format (`ElderShell report v1`), then the time of the report, app version, whether the volume guard
runs, battery level, the admin area's deviations (`area:key`, policy ids may name packages), the last phone start, and
the whole archive, oldest first, including the log's newer entries also when they cannot be written into the archive
(storage full; the next transfer tries again). Without a readable archive the 50 entries of the log stand in. The file lies in the
app's cache (`cache/reports/`, the only directory its FileProvider `<applicationId>.report` exposes); only the app
picked in the share sheet may read it. It is replaced at the next share and deleted after the next reboot (once the
phone is unlocked; a file shared since that boot keeps its grace period) or at an app start at least
`Config.REPORT_FILE_GRACE_MILLIS` (10 minutes) after the share, so the picked app can still read it if ElderShell is
restarted meanwhile. If it cannot be written (storage full), the report goes as text instead, at most
`Config.REPORT_SHARE_MAX_CHARS` characters; beyond that the oldest events are left out and the report says how many.
Through the share sheet nothing is sent unless the admin taps "Share events" and picks an app (the automatic
reports are in [Reports over Telegram](reports.md#reports-over-telegram)). If the app goes to the background
(Home, screen off, a call) while the report is being prepared, the share is dropped and the share sheet never opens;
a report file already written stays under the rules above. The report contains what the log contains, no names, numbers or message texts.
Built for further delivery kinds: the report is built in one place (`report/Report.kt`), each delivery kind is a
`ReportTarget` (id, configured, send with the result ok / held back / retry later / rejected / setup needed, each but
ok with a reason, what it stores locally, whether it needs the network, whether it is manual only; called off the
main thread). The targets a screen offers are listed in `ReportTargets`, which needs only a context; the Telegram
target is not among them: only the automatic report and "Send test message" send through it. Nothing in
`Restrictions.kt` blocks the share sheet.

Privacy: the log contains only IDs (restrictions, package names), class names of errors
and, for crashes, the top 5 lines of the stack trace, never the text of an error message. Such texts can contain
phone numbers or names (for example the dialled `tel:` address); that is why there are no contact names, numbers or
notification contents in the log.
