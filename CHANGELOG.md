# Changelog

Versions are listed newest first. The number in brackets is the version code, which the self-update compares.

## 0.4.1 (10) - 2026-12-22

- Checked on Android 17 (emulator). `scripts/provision.sh` stopped there before setting up a phone; it no longer does.
- New version of the UI library (Compose). The home screens look the same; rows in the admin area are slightly more
  compact.

## 0.4.0 (9) - 2026-12-22

- The app button and the Apps page open an app at its start screen (Signal: the chat list) instead of where it was
  left. During a call the app opens as it was left, so the call stays reachable.
- When the app on the home page has new messages from exactly one chat, its button opens that chat directly
  (needs notification access, as the marker does).

## 0.3.0 (8) - 2026-12-22

- ANRs and native crashes of the app are recorded in the event log and reported over Telegram. They do not count
  for the crash-loop escape.
- The Telegram alive notice comes daily instead of weekly.
- A generic installer error no longer marks a version as faulty after three tries; it gives the version up only after
  five such errors. "Update now" can try a given-up version again.
- The volume guard is started again when only an update or report job wakes the app.
- Admin area: a row of jump links under the device status, a short vibration when holding the clock opens it, and
  consistent German terms.

## 0.2.5 (7) - 2026-12-21

- The app button on the home page can open another app instead of Signal ("Configuration" > "App on the home page");
  the uninstall and force-stop blocks and the marker follow the chosen app. Signal stays the default.

## 0.2.4 (6) - 2026-12-21

- The admin PIN prompt can be switched off per phone ("Configuration" > "Ask for PIN"); it is on by default.
- "Remove Device Owner" moved to the end of the admin area, under "Danger zone".

## 0.2.3 (5) - 2026-12-21

- The update setting is called "Channel", with the values Stable and Beta.
- The project's release APKs can be used by everyone: from this version on their build PIN is public
  (`docs/administration.md`, "The project's releases").

## 0.2.2 (4) - 2026-12-20

- Automatic updates no longer need the charger: they install at night with at least 30 % battery.

## 0.2.1 (3) - 2026-12-20

- No change in the app. Published as a pre-release to test the self-update from 0.2.0.

## 0.2.0 (2) - 2026-12-20

First public version.

- Home screen with large contact tiles, a confirmation before calling, a dial pad and an apps page.
- Device Owner restrictions, maintenance mode and the crash-loop escape.
- Volume guard for ringtone, notifications and calls.
- Self-update from GitHub Releases with a trial period for each new version.
- Optional status reports over Telegram.
- Per-device settings with export and import.
