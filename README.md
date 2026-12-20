# ElderShell: home screen for elderly people on Android

A home screen (launcher) for an elderly person on a Xiaomi phone with Android 15. The package name
`dev.eldershell.app` is final: it cannot change once a phone is provisioned (Android updates an app and keeps its
Device Owner only under the same package name, so a new name would need a new provisioning of every phone). The
source code is in English. The UI is English by default and German when
the phone language is German (`app/src/main/res/values/strings.xml` is English, `values-de/strings.xml` German); the
app's name on the phone is "Home screen".

> **No warranty. Not for emergencies.** This software comes without any warranty (see "License"). Emergency calls
> go through the phone's own Phone app; ElderShell must not be relied on to make or allow them. For an emergency
> number the app only hands the number to the system's Phone app (dialer), where the call must be started by hand.
> Emergency numbers were never dialled in testing, and must not be dialled to test the app. Test every device
> yourself with ordinary incoming and outgoing calls before you give it to someone.

## What the app does

- Home page with a clock, large tiles for favourites (contacts with a star and a phone number), the buttons
  "All contacts" and "Dial a number", and a fixed row with the Signal button and the "Apps" button. Behind it is the
  Apps page. It first shows the fixed entries from `Config.APP_BUTTONS` (camera, gallery), then the apps added under
  "Manage apps", in the order they were added. New entries always go to the end, so the home page and existing
  buttons never move. An added app that is no longer installed stays as a greyed-out button.
- Tapping a contact calls after a confirmation ("Call" / "Cancel"). One number counts per contact: the one marked as
  default, otherwise the first mobile number, otherwise the first. The confirmation shows exactly the number that
  will be dialled: only spaces, hyphens, brackets, slashes, dots and invisible control characters are dropped. If the
  stored number contains anything else (a pause `,` or `;` for an extension, `*` or `#` as in `*31#`, letters), the
  app does not call itself but opens the Phone app with the number (as for emergency numbers); the person starts the
  call there. The confirmation disappears as soon as the app goes to the background (incoming call, screen off) and
  does not come back by itself. A second direct call within 1.5 seconds of one that went out (double tap, tremor) is
  ignored and changes nothing on screen; opening the Phone app (emergency numbers and the numbers above) is never held
  back.
- Contacts stored on the SIM card are not shown (network operators put service and special numbers there).
- Markers for something new (missed call, new Signal message), see below. They only change the look of existing
  elements; nothing moves, grows or is added.
- Battery below the threshold (per-device setting, 10 to 50 %, default `Config.LOW_BATTERY_PERCENT` = 20 %) and no
  charger: instead of the date below the clock, the charge hint "Please charge" is shown (orange background, same
  place). The hint disappears when the charger is plugged in or at 3 points above the threshold. It cannot be
  switched off (a stored value outside 10 to 50 % is moved into that range); only while the per-device settings are
  not loaded or cannot be read is no hint shown.
- Favourite tiles can show the contact photo as a round picture in place of the phone icon above the name
  (`Config.SHOW_CONTACT_PHOTOS`, off for now). Name and tile keep their size and place; without a photo the tile
  looks as before, and a loading error keeps the photo shown last. A marked tile (missed call) shows the marker there
  instead of the photo. The photo is checked again when returning to the home screen. "All contacts" shows no
  photos.
- If the app is Device Owner, it sets some restrictions (below) so that settings are not changed by accident, and a
  foreground service keeps the ringtone audible (volume guard).
- An admin area with a PIN for the person who looks after the phone.
- Optional reports via Telegram to a Telegram chat of the person who looks after the phone, off by default (see
  "Reports over Telegram").

## What the app deliberately does not do

- No kiosk mode. There is no status bar lock and no lock task. The only goal is to make accidental changes unlikely.
  Whoever knows how can still reach the system settings.
- No restriction of `DISALLOW_ADJUST_VOLUME` (that would mute the phone) and no restriction of app installation.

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
  updates now" and "Update now" (see "Updates"). In a build without an update source the section shows only the source (and the installed
  version) and "Only over Wi-Fi" is in "Reports" instead; the row is on the screen once, never twice.
- **Reports:** "Send reports via Telegram", "Telegram bot" (bot token and chat ID, shown masked), "Telegram status"
  and "Send test message" (see "Reports over Telegram").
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
Device Owner (as Device Owner it is blocked, see "Restrictions"); that also deletes the apps selection.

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

## Markers: missed calls and new Signal messages

Both markers use the same style: a strong orange border, a light orange background, dark brown text (never red),
and the text changes too, so that it does not depend on colour alone. TalkBack reads the marker text aloud. Size and
place of the elements stay the same, even with a large system font; for that, the marker text gets smaller if
necessary. The marker line of a tile and the "Missed call …" line in the list have a fixed place and therefore do
not grow with the system font (like the clock).

**Missed calls** (`Config.SHOW_MISSED_CALLS`, duration `Config.MISSED_CALL_MARKER_HOURS` = 48 hours):

- The source is the system call log (permission `READ_CALL_LOG`). As Device Owner the app grants it to itself;
  otherwise it asks for it along with the others on the "Allow access" button. Without the permission the feature is
  simply off. With `SHOW_MISSED_CALLS = false` it is neither granted nor requested nor expected in the admin area.
  `READ_CALL_LOG` is a restricted permission: when installed via adb (including `scripts/provision.sh`) it is
  allowed; installed any other way, Android may refuse it without asking.
- Only missed calls from a number that belongs to a shown contact count (any of its numbers, without SIM contacts).
  Unknown, withheld and unsaved numbers are never shown. Rejected and blocked calls do not count. Numbers are
  compared with `PhoneNumberUtils.areSamePhoneNumber`; for numbers without a country code, the country of the SIM
  card applies (otherwise that of the network, otherwise Germany), read again on every evaluation. `0151…` and
  `+49151…` are therefore only the same number with a German SIM card (or with no country information at all).
- Favourite tile of the caller: instead of the phone icon, only "Missed call" is shown at the top, as large as the
  space allows (in the emulator about 25sp, measured with the German text, for one-line and two-line names). Time,
  day and count are in "All contacts".
- Other contacts: the button reads "All contacts · 1 missed" (contacts are counted, not calls; marked favourites
  count too). In the list, marked contacts are at the top (the latest call first), with the line
  "Missed call, 14:10" (today), "Missed call, yesterday 14:10" or with the weekday, for several calls
  "2 missed calls, 14:10" (time of the latest), in place of the number; times use "2:10 PM" when the phone is set
  to the 12-hour format. The rest stays alphabetical. The order of the tiles never changes.
- The marker ends by itself when the call log contains a newer outgoing or answered call with the same contact, or
  48 hours after the missed call. Opening the app or "All contacts", or cancelling the confirmation, does not end it.
  It is reloaded every time the app comes back and, while the home page is visible, on every change of the call log
  and after the time or time zone is set; the expiry (and "today"/"yesterday") is checked every minute.
- The system notification about missed calls stays unchanged.

**Signal button** (`Config.SHOW_SIGNAL_MARKER`): as long as Signal shows at least one notification, the button reads
"Signal · new" and is marked. Ongoing notifications ("Signal is running", an ongoing call) do not count. The marker
ends when Signal removes the notifications (message read) or they are swiped away. For this the app has a
notification listener (`markers.SignalNotificationListener`) that only checks whether Signal has notifications; it
neither reads nor stores their content. The app cannot give itself notification access, not even as Device Owner:
`scripts/provision.sh` grants it with `cmd notification allow_listener`. By hand: Settings > Apps > Special app
access > Notification access (the admin area has "Open notification access" for this). Without access, the button
looks as before; in the admin area it is shown under Diagnostics as a deviation (category permission).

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
small screen); the tile markers do not grow (see "Markers");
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

## Restrictions (Device Owner only)

Settings restrictions (Android user restrictions; maintenance mode lifts exactly these 8):

| Restriction | Key |
| --- | --- |
| Airplane mode | `no_airplane_mode` |
| Mobile network settings | `no_config_mobile_networks` |
| Wi-Fi settings | `no_config_wifi` |
| Turning Wi-Fi on and off | `no_change_wifi_state` |
| Factory reset | `no_factory_reset` |
| Safe mode | `no_safe_boot` |
| Adding users | `no_add_user` |
| Changing the language | `no_config_locale` |

In addition:

- The app is set as the fixed home screen (HOME).
- Uninstalling is blocked for the app itself and for Signal. "Force stop" and "Clear storage" are blocked for the app
  itself and for Signal (`setUserControlDisabledPackages`). For its own app, Android greys out these buttons for a
  Device Owner anyway (observed in the emulator); the explicit block also applies to a manufacturer's settings and
  cleaner apps that do not do that. On HyperOS this is not checked.
- The app grants itself contacts, phone, notifications, call state (`READ_PHONE_STATE`, for the home screen after a
  call) and (as long as the missed-call marker is on) call log.
  A Device Owner gets "Do Not Disturb" access automatically. Not so the notification access for the Signal marker
  (see above).
- What an earlier version set and this one no longer lists is undone as well: a restriction dropped from the table
  above moves to `Restrictions.FORMER_USER_RESTRICTIONS` (empty today) and is cleared by every enforce, the crash-loop
  escape and "Remove Device Owner" like the others, and a fixed grant of any runtime permission the manifest requests
  that this version does not grant is set back to "default".
- Any other restriction on the app's admin (one a vendor ROM or a later Android version may attach to the Device
  Owner) is cleared best effort only: enforce tries each once per process and records one warning event per process
  if one refuses or comes back, the crash-loop escape tries and logs, and "Remove Device Owner" tries and logs. None
  of them counts as a failure: enforce stays green, the escape counts as complete, and the removal goes through
  (removing the Device Owner drops its restrictions anyway). The removal keeps the Device Owner only while one of the
  app's own restrictions is still active.
- The app does **not hide apps** and does **not block other apps' notifications**. The home screen already keeps
  every other app out of sight (only the Apps page opens apps, and only the ones put there), and hiding preinstalled
  packages risked the phone's function: a hidden package does not run at all, and a wrong one (an in-call screen, an
  emergency or system service) can break calls or alerts. Notifications of unwanted apps are switched off by hand
  during setup (Settings, Notifications).
- One-way clean-up of what an earlier version did to other apps: it hid a list of preinstalled apps, denied
  `POST_NOTIFICATIONS` to a few more (`setPermissionGrantState` DENIED) and kept a record file of them. As Device
  Owner, in the background at every app start, home screen start, boot and when the app becomes Device Owner, the
  app shows every package of those former lists and of the record file again and sets its denied notification grant
  back to "default" (shown first: a hidden app refuses grant changes), each package on its own, then deletes the record
  file and the old mark. Once a run went through, the process does not run it again; the next app start does (a few
  dozen quick system calls, nothing to do any more). "Remove Device Owner" runs it once more before it gives up the
  owner (only an owner can undo either) and waits at most 5 seconds for it; a failure there is logged and does not
  stop the removal. The former package names are kept in `policy/OldAppPolicyCleanup.kt` for this only; there is no
  scan of all installed packages for it.
- Uninstall-block sweep: only a Device Owner can block an uninstall, so every blocked package is one this app
  blocked. In the background when the home screen starts, after a reboot (once unlocked), after an app update and when
  the app becomes Device Owner, and in every settings change (`AdminBackend` runs the full enforce), the
  app looks at every installed package and lifts each block the settings no longer want; "Remove Device Owner" looks
  the same way and lifts all of them. A package that cannot be read is skipped with a warning in logcat. If the look
  cannot be made at all, the removal lifts the blocks of the configured packages, goes on and records a warning
  event (see "Event log"): a removal that could never go through would be worse than a block left on an app that is
  in no list.
- The app needs `QUERY_ALL_PACKAGES`: enforce blocks any package a per-device setting adds (`uninstall_blocked.add`),
  launcher icon or not; the uninstall-block sweep looks at every installed package, also one without a launcher icon
  or no longer in `Config`; and the clean-up must see a hidden package to show it again.
  The app is set up as Device Owner via adb, not distributed through Google Play; the Play rules for this permission
  do not concern it.
