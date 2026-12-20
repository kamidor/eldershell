# User guide

What ElderShell is and what the person who uses the phone sees: the home page, contacts and calling, the Apps
page and the markers for missed calls and new Signal messages.

A home screen (launcher) for an elderly person on a Xiaomi phone with Android 15. The package name
`dev.eldershell.app` is final: it cannot change once a phone is provisioned (Android updates an app and keeps its
Device Owner only under the same package name, so a new name would need a new provisioning of every phone). The
source code is in English. The UI is English by default and German when
the phone language is German (`app/src/main/res/values/strings.xml` is English, `values-de/strings.xml` German); the
app's name on the phone is "Home screen".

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
- If the app is Device Owner, it sets some restrictions (see [Restrictions](device-owner.md#restrictions-device-owner-only)) so that settings are not changed by accident, and a
  foreground service keeps the ringtone audible (volume guard).
- An admin area with a PIN for the person who looks after the phone.
- Optional reports via Telegram to a Telegram chat of the person who looks after the phone, off by default (see
  [Reports over Telegram](reports.md#reports-over-telegram)).

## What the app deliberately does not do

- No kiosk mode. There is no status bar lock and no lock task. The only goal is to make accidental changes unlikely.
  Whoever knows how can still reach the system settings.
- No restriction of `DISALLOW_ADJUST_VOLUME` (that would mute the phone) and no restriction of app installation.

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
