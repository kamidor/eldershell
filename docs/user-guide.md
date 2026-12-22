# User guide

What the person who uses the phone sees and does: the home page, calling, the markers for missed calls and new
Signal messages, and the Apps page.

ElderShell is a home screen (launcher) for an elderly person on a Xiaomi phone with Android 15. On the phone it is
called "Home screen". The UI is English by default and German when the phone language is German.

## The home page

A clock with the date below it, large tiles for the favourites (contacts with a star and a phone number), the
buttons "All contacts" and "Dial a number", and a fixed row with the Signal button and the "Apps" button. In the
admin area another app can take Signal's place on that button; the button keeps its size and place. New
favourites go to the end; nothing else changes place. Contacts stored on the SIM card are not shown, because network
operators put service and special numbers there.

**Battery hint.** When the battery is below the threshold and no charger is plugged in, "Please charge" replaces the
date below the clock, on an orange background. The threshold is a per-device setting from 10 to 50 % (default 20 %).
The hint goes away when the charger is plugged in or the charge is 3 points above the threshold. It cannot be
switched off.

**Contact photos.** Favourite tiles can show the contact photo as a round picture in place of the phone icon,
without changing size or place. This is off for now (`Config.kt`).

## Making a call

By default, tapping a contact first shows the number with "Call" and "Cancel"; this is a per-device setting.

- One number counts per contact: the one marked as default, otherwise the first mobile number, otherwise the first.
- The confirmation shows exactly the number that will be dialled, without spaces and other visual formatting.
- If the number contains anything else (a pause for an extension, `*` or `#` as in `*31#`, letters), the app does
  not call itself. It opens the Phone app with the number, and the person starts the call there. Emergency numbers
  are handled the same way.
- The confirmation disappears for good when the app goes to the background (incoming call, screen off).
- A second call within 1.5 seconds of one that went out (double tap, tremor) is ignored. Opening the Phone app is
  never held back.

## Markers: missed calls and new Signal messages

A marker only changes the look of an existing tile or button; nothing moves, grows or is added. Both markers look
the same: a strong orange border, a light orange background and dark brown text, never red. The text changes too, so
the marker does not depend on colour alone, and TalkBack reads it aloud. With a large system font the marker text
gets smaller instead of the element growing.

### Missed calls

- Only missed calls from a number of a shown contact count. Unknown, withheld and unsaved numbers are never shown;
  rejected and blocked calls do not count.
- Numbers without a country code are compared using the country of the SIM card: `0151…` and `+49151…` count as
  the same number when the SIM or the network is German (or the phone has no country information).
- The caller's favourite tile shows "Missed call" in place of the phone icon.
- For other contacts the button reads "All contacts · 1 missed" (it counts contacts, not calls). In the list, marked
  contacts come first, latest call first, with a line such as "Missed call, 14:10", "Missed call, yesterday 14:10"
  or "2 missed calls, 14:10" in place of the number. The rest stays alphabetical. The order of the tiles never
  changes.
- The marker ends when the call log has a newer outgoing or answered call with that contact, or 48 hours after the
  missed call. Opening the app or the list does not end it. The system notification about missed calls is unchanged.

The marker needs permission to read the call log. As Device Owner the app grants it to itself; otherwise it asks
for it with the other permissions on the "Allow access" button. Without it the feature is off. It is a restricted
permission: after an install via adb (including `scripts/provision.sh`) it is allowed; after an install any other
way, Android may refuse it without asking.

### Signal

While Signal shows at least one notification, the button reads "Signal · new" and is marked. Ongoing notifications
("Signal is running", an ongoing call) do not count. The marker ends when Signal removes the notifications (message
read) or they are swiped away. With another app on the button it reads "<name> · new" by the same rule, which is
tested with Signal only.

For this the app has a notification listener that only checks whether the app on the button has notifications (and,
when an app is opened, whether it shows an ongoing call and which conversations its messages belong to, see
[Opening apps](#opening-apps)); it neither reads nor stores their content. The app cannot give itself this access, not even as Device Owner. `scripts/provision.sh`
grants it; by hand it is under Settings > Apps > Special app access > Notification access (the admin area has
"Open notification access"). Without access the button looks as before, and Diagnostics in the admin area says so.

## The Apps page

The "Apps" button opens a page that first shows the fixed entries (camera, gallery), then the apps the caretaker
added under "Manage apps", in the order they were added. New entries go to the end, so existing buttons never move.
An added app that is no longer installed stays as a greyed-out button.

## Opening apps

The app button on the home page and the buttons on the Apps page open the app at its start screen (Signal: the chat
list), not at the screen where it was left. During a call, or while the app shows an ongoing call, the app is not started
afresh but opened as Android opens it by itself (usually as it was left), so a running call screen is not closed; the
same happens when the phone cannot tell whether a call is going on. A call is seen through the phone's call state and
its audio, which is in call mode during any call (also an internet call); the ongoing call of an app also through the
notification listener (see [Signal](#signal)). Without notification access only the phone's call state and audio count.

When the app on the home page's button has unread messages from exactly one conversation (for example one Signal
chat), the button opens that conversation directly, as a tap on its notification would. With messages from several
conversations, or none, it opens the start screen as above. Only message notifications count, not ongoing ones
("Signal is running") or calls. The Apps page never opens a conversation. Without notification access, or if the
conversation cannot be opened, the button opens the start screen.

## Behind the scenes

The person who looks after the phone has an [admin area](administration.md) behind a PIN. As Device Owner the app
sets [restrictions](device-owner.md#restrictions-device-owner-only) so that settings are not changed by accident, and
a volume guard keeps the ringtone audible. [Status reports over Telegram](reports.md#reports-over-telegram) to the
caretaker are optional and off by default.

## What the app deliberately does not do

- No kiosk mode: there is no status bar lock and no lock task. The goal is to make accidental changes unlikely;
  whoever knows how can still reach the system settings.
- No restriction of the volume buttons (that would mute the phone) and no restriction of app installation.

## Note on the package name

The package name `dev.eldershell.app` is final. Android keeps the Device Owner across an update only under the same
package name, so a new name would mean provisioning every phone again.