- "Default" gives the decision about notifications back to the person: a denied one stays denied at first, but can
  be allowed again in Settings (observed so in the emulator). A denial outlives a Device Owner that is removed with
  `dpm remove-active-admin` (the permission stays `POLICY_FIXED`): only the app's own removal undoes it.

Without a Device Owner the app runs normally but sets no restrictions; the admin area then reports "No Device Owner:
the restrictions are not enforced.". If a permission is missing, a large "Allow access" button appears on the home
page.

Nothing from the app is backed up or transferred when moving to a new phone (`allowBackup="false"` and
`dataExtractionRules` that exclude every storage area). Only that the rules are in the APK is checked, not a real
move.

## Volume guard

A foreground service (notification "Volume guard running") with the following rules. The minimum volumes are
per-device settings (default in `Config.kt`), tick and debounce time in `VolumeGuardService.kt`.

- Ringtone and notification volume are raised to at least their minimum (default 70 % of the maximum, never below
  30 %), never lowered.
- Silent or vibrate mode is reset to "normal".
- "Do Not Disturb" is lifted where possible. In the emulator (Android 15), `setRingerMode(NORMAL)` lifts a "Do Not
  Disturb" set by the user, `setInterruptionFilter(ALL)` alone does not; the volume guard tries both.
- On the real phone (HyperOS, Android 15, app as Device Owner, targetSdk 36), a "Do Not Disturb" set to "Priority"
  was not lifted even after 40 seconds. The admin area reports this in the "Device status" card as a failed
  correction. This stays as it is (no change of targetSdk); the remedy is to remove the "Do Not Disturb" tile from
  the quick settings. Ringer mode and volumes are corrected and logged independently, even if lifting "Do Not
  Disturb" fails.
- During a call (ringing, conversation, VoIP) the volume guard does nothing, except for the call volume (see below).
  Afterwards it checks again at once.
- It is triggered by system broadcasts (volume, ringer mode, Do Not Disturb filter), an observer on the system
  settings and a 30-second tick. After a quiet phase it checks a broadcast at once (without a waiting time in which
  the phone could fall asleep); if more broadcasts follow in quick succession (slider), it checks once more
  afterwards. It starts by itself after a reboot (also before the first unlock) and after app updates.
- Media and alarm volume are never touched.

**Call volume:** so that an accidental "volume down" during a call does not mute it, the volume guard raises the call
volume (`STREAM_VOICE_CALL`) to 80 % at every call start (audio mode "call" or "communication", i.e. phone and
Signal) if it is below that. During the call it keeps a floor of 60 %: if the volume falls below it, it sets it back
to 60 % at once. Louder is always possible; it never lowers. The percentages refer to the range between the
phone's smallest and largest step. The volume applies per output device (earpiece, speaker, headphones, Bluetooth);
the intent is that the volume guard always reads and sets that of the device currently in use (whether that holds
for Bluetooth is open). More than 8 corrections in 10 seconds (e.g. a held volume-down key) make it pause for
10 seconds. If a correction does not hold (3 failed attempts in a row or the third such pause in one call, e.g.
because the phone app resets the volume itself), it gives up for this call. Only then is the correction recorded as
failed (a set that is retried after a second is not), and this is shown in the admin area under "Volume" at "Call
volume" (Expected, Actual, last and failed call volume correction) and counted in "Device status". A later correction
that works clears it, and so does a later call that runs cleanly (with the protection on, the call volume at the
start value at least once, no correction left failed and no giving up).
On/off, the start value and the minimum are per-device settings (admin area -> Volume; defaults in `Config.kt`:
`GUARD_CALL_VOLUME`, `CALL_VOLUME_TARGET_PERCENT`, `CALL_VOLUME_FLOOR_PERCENT`); a change applies to a running call at
the next check.
**Untested on a real call:** this must be checked on the phone with the Google Phone app and with the Samsung Phone
app, each with earpiece, speaker, headphones and Bluetooth, plus a Signal call.

## Home screen after a call

The owner's decision: after hanging up, the person must land on ElderShell's home page, not in the Phone app's call
log (HyperOS shows the call log after a call). So after every phone call (incoming or outgoing, started from
ElderShell or not), once it has fully ended, the app brings its home page to the front. Per-device setting
"Home screen after a call" (Configuration, default on; key `return_home_after_call`, since settings schema 2).

- **Call state:** two sources, read together. The audio mode the volume guard follows (`AudioManager.getMode()`),
  delivered straight by its mode listener; and Telecom's "a call exists" (`TelecomManager.isInCall`, plus the
  telephony call state of every active SIM), which needs `READ_PHONE_STATE`: the app grants it to itself as Device
  Owner, always (not tied to the setting). A call rings or runs while the mode is not "normal" or Telecom has a call; that also covers
  a ringing call whose ringtone is suppressed (Do Not Disturb), the SIM choice and a dialling outgoing call, which do
  not change the mode. Not covered: typing a number in a dialer (no call exists yet) and Telecom's brief
  NEW/CONNECTING phase before dialling (not among the states `isInCall` reports, checked in AOSP `CallsManager`). A
  call counts once the mode "in call" was seen, which Android's Telecom sets for every SIM call. A call that only
  rang (missed or declined) does not count: the in-call screen just closes. VoIP calls such as Signal (mode
  "communication") do not count either. A call that comes back after the audio ended starts uncounted: a later
  ring-only call never inherits an earlier call's count.
- **When in doubt, nothing:** if the mode or Telecom's state cannot be read (also without `READ_PHONE_STATE`), the
  call is forgotten. Only the mode listener feeds it, not the guard's volume events or its 30-second check, so a call
  end is acted on only when it is seen as it happens; if the listener cannot be registered, the feature is off. The
  admin area's Diagnostics show "Home screen after a call" with what stops it (setting off, no Device Owner, guard
  not running, no mode listener, permission missing), or "could not be checked" / "could not be read" when the owner
  check failed or the per-device settings are unreadable (then the feature does nothing).
- **Debounce:** after a counted call the mode must stay "normal" and Telecom must have no call for 2.5 seconds; a
  waiting second call or a hand-over from one call to the next puts it back into a call. If Telecom still holds the
  call after the audio ended, it is asked again every 0.5 seconds for up to 5.5 seconds. One clock throughout
  (`elapsedRealtime`, which counts deep sleep): a follow-up later than 5.5 seconds after the end (the phone slept)
  does nothing. Logic in `guard/ReturnHome.kt` (unit tests), wiring in `guard/ReturnHomeAfterCall.kt`.
- **Cancelled by:** anything the person starts from ElderShell (a call, an app, a file picker) and opening the PIN
  pad or the admin area. These forget the call, also while it still runs, and drop a deferred return (below). The
  screen going off does not: it defers the return.
- **Deferred to the next unlock:** if, when the quiet period ends, the only reasons against the start are that the
  screen is off and/or the lock screen is showing (every other condition below allows it), the return is remembered
  instead, in memory only (gone with a restart of the app or the volume guard). This covers a call that ended on the
  lock screen and a call during which the screen went off (if the screen came back on before the call ended, that
  screen-off no longer counts). It fires at `ACTION_USER_PRESENT`, the only signal taken as the person's presence:
  Android sends it when the lock screen is dismissed and, on a phone whose lock screen is set to "None", on every
  wake-up (AOSP `KeyguardViewMediator.onStartedWakingUp`, checked in the Android 15 source). The screen merely coming
  on does not count. At that moment every condition is checked again; if any says no (also "a call rings or runs"
  or "the lock screen still shows"), the deferred return is dropped, not retried; a new call is then handled as
  usual. Only the first presence after the call's end can act, whatever state the return is in: if the person was
  already present since the end (for example unlocked during the quiet period), nothing waits and no later
  presence acts. It is also dropped by any new call (ringing, dialling, VoIP or answered; an answered call brings
  its own return when it ends), by anything the person starts in ElderShell, by opening the PIN pad or the admin
  area, by an unreadable call state, and 10 minutes after the call ended (same clock). If the phone slept so long
  that the quiet period's follow-up came late, it is never started directly: a late follow-up is considered only if
  the screen went off during the call or its quiet period, and then deferred only while the screen is still off or
  the lock screen shows; if the person is already using the phone it does nothing. The first presence after the
  quiet period stands in for a follow-up that is still delayed. The same holds when the phone slept while Telecom
  still held the call after the audio ended (its 0.5-second re-reads were delayed): the end then counts from when the
  audio ended, and the call state is read again before anything is started. If the screen receiver cannot be registered,
  nothing is deferred (the diagnostics say so). The app never turns the screen on and never starts anything while
  the screen is off or the lock screen shows. The screen receiver (off, on, user present) stays registered while
  the volume guard runs and does nothing unless a call is followed. The event log marks such a start as
  `after_call_deferred` (failed: `deferred_not_arrived`, `deferred_start:<error>`); the diagnostics row shows a
  waiting deferred return, or otherwise what the last call led to in plain words (as opening the PIN pad drops a
  waiting return, this usually reads "not shown, the admin area was open"; internally `deferred_dropped:admin_open`).
- **Remaining risk on a phone without a lock screen:** there `ACTION_USER_PRESENT` comes with every wake-up,
  whatever woke the phone. A full-screen alarm, or an incoming VoIP call that does not go through Telecom (so the
  audio mode and Telecom show no call yet), that wakes the screen within the 10 minutes cannot be told from the
  person picking up the phone, and the home screen may come to the front over it once. With a lock screen (even a
  swipe) this cannot happen: the wake-up alone sends nothing. **Not tested** on a real phone: whether HyperOS sends
  `ACTION_USER_PRESENT` on unlock, and whether the proximity sensor during a call sends `ACTION_SCREEN_OFF`
  (expected not to: the proximity sensor darkens the display, the phone stays interactive).
- **Never when:** the setting is off or the settings are not loaded; the admin area, "Manage apps" or an export or
  import file picker is open; ElderShell is already in front; the crash-loop escape or maintenance mode is active;
  the app is not Device Owner or not the HOME app; a call rings or runs (read again at the moment of acting); the
  user's storage is still locked (before the first unlock); the phone is in emergency callback mode (read from the
  platform's sticky broadcast, best effort: there is no public API for it); the screen is off; or the lock screen is
  showing (also while the emergency dialer is open over it). The last two defer the return (above) when they are
  the only reasons. The in-memory reasons are checked first, the system queries only when needed, the presence last.
- **Emergency calls:** an emergency call is not distinguished from other calls. During it the mode is "in call", so
  nothing happens; afterwards the only effect is showing the home page once, 2.5 seconds after the call has fully
  ended (or at the first unlock after it), and not at all while emergency callback mode is detected or the lock
  screen is showing.
- **Background start:** the start comes from the volume guard, a foreground service, which on its own is not allowed
  to start activities from the background (Android 10 and later). It relies on the exemption for "a device policy
  controller running in device owner mode", which the Android documentation listed among the allowed cases
  (developer.android.com, "Restrictions on starting activities from the background", as of 2024); without Device
  Owner the app does not try. Being the HOME app is not a documented exemption. Whether the start arrived is
  checked: each start carries a random token, and HomeActivity records "Home screen shown after a call" in the event
  log only when the start with that token reaches it (a HOME key press does not count); if it did not arrive within
  5 seconds (start blocked), "Home screen after a call: not shown" is recorded.
- **Tested:** on the Android 15 emulator as Device Owner (acceptance check 11d, also with the screen off during the
  call and once with the swipe lock screen). **Not tested** on Android 13, 14 and
  16, on HyperOS (which has its own permission for "display pop-up windows while running in the background" that may
  block the start despite Device Owner) and on One UI. Check the event log on the real phone after a test call.

## Crash-loop escape

If the app crashes repeatedly at start while it is the fixed home screen and safe mode is blocked, the phone would be
unusable. Therefore: 3 crashes of the same app version within 2 minutes (time since the phone started) lift the
settings restrictions and the fixed home screen, already on the third crash itself. A crash of another version starts
the count afresh, so crashes of the version before an update never count against the new one (and never mark it
faulty through the escape); an escape of the old version that had not gone through by then is dropped, and the new
version escapes after 3 crashes of its own. If that does not succeed there, the next start of the app makes
up for it, as long as it comes within the 2 minutes and without a reboot of the phone. Only crashes from an uncaught exception in Kotlin/Java count; crashes in
native code, "App not responding" (ANR) and being killed for low memory do not. Device Owner, the uninstall blocks,
the "Force stop" blocks and the granted permissions stay in place. The device values (see "Device values") are
neither written nor reset during the escape. The admin area shows a notice (the UI calls it
"crash escape"); "Turn restrictions back on" ends the crash-loop escape, and a maintenance mode that runs with it. The
"Maintenance mode" switch is greyed out during the escape (the restrictions are off anyway) and never ends it. An end
that cannot be stored changes nothing: the escape stays, nothing is re-applied and the admin area says so. Updates keep running during the escape (see
"Updates"), so a fixed release can arrive.

What the crash handler does and may wait for, on the thread that crashed first, in this order: first it counts the
crash (no lock), then the steps below (its lock waits are bounded; each waits only if another thread holds the
lock):

| Step | Bounded waits | Only on the escaping crash |
|---|---|---|
| Crash event (event log, synchronous) | up to 3 lock waits of 0.3 s | |
| Update trial counts the crash | 0.3 s lock, plus a synchronous event (3 x 0.3 s) if it marks the version faulty | |
| Update trial marks the version faulty | 0.3 s lock, plus a synchronous event (3 x 0.3 s) | yes |
| Restrictions and home screen lifted | 2 s policy lock | yes |
| "Crash escape" event, after the policy lock is released | 3 x 0.3 s | yes |

At most 0.9 + 1.2 = 2.1 s on an ordinary crash and 6.2 s on the escaping one. Not bounded: the writes to the
app's preference files (`commit`), the first load of such a file in the process, and the calls to the Device Owner
service. The phone's boot count is read once at process start and kept, so the handler does not ask the settings
provider for it. Another thread that crashes meanwhile waits at most 7.2 s (the 6.2 s + 1 s) for the first one and
then ends the process, so it does not cut off an escape that waited for every lock.

The escape also ends by itself, with what "Turn restrictions back on" does, when all of this holds: the escape
recorded the version that crashed when it fired (an escape from a build without that record never ends by itself); a
strictly higher version is installed, by the self-update; that version's 48-hour trial ran within one phone start (a
restart during the trial means it does not count here) without a single counted crash, it is not marked faulty, and
it has never crashed at all, also not after its trial (every uncaught crash records the version, outside the trial
and its lock); the app is Device Owner, "Remove Device Owner" is not under way, and the per-device settings can be
read; no maintenance mode is on (an
unreadable maintenance state counts as on); nobody is using the phone: no call is going on and none ended within the
last 5 minutes (watched since the app's process started, as for updates), the screen is off and it is within the
installation time at night of the updates (read from the phone's clock); and the escape has not already ended by
itself for this version. It is checked on the updater's background thread at every start of the app, by its own
hourly job (no network needed; like the update job it looks once more within the same run when only the 5 minutes
after a call held it back) and by the hourly update job, never in the crash handler. Anything that cannot be read
leaves the escape on; so does an end that cannot be stored (the escape is then marked again with its version, also
when that write fails as well, and nothing is re-applied). After an end the volume guard is started, whose
30-second tick re-applies whatever part of the policy failed at the end; the escape's own job goes with the escape
(also when it is ended by hand or Device Owner is given up). An escape mark left without Device Owner (a removal whose
last step failed, or an owner removed with `dpm remove-active-admin`) is forgotten by the next enforce that finds the
app is no Device Owner (not by one that cannot tell), so the job ends and a later provisioning starts without it.
A provisioning that no such enforce saw (the process ended by `adb install -r`, then `dpm set-device-owner`) forgets
it too: the first gain of Device Owner in a process (`AdminReceiver.onEnabled`, or the home screen seeing the app
change from no Device Owner to Device Owner; a failed owner check counts as neither) forgets an earlier owner's escape mark and maintenance window before it
enforces. Later gains of the same owner period (until the app is next seen without Device Owner) keep them, so a
live escape or window is never forgotten by a repeated broadcast in the same process; a repeated `dpm
set-device-owner` on a phone that already is Device Owner may send `onEnabled` again (from AOSP, not observed), and
in a new process that forgets a live escape or window. The event log gets "Crash escape ended by itself", and the admin area shows when and which versions
until the restrictions are next turned back on by hand after a later escape. If the new version then crashes into
the escape again, the escape records that version, so only a still higher version with a clean trial of its own can
end it: it cannot switch on and off in a loop.

Limits: during the escape another launcher is in front and the restrictions are off, so the 48 hours exercise only
what runs in the background (the app's start, the volume guard), not the home screen and not the restrictions. A bug
there shows only after the automatic end and makes the escape fire again, once per release at most (the escape then
records that version). Only uncaught Kotlin/Java crashes count, as for the escape itself: a native crash, "App not
responding" (ANR) or a home screen that starts but shows nothing are not caught, and the phone then stays on the
faulty home screen until someone ends it on the phone. A file of the app's settings that Android cannot parse at all
loads as empty and cannot be told from "nothing stored". In the
emulator this was checked with forced crashes (debug builds have the adb hook `crash_on_start` for this); on the real
phone it was not.

## Maintenance mode

In the admin area, the "Maintenance mode" switch lifts the 8 settings restrictions for 30 minutes (duration in
`Config.MAINTENANCE_MINUTES`), so that for example Wi-Fi can be set up. The fixed home screen, the uninstall and
"Force stop" blocks and the permissions stay, and the volume guard keeps running.
Maintenance mode ends by itself when the time is up or on a reboot of the phone (it counts the time since the
start), or when the "Maintenance mode" switch is turned off. None of these ends a crash-loop escape; during one the
switch is greyed out ("Turn restrictions back on" ends both). A switch-on or switch-off that cannot be stored (or a
switch-on while Device Owner or the boot count cannot be read) changes nothing and the admin area says so.
The device values (see "Device values") are not written during maintenance mode either: a value changed by hand
then is shown as paused and is set again when maintenance mode ends.

After expiry, the app sets the restrictions again in three ways: an alarm (`AlarmManager`, without the exact alarm
permission; Android may delay it by a few minutes, from Android 12 by up to about 10 minutes, and in deep sleep
until the next wake-up), the volume guard's 30-second tick and the return to the home page. So the end is not
guaranteed to the minute. An expired window is forgotten only by an enforce that knows the per-device settings
(only that one sets the restrictions again); until then the return to the home page keeps trying. In the emulator the end of a shortened maintenance mode was checked (check 8b), not the
behaviour in deep sleep.

## Event log

The app keeps the last 50 events in device-encrypted storage (works also before the first unlock): crashes,
crash-loop escape triggered, ended and ended by itself, failed corrections and start failures of the volume guard, restrictions that
could not be set (and are set again), maintenance mode turned on, turned off or expired, start and result of the
Device Owner removal, app update, phone start, changed admin PIN (only that it was changed, never the PIN), call
volume that could not be held, the home screen brought to the front after a call (and such a start that did not
arrive), every change of the per-device settings (source `admin`, `import` or `debug`, then
each value as `key: old -> new`), settings that could not be read (and are readable again), and the self-update's
steps (see "Updates"). An uninstall block the removal could not look for (the look at all packages failed) is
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
reports are in "Reports over Telegram"). If the app goes to the background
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

## Reports over Telegram

The app can send its status and event log to a Telegram chat of the person who looks after the phone (the admin): a
short notice about once a week as a sign of life, an alert soon after important events, and the report file (built
like "Share events") after an alert, when the deviations in "Device status" change, or with a sign of life when the
status or the event log could not be read. It
is meant for an admin who does not see the phone often and wants to know that it runs and when something went wrong. Nothing of it appears on the screens the person sees; everything is in the admin
area, section "Reports".

**Off by default.** The per-device setting "Send reports via Telegram" (key `telegram_auto_send`, settings schema 6,
default off) switches the automatic reports. While it is off, nothing is sent automatically; only a test message the
admin sends by hand goes to Telegram. While it is on but no bot token and chat ID
are stored, a run stops before any connection, and "Telegram status" says so (a deviation in "Device status"). The
bot token and chat ID are not per-device settings and are never exported: a settings file imported on another phone
can switch the reports on there, but that phone sends nothing until its own bot token and chat ID are entered.

**Setting it up.**

1. In Telegram, open the chat with @BotFather, send `/newbot` and answer its questions (a name, and a user name
   ending in `bot`). It answers with the bot token (`<digits>:<letters, digits, _ and ->`). Treat it like a password.
2. Open the chat with the new bot and tap "Start" (or send it any message): a bot can only write to a chat that has
   started it. For a group, add the bot to the group.
3. Find the chat ID, for example on your own computer: open `https://api.telegram.org/bot<bot token>/getUpdates` in
   a browser after step 2 and take the number after `"chat":{"id":`. A person's chat ID is a positive number, a
   group's starts with `-`. A user name (`@name`) is not accepted. That address contains the bot token, and a browser
   keeps it in its history: use a private window, or `curl` in a terminal, on your own computer, never on the phone.
4. On the phone: admin area -> "Reports" -> "Telegram bot". Enter "Bot token" and "Chat ID" (each field has
   "Paste"), then "Save". The format is checked while typing ("Not a bot token: digits, a colon, then letters,
   digits, _ and -", "Not a chat ID: a number, a group's starts with -"); "Save" stays off until both are valid.
   "Paste" takes only plain text from the clipboard, trimmed, and leaves the clipboard as it is; text longer than the
   longest valid value (117 characters for the bot token, 21 for the chat ID) is ignored (with a little room for
   surrounding spaces), and so is typing beyond that length. The bot token is shown as dots while it is typed, the chat
   ID is readable. Android is asked to block screenshots and screen sharing of the dialog (secure window), and the admin
   area (like the whole app) does not appear in the recent apps. The app marks the dialog as not meant for autofill and
   asks the keyboard not to learn from what is typed (`IME_FLAG_NO_PERSONALIZED_LEARNING`), but an autofill service or a
   keyboard may still see what is typed there. If that matters, enter the token on a phone without a third-party
   autofill service or keyboard. Afterwards the row shows only the ends: "Bot token ••••<last 4> · Chat ID ••••<last 4>"
   (a chat ID shorter than 8 digits not at all). If the values could not be stored, it says "The bot token and chat ID
   could not be stored. Nothing changed.". Removing them (see below) has its own message.
5. "Send test message" (possible once both values are stored; its hint says it sends a short message to the Telegram
   chat now, also while reports via Telegram are switched off) sends "ElderShell test message: Telegram reports from
   this phone reach this chat." at once, also while the reports are switched off, and shows the result below it
   ("Test message sent." or why not). After a message that went through, the screen waits at most 2 seconds
   (`TELEGRAM_TEST_APPLY_WAIT_MILLIS`) for the automatic reports to lift a stop, so the status next to the result
   normally already shows it. It runs only while the admin area stays open (leaving it stops the attempt, though a
   message already on its way may still arrive) and gives up after at most 90 seconds
   (`Config.TELEGRAM_TEST_TIMEOUT_MILLIS`; "Sending failed (timeout)."; a network error can end it sooner).
6. Switch on "Send reports via Telegram" (it asks nothing). The first run normally sends the alive notice soon after
   (and the report file if "Device status" shows a deviation), once an allowed network is there; Android decides
   when the job starts.

The steps in Telegram (1 to 3) are as Telegram describes them; the app was only ever tested against a local stand-in
for the Bot API, never against the real one.

**What is sent, and when.** A run decides from the event log and its own stored state, in this order:

- **Alert**, soon after important events: "ElderShell: <n> important event(s)", while the crash-loop escape is active
  the line "Crash-loop escape active", then, if not all fit, a line "not listed: ..." with the rest counted by kind,
  then one line per event (time, kind, the repeat count if above 1, its message cut to 120 characters), at most 20
  such lines: the escape and a faulty version first, then the newest of the rest. Important are a crash (`CRASH`), the
  crash-loop escape triggered (`ESCAPE_STARTED`), a volume guard that could not start (`GUARD_SETUP_FAILED`), a version
  marked faulty (`UPDATE_BAD_VERSION`) and a failed update (`UPDATE_FAILED`, except a run stopped after its download and
  an install superseded by a higher version). Everything else in the log (failed volume corrections, restrictions that
  could not be set, unreadable settings, maintenance mode, the Device Owner removal, a changed PIN) waits for the report
  file. An alert waits until the newest important event is 30 seconds old (`Config.REPORT_COALESCE_MILLIS`), so a burst
  becomes one alert; it comes at most every 15 minutes (`REPORT_ALERT_COOLDOWN_MILLIS`; events meanwhile go into the
  next one together); and at most 10 alerts go out within 24 hours (`REPORT_MAX_ALERTS`, `REPORT_ALERT_WINDOW_MILLIS`),
  after that alerts pause until the oldest of them is 24 hours old, while the alive notice goes on. The escape and a
  faulty version may pass the 15 minutes once per phone start, never the 10 a day. Important events that leave the
  50-entry log while an alert waits are normally still counted by kind and named in it.
- **Alive notice** (a sign of life): "ElderShell alive <time>", then the app version, whether the volume guard runs,
  the battery level, the number of deviations of "Device status" with up to 20 of them as `area:key` (as many whole
  ones as fit in the notice; a line counts the rest), the last phone start and the number of entries in the log that
  are newer than the last report file. An incomplete status shows `deviations: unknown (incomplete)`, with
  `at least N` added when there are known deviations (the list may then miss some). If the whole status cannot be
  read, the notice shows `ElderShell alive` without a timestamp, the escape line if active, and `status: unknown`. The
  notice normally becomes due 167 hours (`REPORT_ALIVE_PERIOD_MILLIS`) after Telegram last accepted or refused one and
  is attempted on the next run that can send it (an active call defers it); the periodic job runs about every 6 hours,
  so the notices come about once a week and their time of day drifts. A notice missing for well over a week is a sign
  that something is wrong: the phone is off, has had no allowed network, the app does not run, or sending fails
  ("Telegram status" says why). Look at "Telegram status" in between if in doubt: a week is a long time to notice.
- **Report file** `eldershell-report-<yyyyMMdd-HHmm>.txt`: built like "Share events" (first line
  `ElderShell report v1`, status, the archive, or the log if the archive cannot be read), with the status lines as
  its caption (at most 1000 characters). It goes out only:
  - after an alert (when the log has entries since the last file, as it normally has);
  - when the set of deviations in "Device status" in the status the file is built from differs from the one of the
    last file Telegram accepted with a complete status (an accepted file with an incomplete one leaves the earlier set
    in place): a new deviation, a changed one, or all compared deviations cleared (the file prints the deviations in
    its snapshot). Once the spacing below permits and no file is already owed, an automatic run compares the complete
    status in its report file. The periodic job runs about every 6 hours and Android can delay it; a one-shot run
    already due for another reason can check sooner. The comparison uses the report snapshot, so a deviation that
    clears before the snapshot is taken does not trigger a file for that change.
    The app keeps only a fingerprint of the last set (empty for no deviations, else the first 16 hex digits of a
    SHA-256 of the sorted `area:key` ids), stored when the file went out, with the identity of the Telegram
    credentials it went to: a known change of that identity starts from an empty set. With no file sent
    yet, a readable status without deviations brings no file for this rule. After a file sent for this rule alone was
    accepted or refused, the app waits at least 4 hours before it tries another one for this rule
    (`REPORT_DEVIATION_SPACING_MILLIS`). A status that some part of
    "Device status" could not be read for is no comparison: no file for this rule, and the fingerprint stays.
    The Telegram row's own deviation ("Telegram status" red) does not count here, but it can be in files and notices
    sent for other reasons.
  - with an alive notice Telegram accepted while the status (or some part of "Device status") or the event log could
    not be read (normally once per 167-hour notice period while that lasts).

  A new log entry alone (a phone start, a settings change, the home screen after a call) brings no file; it is in
  the next one. A file owed after an alert or an unreadable status that could not go out (no network, a failed send)
  stays owed and goes with the next run that can send. The upload is at most 1 MiB
  (`TELEGRAM_MAX_UPLOAD_BYTES`); beyond that the oldest events are left out, with a note in the file. A notice is at
  most 3800 characters (`TELEGRAM_MAX_MESSAGE_CHARS`).

**Switching on** (the first time, or again after the switch was off): the entries already in the log never alert;
only later ones do. A crash-loop escape that is active at that moment is alerted. The alive notice goes out at the
first run (it confirms that the set-up works), unless one went out less than 167 hours before; the report file
follows the rules above, and a report file still owed from before goes
out on its own. A stop or a wait after
failed sends from before the switch-off still holds.

**"Telegram status"** (shown while the switch is on or a bot token and chat ID are stored, or could not be read) says
what the automatic reports do. The red states count as a deviation in "Device status", but only while the switch is on.
On the screen the text follows an indicator: "not managed · Switched off", "Deviation · ..." for the red states, "OK ·
..." for the waiting states, "Ready" and "Last sent", "unknown · ..." where the table says so.

| It says | Meaning | What to do |
|---|---|---|
| "Switched off" | the switch is off | nothing |
| "Not set up: enter bot token and chat ID" (red) | the switch is on, nothing stored | enter both, or switch off |
| "Stopped until set up again: ..." (red) | Telegram refused the setup; nothing is sent automatically any more | see the causes below |
| "Several messages in a row were rejected (...)" (red) | 3 sends in a row (`REPORT_REJECTED_WARN_COUNT`) were refused for their content and dropped | "Send test message"; in a group, check that the bot may send messages and files there |
| "<time>: sending failed (...), tried again later" (red) | a send failed (no answer, a server error, Telegram asked to wait); tried again by itself | nothing; if it stays, check the network |
| "Waiting: an unmetered connection is needed (“Only over Wi-Fi” is on)" | "Only over Wi-Fi" is on and the network now is metered (usually mobile data, or a Wi-Fi marked as metered) | nothing; the reports go on once there is an unmetered one |
| "Waiting: no network" | no network, or its state could not be read, also with "Only over Wi-Fi" off (both report jobs need a network) | nothing; the reports go on once there is one |
| "Waiting: locked until the phone is unlocked" | restarted and not unlocked yet | unlock the phone once |
| "Bot token and chat ID could not be read" (indicator "unknown", no deviation) | their file could not be read this time | look again later |
| "Status could not be read" (red) | the report's state file could not be read; nothing is sent automatically while that lasts | look again later |
| "Ready" / "Last sent <time>" | set up; no automatic send went through yet / the last automatic send that went through (a test message does not count) | nothing |

Causes of "Stopped until set up again", each with its technical id: "Bot token invalid or revoked" (`http_401`) or
"Bot token not found" (`http_404`): get the token from @BotFather again and enter both values again; "Bot blocked or
chat not started" (`http_403`): open the bot's chat in Telegram, unblock it or tap "Start"; "Chat ID not found"
(`chat_not_found`): check the chat ID and that the chat was started; "The chat has a new chat ID" (`chat_migrated`):
a group was turned into a supergroup, enter its new chat ID; "Stored bot token or chat ID not valid": enter both
again. The stop ends when the bot token and chat ID are saved again (the same values count) or, normally, when a
test message goes through. "Send test message" shows the same causes ("Not sent: ...") and, for other failures,
"Sending failed (...)." with the wait Telegram asked for, if any.

After a failed send the next try waits 2, 5, 15, 30, 60, 180 and then every 360 minutes, plus up to 10 %
(`REPORT_BACKOFF_MILLIS`, `REPORT_BACKOFF_JITTER`), or as long as Telegram asks if that is longer (HTTP 429, at most
24 hours). After 10 failures in a row (`REPORT_MAX_URGENT_FAILURES`) only the periodic job tries again. A refusal of
one message for its content (HTTP 400, or 413 without a wait) drops that message, not the next; a 400 that says the
chat is not found or has moved is a stop (see above), and a 413 with a wait (`Retry-After`) is tried again.

**Only over Wi-Fi.** The reports follow the per-device setting "Only over Wi-Fi" in the same way as the updates (see
"Updates"): while it is on (the default), the automatic reports use only a network Android does not count as
metered. Both report jobs wait for such a network, and every request is opened on the network the rule allowed; the
app stops it when it notices that this network is lost or becomes metered. A send stopped before the app began
writing its body waits ("Waiting: ..."), no failure; one stopped later counts as failed, as Telegram may have
received it. With the setting on, "Send test message" on a metered network (usually mobile data, or a Wi-Fi marked
as metered) asks first ("Send over mobile data?"); "Send over mobile data" allows exactly that one message (a few
hundred bytes), never stored; without any network it asks nothing and says "Not sent now: no network". With the
setting off it never asks, and without a network the test simply fails. The "Only over Wi-Fi" switch is one setting for
both and is shown once: in the Updates section, or, in a build without an update source, in the Reports section (the
Updates section shows no switch there). Its supporting text depends on the position: on, "Updates and reports via
Telegram use only a network Android does not count as metered (usually Wi-Fi), never mobile data." and the hotspot note;
off, "Updates and reports via Telegram also use mobile data and Wi-Fi marked as metered.". Switching it off asks first:
"Updates and reports via Telegram then also use mobile data. On a phone without a data flat rate that can cost money:
one update can be more than 30 MB, a report is small. Allow mobile data?".

**During a call, before the first unlock, without Device Owner, in maintenance mode.**

- During a call (phone or internet call, read as for the updates) no automatic request starts: the run waits 5
  minutes (`REPORT_CALL_DEFER_MILLIS`) and tries again, no failure. A request already under way when a call starts is
  not stopped; a call state that cannot be read does not hold the reports back, and a test message is sent anyway.
- After a restart nothing runs until the phone is unlocked once: the report jobs and checks start only then, and the
  bot token is in credential-protected storage. Afterwards the usual rules apply to what is still in the event log
  from that time. With a PIN, pattern or password a phone that nobody unlocks sends nothing; the missing alive notice
  (up to a week) is then the only sign. With a swipe or no lock screen Android unlocks this storage at start by
  itself, so the reports start without anyone at the phone.
- The reports need no Device Owner: they go on after "Remove Device Owner". What the status and the call check can
  read then depends on the permissions the app still has.
- Maintenance mode and the crash-loop escape do not pause them; during the escape the notice and alerts carry the
  line "Crash-loop escape active".
- While the per-device settings cannot be read, nothing is sent automatically and the jobs stay as they are; a test
  message then counts "Only over Wi-Fi" as on.

**Privacy and security.**

- This is the app's second outbound connection, besides the self-update, and it is made only while the switch is on
  and a bot token and chat ID are stored, or when the admin taps "Send test message". It is only `POST` over HTTPS
  on port 443 to `api.telegram.org` (`sendMessage` and `sendDocument`), with the system's certificate authorities
  only (no user-installed ones), no redirect followed (a 3xx counts as a failure), no cookies or cache, the fixed
  User-Agent `ElderShell-Report`, timeouts (15 s to connect, 30 s per read, 60 s for a whole message, 90 s for a
  file) and answers read up to 64 KiB. A release build cannot be pointed anywhere else.
- The app never asks Telegram for anything (no `getUpdates`, no webhook) and accepts no commands: what anyone writes
  to the bot changes nothing on the phone.
- What leaves the phone: the bot token (in the request path, to Telegram only), the chat ID and the texts above, so the
  status (app version, commit and build type, volume guard, battery, deviations as `area:key`, last phone start and its
  number, and in the report file the time it was made with the phone's time zone) and the event log (kinds, ids, package
  names, error class names and the top 5 stack frames of crashes, times). Never
  contacts, contact names, phone numbers, the call log or the content of notifications or messages: the event log
  does not hold them (see "Event log"). What the log does show is when things happened, including the end of calls
  ("Home screen shown after a call" and its failures) and failed call volume corrections: the reports tell when
  calls took place, not with whom. Package names of apps appear in deviations and in settings changes. Telegram also
  sees the phone's IP address and the times of the sends.
- The Telegram chat is **not end-to-end encrypted**: Telegram can read every notice and report file. The bot
  token dialog says so.
- The bot token and chat ID are kept in the file `telegram_credentials` (SharedPreferences) in the app's
  credential-protected storage, readable only after the first unlock. The app keeps them out of the settings export,
  the backup and a device transfer (see "Restrictions"), the reports, the event log and its own log lines, and the
  row shows them only masked; the dialog starts empty, so a stored token is never shown again, only replaced. While
  they are typed, the chat ID is readable and the keyboard or an autofill service may see both (step 4); "Paste"
  leaves the clipboard as it is. Errors are logged only as fixed ids (`http_401`), never with the URL that carries
  the token.
- What that protects against: other apps reading the stored file (Android's app sandbox), someone holding the phone
  before its first unlock (only with a PIN, pattern or password as screen lock; with a swipe or none the storage is open
  from the start), and someone with the admin PIN reading the token off the screen. What it does not protect against:
  someone with the unlocked phone and the admin PIN can replace or remove the values, switch the reports off or send
  test messages; on a rooted phone, or with `adb shell run-as` on a debug build, the file can be read in plain text (the
  app adds no encryption of its own). Whoever has the bot token controls the bot, not the phone.

**Switching it off and removing it.** Switching "Send reports via Telegram" off cancels both report jobs and stops a
run under way before its next request; a message already on its way can still arrive. "Telegram bot" -> "Remove bot
token and chat ID" deletes both values (without asking) in one write together with a new identity: normally either
both are gone or nothing changed. If the message "The bot token and chat ID could not be removed. Open this dialog
again and check." appears, do that (see "Limits"). Removing the
Device Owner keeps both; "Clear storage" or uninstalling the app deletes them. To make a token useless, revoke it in
the chat with @BotFather (`/revoke`, or `/deletebot` for the whole bot). Telegram then refuses it at the phone's next
send (expected as `http_401`; checked only against the stand-in, see above): "Telegram status" shows "Stopped until
set up again: Bot token invalid or revoked (http_401)", red in "Device status" while the switch is on, and nothing
more is sent automatically until values are saved again or a test message goes through.

**Limits.**

- A message may arrive twice: a send cut off after its body began (network change, timeout) counts as failed and
  goes again after its back-off, although Telegram may have received it. While the report's state file cannot be
  written (storage full), one app process remembers what it sent in memory and does not repeat it, but every new app
  process may send the same items once more, without the alert times of the earlier one: a repeat per process start,
  not a loop.
- An alert can be late: it waits for an allowed network (with "Only over Wi-Fi" on, an unmetered one), for the end
  of a call, for the first unlock, and for Android to start the job.
- The cool-down and the daily cap count by the phone's clock. A clock set forward ends the cool-down early, and each
  earlier alert drops out of the cap once it is 24 hours old by the new clock: set forward by a day or more, the alert
  owed then goes out at once, and with it up to 10 alerts may go out within the next 24 hours. Stored times more than 2
  hours ahead of the clock (`REPORT_CLOCK_TOLERANCE_MILLIS`) count as a clock set back: the alive notice is then due at
  once, alert times count as now (so the cool-down and the cap still hold), and a stored retry time is cut to at most 24
  hours ahead.
- After a run the next one-shot run waits at least 30 seconds (`REPORT_MIN_DELAY_MILLIS`), also when a job is
  stopped again and again; only a check that finds something due at once (for example at a switch-on) can start
  it sooner.
- A failed removal of the bot token and chat ID together with a second fault (for example the storage failing while
  the app puts the old values back) can leave a state other than "nothing changed": after that message, open the
  dialog again and check what is stored.
- In rare double faults an event logged while the switch was off can alert at the next switch-on, and an entry can
  be alerted once more after the event log's numbering started again.
- Deviations are seen only at the runs that compare them: one present only between them, or while sending was
  stopped, waiting or deferred, brings no file. A version that kept no fingerprint counts as "nothing reported".
- A read that fails inside a part of "Device status" that then answers with a default (a value or a permission read
  as missing) still counts as a complete status, so its deviation can drop out and look like a recovery.
- A check (after an unlock, a settings change or a new log entry) that finds nothing else due cancels the retry a
  deferred or held-back file for changed deviations asked for; a later periodic run can check again and send a file
  if the change is still due and sending is allowed.
- Credentials replaced just while a file for changed deviations is being sent can bring the new chat one file that
  only shows a recovery.
- A missing alive notice says something only after a week. Between notices a working phone can be quiet even if a
  deviation came and went.

**Testing (debug builds only).** A debug build may point the reports at a local test server instead of the Bot API
(loopback addresses only, plain HTTP allowed only there). `scripts/TelegramTestServer.java` is such a stand-in
(`java scripts/TelegramTestServer.java --port 8766 --token <test token> --chat <test chat id>`; the emulator reaches
it with `adb reverse tcp:8766 tcp:8766`): it answers `sendMessage` and `sendDocument` as the Bot API would, or with a
mode set through `GET /mode?m=<mode>` (`ok`, `401`, `403`, `429`, `400chat`, `400other`, `413`, `500`, `redirect`,
`stall`), counts the requests (`GET /count`) and prints one line per request without the token or chat ID. The debug
hooks (tag `ElderShellReport` in logcat), each as `adb shell am broadcast -n
dev.eldershell.app/.report.DebugReportReceiver -a <action>`: `report_base_url --es url http://127.0.0.1:8766`,
`report_base_url_reset`, `report_credentials --es token <test token> --es chat <test chat id>` (refused while no test
URL is set), `report_credentials_clear`, `report_switch --ez on true|false`, `report_event` (records an important
event), `report_check`, `report_run` (a run like the jobs'), `report_test [--ez metered true]` (like "Send test
message"), `report_state` and `report_reset` (switch off, jobs cancelled, values and test URL cleared, state
forgotten). None of them logs the token or chat ID.

## Updates

The app can update itself from the GitHub Releases of one repository. This and the Telegram reports (see "Reports
over Telegram", off by default) are the app's only uses of the network (permission `INTERNET`); without a repository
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
admin area, or until the new version has passed its trial without a crash (see "Crash-loop escape": then it ends by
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

## Internal structure

What a change must know about start order, storage, threads and periodic work. The behaviour is in the sections above.

**Start order.** `ElderShellApp.onCreate` runs, in this order: `Events.install` (cheap, opens nothing; every later step
can record); `UpdateWork.installProbation` (the crash handler counts crashes of a new version through it); the
crash-loop check (`CrashGuard.isEscapeDue`, then `UpdateWork.escaped` and `PolicyApplier.escapeCrashLoop`, from the
static lists only, before anything that could crash again; the crash history is cleared only after a complete escape);
`installCrashRecorder` (before any background thread starts, so a crash there counts; reads the boot count once for the
handler); `Events.startArchive`; `OldAppPolicyCleanup.request`; `DeviceSettingsStore.preload` (on the thread
`eldershell-settings`, 3 tries 1 s apart; after the crash check, which must not depend on the settings);
`afterSettingsLoaded`; `DebugHooks.install` (debug builds only); `CallQuietObserver.ensure` (calls are watched from
process start, guard or not); `CacheReportFiles.deleteLater`; `UpdateWork.onProcessStart` (on the updater thread:
recover an install, sync the update job, check the escape's automatic end); `ReportWork.onProcessStart` (a check of
the Telegram reports on a report worker: the jobs follow the switch, an important event a crashed process left is
picked up; nothing before the first unlock). No step lets an exception out.

Main-thread code never reads the settings file: `settingsForCaller` returns only what is loaded and starts a preload
otherwise. Until then enforce leaves restrictions (except for maintenance mode and the escape), the force-stop list and
other apps' uninstall blocks as they are (`PolicyPlan.of` with null settings), the home screen uses
`DeviceSettings.NOT_LOADED` (markers and charge hint off) and no device value is written. What catches up once the
settings are loaded: `ElderShellApp.afterSettingsLoaded` (`enforceCore`, which also queues a device values pass,
`SignalNotificationListener.refresh`, `UpdateWork.sync`, `ReportWork.settingsChanged`, then `SettingsApplied.signal`);
in `HomeActivity` a collector of `DeviceSettingsStore.flow` (settings, call log observer, contacts reload) and one of
`SettingsApplied.count` (call log observer and reload: `READ_CALL_LOG` may only now be granted);
`VolumeGuardService.onCreate` (checks the volumes once they are loaded). Background code loads the settings itself
(`DeviceSettingsStore.currentOrNull`).

**Storage.** Device-protected storage is readable before the first unlock (boot receiver, guard); the rest is not.

| Store | Storage | Owner | Remove Device Owner / crash-loop escape |
|---|---|---|---|
| prefs `policy` | device | `PolicyState` (maintenance window, `home_applied`, `crash_escaped`, `crash_escape_version`, `crash_escape_auto_end_*`), `CrashGuard` (`crash_times_elapsed`, `crash_boot_count`, `crash_version_code`), `GuardRecord` (`guard_*`), `CallVolumeRecord` (`call_volume_*`), `admin/StoredPin.kt` (`admin_pin_hash`) | release: `clearLocalState` removes the `PolicyState` keys in one write once Device Owner is gone, the rest stays; an enforce that finds no Device Owner removes what is left of them; escape: sets `crash_escaped` and its version, removes `home_applied` and, once complete, the crash history |
| prefs `device_settings` | device | `DeviceSettingsStore` | kept (see "Per-device settings") |
| prefs `events`, file `events_archive` | device | `EventLog`, `EventArchiver` | kept (see "Event log") |
| prefs `updater` | device | `Updater`, `UpdateProbation` (through `RestoringStore`: a write that fails on disk is undone in memory) | kept by the release; on a crash `UpdateProbation` records the version and counts a trial crash, the escape marks the version on trial faulty |
| `update/download.tmp`, `update/candidate.apk` in `noBackupFilesDir` | credential | `SystemUpdateOps` | kept; deleted by the updater |
| prefs `managed_apps`, `favourite_order` | credential | `ManagedAppsStore`, `FavouriteOrderStore` | kept |
| `cache/reports/eldershell-report.txt` | credential | `CacheReportFiles` | kept; deleted as in "Event log" |
| prefs `report_state` | device | `ReportRunner` through `KeyValueReportStateStore` (what the Telegram reports last sent and when, alert times, back-off, a setup stop, important events owed; no secrets) | kept |
| prefs `telegram_credentials` | credential | `TelegramCredentialsStore` (`bot_token`, `chat_id`, and `identity`, a random number that changes with every save and removal) | kept; "Remove bot token and chat ID" deletes the two values and keeps the file with a new `identity` |
| prefs `app_ledger`, key `app_policies_clean` in `policy` | device | `DpmOldAppPolicyOps` (read, then deleted) | the release runs the clean-up once more first |
| prefs `debug_hooks`, the external files directory | device, external | debug builds only | kept |

**Threads.** The main thread runs `HomeActivity` (with `enforceCore` in `onCreate`), Compose, every `onReceive` and
`VolumeGuardService` (its 30-second tick calls `PolicyApplier.tryEnforce`, which skips a round while the policy lock is
held; `ReturnHomeAfterCall` runs on its handler). Single-thread executors, each daemon: `ElderShellEvents` (event log
writes, archive transfers), `eldershell-receiver` (`ReceiverWork`: boot, update, Device Owner and maintenance alarm
broadcasts, which finish their `PendingResult` there; the install status goes to the updater thread), `eldershell-sweep`
(`UninstallSweepWork`), `eldershell-old-apps` (`OldAppPolicyCleanup`), `eldershell-device-values` (`DeviceValueWork`),
`eldershell-updater` (`UpdateWork`: every updater step, one at a time through `SerialWork`). `ScheduledRun.timer` has
two `eldershell-update-retry` threads, one per job, which wait for the updater thread. `eldershell-report`: a pool of
at most 3 daemon threads at minimum priority (`ReportWork`: the Telegram reports' checks, runs and blocking requests;
never shared with the updater), which end after 30 s idle; `telegram-watchdog`: one daemon thread that breaks off a
request past its deadline or cancelled, ending when idle. Short-lived:
`eldershell-settings`, `ElderShellReportCleanup`, `ElderShellNetworkStop`. Debug builds add `eldershell-debug` and
`eldershell-debug-update` for the adb hooks. Coroutines on `Dispatchers.IO` / `Default` serve the admin area, contacts,
call log, photos and the app buttons (`PackageManager` lookups and the `managed_apps` file; the home page's own app
button is looked up once on the main thread at the process's first start, so the first frame does not show it greyed
out); `CallQuietObserver` gets the audio mode on a Binder thread. Never on the main thread: reading or
writing the settings file, `PolicyApplier.enforce`, `status`, `sweepUninstallBlocks`, `releaseDeviceOwner`,
`startMaintenance`, `endMaintenance`, `endEscape`, the event archive and its clearing, and the blocking `UpdateWork` calls.

**Locks.** `PolicyApplier.lock` (process-wide) guards every change of the core policy, maintenance, the escape and the
release; `HomeActivity.onCreate` waits for it on the main thread (`enforceCore`), the crash handler at most 2 s.
`UpdateProbation.LOCK` guards the trial keys (0.3 s for the crash handler). `EventLog` has `ioLock` and `lock` (0.3 s on
the synchronous and crash path). Orders found in the code, outer first: `PolicyApplier.lock` → `DeviceSettingsStore`
lock → `EventLog` lock; `EventArchiver` lock → `EventLog.ioLock` → `EventLog` lock; `DeviceValueKeeper.passLock` →
`DeviceSettingsStore` lock → `EventLog` lock (a device values pass never takes `PolicyApplier.lock`);
`UpdateProbation.LOCK` → `EventLog` locks; `ForeignRestrictionCleaner` (under `PolicyApplier.lock`) → `EventLog` lock;
the lock of `ReportRunner` → `EventLog` locks (the log's snapshot is read under it); `ReportSchedule`'s jobs lock →
its state lock (a leaf; the main thread takes only that one).
The crash handler takes `UpdateProbation.LOCK` and `PolicyApplier.lock` one after the other, never both (see "Crash-loop
escape"). The release stops the device value writes first (`DeviceValueKeeper.stopWrites`: its write lock, at most 5 s, never
under `PolicyApplier.lock`), then waits for the clean-up and looks at every installed package for uninstall blocks,
both before it takes `PolicyApplier.lock`; it looks again under the lock only if an enforce blocked a package since
(`releaseWithSweepFirst`). Small monitors around their own
state, which take none of the locks above: `SerialWork`, `RunControl` (its `proceed` decides under it, then records the
install start and commits the session outside it, so a job stop never waits for that), `Coalescer`, `CallQuiet`, `CallQuietObserver`, the
stop monitor of `DeviceValueKeeper` (also taken under `PolicyApplier.lock`, by every enforce as Device Owner),
`ManagedAppsStore`, `FavouriteOrderStore`, `CacheReportFiles`, `PinChecker` and the PIN credentials,
`TelegramCredentialsStore`, `CheckQueue`, and the Compose
`Mutex` of the admin area and of `AppRoot`.

Nothing may throw out of `Application.onCreate`, a receiver, the guard service or a composable (`CONTRIBUTING.md`). This is
kept by hand: each step of `ElderShellApp` catches; a receiver catches `Throwable` itself or hands its work to
`ReceiverWork` or a `Coalescer`, which catch it and always finish the broadcast; the guard runs its steps in `safely`;
composables have no common wrapper, each catches its own system calls. `ReturnHomeSignals` holds volatile flags that
`HomeActivity`, the guard (`ReturnHomeAfterCall`) and `AdminBackend` share: every new way for ElderShell to start
another activity calls `ReturnHomeSignals.ownAction()` first, a new admin screen sets `isAdminArea` in `ui/Screen.kt`
(reported as `adminOpen`), and a file picker sets `pickerOpen`.

**Periodic work.**

| What | Needs | Scheduled / cancelled |
|---|---|---|
| Guard tick, 30 s (`VolumeGuardService`) | the guard running (sticky, direct-boot aware) | with the service |
| Maintenance alarm (`SystemMaintenanceAlarm`, `setWindow`, 1-minute window) | nothing | set by enforce while a window runs; cancelled by enforce without one and by the release |
| Update job 3701 (`UpdateScheduler`, hourly, flex 15 min, persisted) | an unmetered network while "Only over Wi-Fi" is on, else any; never before the first unlock | `UpdateWork.sync` (process start, settings loaded, settings change); cancelled without a repository or with the channel "Off"; kept while the settings cannot be read and after the release (without Device Owner each run stops before any request) |
| Escape-end job 3702 (`EscapeEndScheduler`, hourly, persisted) | no network; never before the first unlock | scheduled by every escape check that finds the escape on; cancelled by one that finds it off, the automatic end, "Turn restrictions back on" and the release (an escape mark left without Device Owner is forgotten by the next enforce, see "Crash-loop escape") |
| Report job 3703 (`ReportSchedule`, `ReportJobService`, periodic 6 h, flex 1 h, persisted) | an unmetered network while "Only over Wi-Fi" is on, else any; never before the first unlock (not direct-boot aware) | by every report check or run with the switch on, only when none is pending or its definition or network differs; cancelled with 3704 when the switch is found off; left as it is while the settings cannot be read |
| Report job 3704 (one-shot, minimum latency, persisted, no deadline) | as 3703 | the urgent run a check or run asks for (due now: no delay; otherwise at least 30 s, `REPORT_MIN_DELAY_MILLIS`); cancelled when nothing is waiting and when the switch is found off |

If JobScheduler refuses a report job or throws while the switch is on, the running process tries again: a check is
asked for after 1, 5, 15 and 30 minutes (`REPORT_SCHEDULE_RETRY_MILLIS`), then every 30 minutes, until the jobs
are set up or the switch is off (the steps start again from 1 minute after that). Each retry is posted twice, as an
alarm (`AlarmManager`, in this process, which may be dropped) and on the main thread's handler; the first of the two
acts, the other does nothing. Before it asks for the check it arms the next step, so the retries go on also when that
check ends before it reaches the jobs. Recovery needs one of the two posts to be accepted and delivered (if both are
refused, only the next report check asks again); rare concurrent outcomes can also end the retries early.

Charging, screen, Device Owner and the night window are conditions of the run (`UpdateGate`), not of the job. A stop
(`onStopJob`) gives up only that job's run. The escape's automatic end needs no network and no update channel (job 3702,
process start, and the start of every run of job 3701), but it needs a higher version that the self-update installed:
while updates are off or cannot reach the repository, none comes and the escape stays until ended by hand. Call,
network, back-off and the alert limits are conditions of a report run (`ReportRunner`), not of its jobs; a report job
is given up and finished after 8 minutes (`REPORT_JOB_MAX_MILLIS`, a timer on the main thread's handler; a blocking
request of that run may take longer to end, and its result is ignored), and a report check is asked for at process
start, at the first unlock (`BOOT_COMPLETED`), after every settings change, after the bot token and chat ID are saved or
removed, after a test message that went through, and when an important event is recorded (never on the crash path).
Receivers: `BootReceiver` (locked boot, boot, own update), `AdminReceiver`, `MaintenanceAlarmReceiver`,
`UpdateStatusReceiver`.

## Known gaps

- In the quick settings (status bar), mobile data can still be turned on and off despite the restrictions
  (emulator, Android 15). There is no restriction of its own for this. Wi-Fi can no longer be switched there with
  the restrictions; to set up Wi-Fi, turn on maintenance mode.
- With a Device Owner, Android permanently shows "This device belongs to your organization".
- The app cannot dial emergency numbers (112, 110, 911) directly: for these, Android opens the Phone app with the
  number. The app therefore opens it itself on purpose, without its own confirmation; the person must start the
  call there.
- The minimum volume is only observed on Android 15. The volume guard does not lift "Do Not Disturb" on HyperOS
  (see above).
- The PIN is in the APK as a hash and can be recovered from it (see "Setting the admin PIN").
- Telegram bot chats are not end-to-end encrypted, a Telegram report may arrive twice or late, and a failed removal
  of the bot token and chat ID can in rare double faults leave a changed state (see "Reports over Telegram",
  "Limits").

## What is tested and what is not

Tested on the Android 15 emulator (`google_apis`, not Xiaomi): setting the Device Owner via adb, the restrictions,
the volume guard, reboot, update via `adb install -r`, the self-update N -> N+1 from a local test server (and the
refusal of a differently signed APK), removal of the Device Owner, the provisioning script.

On real phones:

- Xiaomi Redmi Note 13 4G (HyperOS, Android 15): the debug build runs as Device Owner (set once via adb; a testOnly
  debug build whose Device Owner can be removed via adb) and as the home screen, with the volume guard running and
  the restrictions applied. A "Do Not Disturb" set to "Priority" was not lifted there (see "Volume guard"). On
  Xiaomi, an install over adb brings up a prompt on the phone ("Install via USB") that must be tapped by hand, so
  unattended adb installs do not work there. Not yet verified on this phone: the release build, the self-update,
  export and import of the settings, and the return to the home screen after a call.
- Samsung Galaxy A18: not tested yet.

Not tested on a real phone, in particular:

- the autostart and battery restrictions of MIUI/HyperOS against the foreground service,
- the other HyperOS quick settings tiles (beyond the "Do Not Disturb" result above),
- the real ringtone volume on incoming calls,
- behaviour when a Google account is added after the setup,
- Android 16,
- the device values on HyperOS (see "Device values"): whether its Emergency SOS follows `emergency_gesture_enabled`,
  whether the power button ends a call with its dialer, whether it keeps or resets the values, its font size steps,
  the home screen at 130 %, and the release build's blind write of the SOS key (debug builds can read it, so the
  emulator never showed the release path),
- "Only over Wi-Fi" on real mobile data or a real hotspot (another phone's hotspot, a mobile Wi-Fi router): the
  emulator only had its Wi-Fi marked as metered (`cmd netpolicy`), so whether Android marks a given hotspot as
  metered, and how quickly it reports a switch from Wi-Fi to mobile data during a download, were not seen,
- the markers: real missed calls over the mobile network, whether HyperOS writes the call log the same way (type,
  number in the format `+49…` or `0…`), whether `READ_CALL_LOG` is granted by the Device Owner on HyperOS (checked
  in the emulator with a Device Owner, see acceptance test), whether HyperOS keeps the notification listener alive
  and accepts `cmd notification allow_listener`, and how the real Signal behaves (which notifications it marks as
  ongoing, whether it removes them when read). Signal is not installed on the emulator; it was checked with a test
  notification from the shell (see Development).

The self-update of a release-signed build from the real GitHub Releases (and with it the pinned route's network watch
on a real phone, and a Wi-Fi loss during a real download) is untested until the first real release: every self-update
so far was a debug build from the local test server on the emulator.

The Telegram reports were never tested against the real Bot API or on a real phone: only against local stand-ins.
JVM tests cover the decision logic (`ReportRunnerTest`: coalescing, cool-down, daily cap, back-off and the failure
limit, setup stops tied to the credentials, the first switch-on, the weekly notice, when the report file goes (the
deviation fingerprint), clock jumps, concurrent runs), the schedule of the two
jobs (`ReportScheduleTest`), the alert and notice texts (`ImportantEventsTest`), the request bodies, the answers of the
Bot API (`TelegramResponseParserTest` and a robustness test) and the transport against a local server on 127.0.0.1
(`TelegramHttpTest`: redirects not followed, size limits, deadlines, cancellation, network stops), the credential
checks and store (`TelegramCredentialsTest`, `CredentialProtectedStoreTest`), the status row (`TelegramStatusTest`),
and that neither the bot token nor the chat ID reaches selected transport results and the app's log messages
(`TelegramLeakTest`, and the source tripwire `TelegramSourceTest`); `SeniorScreensReportSourceTest` checks that the
source files of the five screens the person sees do not refer to the reports. Instrumented tests on the UI emulator
cover the jobs through the real JobScheduler (`ReportJobsTest`, with the endpoint on a closed loopback port), the
credential store's file in credential-protected storage and its backup exclusions as configured
(`TelegramCredentialsStoreTest`), the platform's `HttpURLConnection` against a loopback server (`TelegramLoopbackTest`)
and the "Reports" section against a fake backend (`AdminScreenTelegramTest`). Acceptance check 12r runs the whole path
on the Device Owner emulator against `scripts/TelegramTestServer.java`.

Provisioning a device that has accounts or further users was not tried. The script's checks for this are only
tested against the emulator's output (without accounts).

## Development

Everything runs in the Nix shell; there is no Android Studio. Always run commands from the repository root:

```sh
nix develop                                   # interactive shell
nix develop -c ./gradlew assembleDebug        # debug APK: app/build/outputs/apk/debug/app-debug.apk
nix develop -c ./gradlew assembleRelease -Peldershell.updateRepository=<owner>/<name>
                                              # release APK (without a key: app-release-unsigned.apk); without a
                                              # repository only with -Peldershell.noUpdates=true
nix develop -c ./gradlew testDebugUnitTest    # JVM tests
nix develop -c ./gradlew check                # all code checks and the JVM tests (acceptance command)
nix develop -c ./gradlew ktlintFormat         # fix the Kotlin formatting where ktlint can
```

### Code checks

`nix develop -c ./gradlew check` is the command every change must pass. It needs no device and runs:

- the JVM unit tests;
- Android Lint for the debug and the release variant; every finding is an error. Checks that do not apply are
  switched off in `app/lint.xml`, each with its reason; a single false positive is suppressed where it occurs
  (`tools:ignore`, `@SuppressLint`), also with a reason. There is no lint baseline;
- ktlint on all Kotlin sources and build scripts, with the rules in `.editorconfig` (IntelliJ IDEA style, 120
  columns, trailing commas); `./gradlew ktlintFormat` fixes most findings;
- the Kotlin compiler with warnings as errors, also for the release code and the instrumented tests (compiled, not
  run);
- `bash -n` and shellcheck on `scripts/*.sh` and `scripts/hooks/*` (Gradle task `checkScripts`).

A pre-commit hook runs the quick part (ktlint, `bash -n`, shellcheck) on the staged files only. It checks the
staged content and never changes a file. Activate it once per clone:

```sh
git config core.hooksPath scripts/hooks
```

The hook needs `ktlint` and `shellcheck`, which the Nix shell provides; outside it the hook runs itself inside
`nix develop`. `git commit --no-verify` skips it.

Instrumented tests (`app/src/androidTest`) run with `./gradlew connectedDebugAndroidTest` against a running
emulator; set `ANDROID_SERIAL=<serial>` for this.

Key data: minSdk 33 (Android 13), compileSdk and targetSdk 36. Debug builds are `testOnly`; a Device Owner set with
them can be removed again via adb. Release builds are not `testOnly`.

### Emulators

Always give the serial (`adb -s ...`, `ANDROID_SERIAL=...`) for a device command.

- AVD `oma35` (`emulator-5554`): has four made-up contacts (Anna Beispiel and Bernd Muster with a star, Hausarzt
  Praxis, Clara Test) and further launchers for comparison. For UI work. Never set a Device Owner and never change
  the default home app permanently.
- AVD `spike35` (`emulator-5556`): for everything with a Device Owner.
  Start: `nix develop -c emulator -avd spike35 -port 5556 -no-window -gpu host -no-snapshot-save -no-boot-anim`.
  Always remove the Device Owner at the end:
  `adb -s emulator-5556 shell dpm remove-active-admin dev.eldershell.app/.policy.AdminReceiver`
  (works only with the testOnly debug APK).
- Outgoing calls drop after about 100 ms in the emulator.
- Debug builds contain an adb hook (`DebugPolicyReceiver`) that triggers policy functions and writes to logcat (tag
  `ElderShellPolicy`, volume guard: `ElderShellGuard`). Release builds do not contain it.
  `-a old_app_policies_stage --es package <pkg>` does to `<pkg>` what an earlier version did (notifications
  denied, app hidden, recorded in its record file), as Device Owner; `-a old_app_policies_cleanup --es package
  <pkg>` runs the one-way clean-up and prints what is left of it. Every hook action runs on a background thread.
- Markers in the emulator: create a missed call with `adb -s emulator-5554 emu gsm call +4915500000001` followed by
  `adb -s emulator-5554 emu gsm cancel +4915500000001` (numbers of the made-up contacts). The emulator reports a US
  SIM, so only use numbers in the same format as in the contact. For the Signal marker, redirect the debug hook to
  the shell and post a test notification:
  `adb -s emulator-5554 shell am broadcast -n dev.eldershell.app/.policy.DebugPolicyReceiver -a marker_package --es package com.android.shell`,
  `adb -s emulator-5554 shell cmd notification post -t Test markertest Message`; back with `-a marker_package_reset`.

### Acceptance test on the emulator

`scripts/acceptance.sh` checks the Device Owner features on a throwaway emulator, meant to run before every update of
the real phone. Procedure:

```sh
nix develop -c ./gradlew assembleDebug
nix develop -c emulator -avd spike35 -port 5556 -no-window -gpu host -no-snapshot-save -no-boot-anim &
# wait until Android has finished booting:
nix develop -c adb -s emulator-5556 wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
nix develop -c adb -s emulator-5556 emu avd name   # continue only if the first line it prints is spike35
nix develop -c bash scripts/acceptance.sh --serial emulator-5556 --apk app/build/outputs/apk/debug/app-debug.apk
nix develop -c adb -s emulator-5556 emu kill   # afterwards
```

If `emu avd name` prints anything other than `spike35`, another emulator is on port 5556: stop here (do not run
the acceptance test or `emu kill` against it). `--serial emulator-5556` and the debug APK are also the defaults. Further options: `--update-apk <apk>` (a debug
APK with a higher versionCode, not testOnly; without it the script builds one) and `--keep` (the Device Owner is not
removed at the end); `scripts/acceptance.sh --help` describes them.

- The script only runs against an emulator (serial `emulator-*` and `ro.kernel.qemu`/`ro.boot.qemu` = 1), never
  against the AVD `oma35`, and aborts if the AVD name is readable neither through the emulator console nor through
  `ro.boot.qemu.avd_name`, if the APK is not testOnly (checked with `aapt2 dump badging` before the device is
  touched) or if a Device Owner other than the testOnly debug APK is already set. It first removes an existing
  testOnly Device Owner so that provisioning starts afresh, after the app's clean-up of the test package (a hidden
  app and a `POLICY_FIXED` denial outlive a removed owner).
- It never calls anyone and never dials; checks 11 and 11d only simulate incoming calls through the emulator
  console (11d also answers and ends them there).
- One line `PASS`/`FAIL`/`SKIP` with a reason per check, at the end a summary with the duration (the run includes
  two reboots, several waits of 40 s and, without `--update-apk`, a Gradle build of the N+1 APK). Exit code other
  than 0 if something failed. At the end (also after an error or Ctrl+C) it removes the Device Owner with
  `dpm remove-active-admin`, unless `--keep` is given.
- What is checked: check 1a installs the APK, makes it HOME, starts it and then makes the running app Device Owner
  with `scripts/provision.sh --owner-only` (no reinstall, no start); within 10 seconds, well before the guard's
  30-second tick, the same process (same PID) must have the eight restrictions in force, its permissions granted by
  policy and the volume guard running as a foreground service of type `systemExempted` (`dumpsys activity
  services`); the check fails if its precondition fails. Check 1b removes that owner and provisions normally with
  `scripts/provision.sh`. Then the eight settings restrictions, the fixed home screen,
  the "Force stop" block for the app itself (debug status), the self-granted permissions (including
  `READ_PHONE_STATE` and `READ_CALL_LOG`) and notification access; that no app is hidden and no notification is
  denied by policy (`com.android.chrome` and the formerly denied YouTube and Google Photos, `dumpsys package`), also
  after the reboot and the updates; check 7b stages with the debug hook `old_app_policies_stage` what an earlier
  version did to `com.android.chrome` (notifications denied, hidden, recorded) and checks that the clean-up
  (`old_app_policies_cleanup`) shows it again, resets the grant and deletes the records; check 12 stages the same
  right before the removal, which must undo it before it gives up the owner; a missing test package makes the part
  SKIP; HOME key; restrictions
  from outside (airplane mode and Wi-Fi via the shell without effect, `pm create-user` and `pm uninstall` refused);
  volume guard (volume 0, silent, "Do Not Disturb"; each command that changes the volume or DND must succeed, and the
  guard must log a correction of its own, `applied=[...]`); reboot; update via `adb install -r -t`; maintenance mode
  (start, end, expiry with a shortened duration via the debug hook; whether the maintenance alarm fired and how late
  is only stated in the line); reboot ends maintenance mode; crash-loop escape (`crash_on_start`; ending maintenance
  mode with `end_maintenance` leaves it on, `end_escape` ends it); missed call from
  a saved contact (a test contact is created and deleted again, no crash, the app stays in front); per-device
  settings through the debug hook `settings_set` (11b: a restriction set to "not managed" is lifted and not counted
  in the status, the missed-call markers off hand `READ_CALL_LOG` back, a new process after `install -r` keeps both,
  back to managed and markers on both are applied again, and an uninstall block added by a setting is lifted when
  the setting is reset); export and import of the settings (11c); home screen after a call (11d: with Settings in
  front, a simulated call is answered
  and ended through the console; ElderShell must come to the front with one `RETURNED_HOME` event; with the screen
  turned off during the call (`KEYCODE_SLEEP`) nothing may start while it is off, and waking it (`KEYCODE_WAKEUP`,
  lock screen "None", so Android sends `ACTION_USER_PRESENT`) must bring ElderShell with one `after_call_deferred` event; once more with the swipe lock screen
  turned on (`locksettings set-disabled false`, no credential): waking shows the lock screen and nothing starts,
  dismissing it brings ElderShell; the lock screen is turned off again right after, and in the cleanup if the run
  stops in between; with `return_home_after_call` set to false through the debug hook Settings must stay in front,
  also after a call with the screen off); device values (11e: the emulator's five settings and the two grants are saved before
  check 1a and put back by the cleanup once the Device Owner is gone, also after a failure or an interrupt; with the grants
  from `provision.sh` the four values are set (the font size managed at 115 % for the check), set again within a
  tick after `settings put` by hand (each put must succeed; the screen turned with `user_rotation` 1 as well; the
  font size separately, as
  its change recreates the home screen), left alone for 40 s in maintenance mode (admin row `PAUSED_MAINTENANCE`) and set
  again when it ends; with `WRITE_SECURE_SETTINGS` revoked and `WRITE_SETTINGS` denied every value is
  `PERMISSION_MISSING`, nothing is written for 40 s and nothing counts as a deviation; granted again, they are set
  again; back at "not managed", the font size is left alone for 40 s; the SOS gesture itself is never pressed); the
  self-update (12a, 12m, 12b) from `scripts/UpdateTestServer.java` on the
  host through `adb reverse` and the debug hook `update_now`: first N+1 signed with a throwaway key must be downloaded
  and refused (`verify_signer`) with nothing changed; then "Only over Wi-Fi" (12m): the update job's network
  requirement must follow `only_unmetered_network` (`dumpsys jobscheduler`), and with the emulator's Wi-Fi marked
  metered (`cmd netpolicy set metered-network <ssid> true`, in maintenance mode, as `no_config_wifi` keeps the
  override from being stored; the emulator's Wi-Fi is unmetered otherwise, and the earlier override is restored, also
  in the cleanup) `update_now` and `update_check` must be blocked with `no_unmetered_network` without a single
  request, while `update_now --ez metered true` checks, and a following `update_now` without it is blocked again;
  then the real N+1 (built by the script with
  `-Peldershell.versionCode=<N+1> -Peldershell.debugTestOnly=false`, or `--update-apk`) must install silently and
  come back with Device Owner, restrictions, HOME, volume guard and the events; the cleanup installs N again
  (`adb install -r -d -t`); the Telegram reports (12r) against `scripts/TelegramTestServer.java` on the host through
  `adb reverse` and the debug hooks of `DebugReportReceiver`, with made-up test credentials: with the switch off by
  default no report job exists; switched on, job 3703 follows "Only over Wi-Fi" (`dumpsys jobscheduler`: unmetered
  by default, any network with the setting off, unmetered again), and the first run, started by job 3704 itself
  (a manual run is only a diagnostic: the check fails even if it succeeds), sends the alive notice, exactly one report
  file if the debug hook `admin_status` shows a deviation other than `REPORT:` ones and none otherwise, no alert for
  an event logged before the switch-on, and leaves no one-shot job waiting; switched off, both jobs are
  gone; on again, a new important event leaves job 3704 pending for the coalescing wait (20 to 35 s, unmetered),
  the server counts no alert in the 25 s after the event, and then exactly one alert ("1 important event"), one message
  and one report file go out; a settings export written by the hook holds `telegram_auto_send=true` and neither
  credential; a 401 stops the reports (the run sends `SETUP_NEEDED`, a second run through the debug hook sends no
  request) until a test message goes through, which lifts the stop and brings the alive notice; a 429 with `retry_after`
  300 puts the next run at 300 s or more and job 3704 at 280 s or more; if the emulator's Wi-Fi can be marked metered
  (in maintenance mode, as in 12m; otherwise this step is skipped with a note) both jobs wait for an unmetered network,
  a run through the debug hook (job 3799) is held back without a request, a test message without the mobile data
  allowance is held back without a request, one with it goes out exactly once, and the next one without it is held back
  again; every request carried the test token and chat ID; neither appears in a dump of the event log or, searched only
  after a unique end mark written after the reset, in a logcat capture of all tags that ran from before the first
  credential operation and holds the credential save; `report_reset` reports every part done and leaves no job, no
  credentials, no test URL, the switch off and the runner state fields the script reads (sends, alerts, stop, back-off)
  empty. The cool-down, the daily cap, the coalescing of many events, the failure limit and the stall, redirect, 5xx and
  400 answers are left to the JVM tests; Device Owner removal via the debug hook `release`.
- Sources: restrictions from `dumpsys user` ("Effective restrictions"), home screen from
  `cmd package resolve-activity`, permissions from `dumpsys package` (`POLICY_FIXED`), volume guard from
  `dumpsys activity services`. The debug hook `status` serves as a cross-check and is the only source for the app's
  own uninstall block (there is no shell query for it). No shell query reliably shows whether the home screen is set
  by policy (persistent) or only as a normal default app; for that, the debug status and the result of the removal
  (`released=true failed=[]`) count.
- Not covered: HyperOS/MIUI (autostart, battery, its own quick settings), real telephony over the mobile network and
  real ringtone volume, the real Signal (the Signal marker is not checked), a release APK (only the testOnly debug
  APK can be removed again via adb), the removal through the UI with the PIN, factory reset and safe mode (the
  restrictions are only read as set, not tried out), and the real Telegram Bot API (only its local stand-in). 12r
  does not prove the 30 s coalescing exactly (it only samples the alert count), skips step h when the emulator's
  Wi-Fi cannot be marked metered, and checks only selected state fields after the reset.

### Raising the version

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

## Setup (provisioning)

`scripts/provision.sh` installs the app, sets it as Device Owner and starts it:

```sh
nix develop -c scripts/provision.sh [--dry-run] [--allow-test-only] [--no-device-owner] [--yes] <apk> [serial]
nix develop -c scripts/provision.sh --owner-only [--allow-owner-only-on-phone] [--allow-test-only] [--yes] <apk> [serial]
```

- Without a serial, `ANDROID_SERIAL` is used if set (the device must be attached). If neither is the case and more
  than one device is attached, the script aborts.
- An APK with a package name other than `dev.eldershell.app` is refused before the device is touched.
- The script reads `testOnly` and `debuggable` from the APK (`aapt2 dump badging`) and prints both. A debug build
  (testOnly or debuggable) is refused without `--allow-test-only`; Device Owners set with a testOnly APK stay
  removable via adb; for the real phone, use the signed release APK. An APK that is debuggable but not testOnly (a
  debug build with `-Peldershell.debugTestOnly=false`, like the N+1 APK of the acceptance test) is refused always,
  also with `--allow-test-only`: its Device Owner could never be removed via adb, and it carries the debug hooks and
  possibly the default PIN. The script refuses an unsigned APK (`apksigner` is needed; its output is shown).
- It checks that there are no accounts (`dumpsys account`) and only one user (`pm list users`). Otherwise Android
  refuses `set-device-owner`. The script reports this and removes nothing itself.
- If another Device Owner or a Profile Owner is already set, the script aborts before installing.
- For a non-testOnly APK (release), the script asks before setting the Device Owner: device, serial and package are
  shown, together with the note that this Device Owner cannot be removed via adb, and `YES` must be typed. `--yes`
  skips the question.
- The installation counts as done only if `adb install` exits with 0 and ends with `Success` (or with `Success`
  followed by the `Install command complete in ... ms` line of an incremental install). Otherwise the script
  stops with an `ERROR:` line and the output of `adb install`. If the package manager refused the APK (a complete
  `Failure [<code>...]` reply as adb's last line), nothing was changed on the device; the script names the cause in plain words for an APK signed with
  another key than the installed app (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) and for an APK older than the installed
  app (`INSTALL_FAILED_VERSION_DOWNGRADE`). Without such an answer (for example a lost connection) the result is unknown: the
  script says so and prints the command that shows the installed `versionCode`; check it before running again. If
  the app already was Device Owner, the recovery steps follow as below.
- If `set-device-owner` fails, the APK is already installed anyway; the script names `adb uninstall`. If after that
  (with the Device Owner set) the check or a later step fails, it says "Device Owner is already set": running the
  same command again finishes the setup (the app is then already Device Owner: no account check, no `YES`); as a
  fallback it prints the remaining `adb` commands (notification access, the two grants, the app start) and the
  manual steps.
- After that: installation, `dpm set-device-owner dev.eldershell.app/.policy.AdminReceiver`, check with
  `dpm list-owners`, notification access for the Signal marker
  (`cmd notification allow_listener dev.eldershell.app/dev.eldershell.app.markers.SignalNotificationListener`,
  checked with `settings get secure enabled_notification_listeners`, skipped if already granted; also with
  `--no-device-owner`; if it fails, the script only prints a warning and continues), the two grants for the device
  values (not with `--no-device-owner`, also with `--owner-only`): `pm grant dev.eldershell.app
  android.permission.WRITE_SECURE_SETTINGS` (checked in `dumpsys package` for `granted=true`) and `appops set
  dev.eldershell.app WRITE_SETTINGS allow` (checked with `appops get`); a refused grant only prints a warning with
  the command to run by hand and the hint that HyperOS needs "USB debugging (Security settings)", start the app,
  print notes on the manual steps. If the app is already Device Owner, it is only updated.
- The app enforces its policy as soon as it becomes Device Owner, also when it was already installed and running as
  the home screen: its device admin receiver (`AdminReceiver`, on `DEVICE_ADMIN_ENABLED` and `DEVICE_OWNER_CHANGED`)
  applies the restrictions and restarts the volume guard as `systemExempted`, and the broadcast is finished; the
  uninstall sweep follows on a background thread of its own. A running home page shows the granted
  permissions at once. Checked on the emulator (acceptance check 1a); not yet on the real phone.
- `--owner-only` only makes the already installed app Device Owner, without installing or starting it (for check
  1a of the acceptance test). It is refused on anything but an emulator (serial `emulator-*` and `ro.kernel.qemu` or
  `ro.boot.qemu` = 1) unless `--allow-owner-only-on-phone` is given. The flags of the installed app (`dumpsys
  package`, `pkgFlags`), not those of `<apk>`, decide: the same refusals as above, and the `YES` question unless the
  installed app is testOnly.
- `--dry-run` only prints the commands and does not talk to any device.
- `--no-device-owner` only installs and starts (fallback without restrictions) and names the manual steps: choose
  the home app, `adb shell cmd notification allow_dnd dev.eldershell.app`, grant permissions (contacts, phone and
  call log through the "Allow access" button; notifications in the system's app settings, as the button does not
  ask for them).
- The script never does a factory reset, removes no accounts and changes no settings other than the steps named.

### Xiaomi: manual steps (MOSTLY NOT TESTED)

This list is a guess from general knowledge about MIUI/HyperOS. On a Redmi Note 13 4G (HyperOS) the debug build was
made Device Owner via adb, and the adb install prompt below was seen; the steps of this list were not checked one by
one, and provisioning with the release build was not tried. Names and order of the menus may differ.

- [ ] Before the reset: sign out of the Mi account (this also turns off "Find device") and remove the Google and
  any other account. Otherwise the phone may ask for that account after the reset (Xiaomi's activation lock,
  Google's factory reset protection) before it can be set up again. From manufacturer documentation; not tested.
- [ ] Reset the phone to factory settings (by hand, the script never does that) and set it up without a Google
  account.
- [ ] Turn on developer options and enable USB debugging. On Xiaomi there is also "USB debugging (Security
  settings)"; without it, `dpm set-device-owner` may fail on a permission. According to reports, this switch
  requires an inserted SIM card and a signed-in Mi account.
- [ ] Also in the developer options: turn on "Install via USB" (also requires the Mi account, so do it before
  removing the account). Without this switch, Xiaomi reportedly refuses `adb install` with
  `INSTALL_FAILED_USER_RESTRICTED`. Tested on a Redmi Note 13 4G: every install over adb brings up an "Install via
  USB" prompt on the phone that must be tapped by hand; so at every installation (including `provision.sh`) watch
  the phone and confirm the prompt. Unattended installs over adb do not work there.
- [ ] Then remove the Mi account again, as well as all other accounts. Delete Second Space, "Dual Apps" and further
  users. With an account on the device, Android refuses `set-device-owner`.
- [ ] Optional, and only here, before the script: turn off "MIUI optimization" in the developer options (can affect
  provisioning and background services; reboot needed). According to reports, switching it resets app permissions
  and special app access; switched after the script, it could undo the notification access and the two grants, so
  run the script again then. Not tested.
- [ ] Make sure that only one phone app answers calls, otherwise Android asks "Complete action using" on every call.
- [ ] Run the script with the signed release APK (see above).
- [ ] Right after provisioning: look in `adb shell dumpsys device_policy` for user restrictions on ElderShell's
  admin besides the eight of the table under "Restrictions". The app tries once per process to clear such a
  restriction; one that stays is logged and blocks neither the enforcing nor "Remove Device Owner". Stock Android 15
  attaches none; HyperOS, One UI and Android 16 were not checked, so note what you find there.
- [ ] Switch off the notifications of unwanted apps by hand (Settings -> Notifications): the app does not do that.
- [ ] Allow autostart for the app.
- [ ] Set the app's battery setting to "No restrictions".
- [ ] Then set up the Google account, Signal and contacts; mark the most important contacts with a star. Whether
  adding an account later with a Device Owner causes problems was not checked.

## Getting out again

1. Open the admin area (hold the clock for 3 seconds, PIN), in the section "Device and restrictions" tap "Remove
   Device Owner", enter the PIN again and confirm. That lifts all restrictions, the fixed home screen and the
   uninstall blocks; afterwards the app can be uninstalled like any other. If a step fails, the app does not remove
   the Device Owner and names the step. If the check afterwards whether the Device Owner is gone cannot be read, the
   removal counts as not done (the app's own records stay; try again: if it was gone after all, the app says so). If
   only resetting the app's internal records fails after the Device Owner is gone, the result says so ("Reset
   internal status data"); the app forgets them at its next enforce without Device Owner (app start, home screen). The per-device settings stay (export them first if the phone is reset). The
   device values (Emergency SOS, power button, auto-rotate, font size) stay as the app set them: it does not know
   the earlier values; change them in the phone's settings if needed. Telegram reports go on without Device Owner:
   switch them off first, and remove the bot token and chat ID, if they should end (see "Reports over Telegram").
2. Only with testOnly debug builds, additionally possible:
   `adb shell dpm remove-active-admin dev.eldershell.app/.policy.AdminReceiver`.
3. If the app crashes repeatedly, the crash-loop escape takes effect on the third crash within 2 minutes (see
   above).

## Security

How to report a security problem privately is described in `SECURITY.md`.

## License

Copyright (C) 2026 kamidor

ElderShell is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
version (SPDX: `GPL-3.0-or-later`). The full text of version 3 is in `LICENSE`. It is distributed in the hope that
it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE. See the licence for details.
