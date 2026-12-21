# Security

ElderShell is an Android home screen for an elderly person's phone. Provisioned as Device Owner it also applies
restrictions to the phone, so a security problem can matter more than in an ordinary app. Reports are welcome.

## Reporting a problem

Please report a security problem privately, not in a public issue: use GitHub's private vulnerability reporting
("Report a vulnerability" on the repository's security page). Such a report is not public; the maintainer and
people invited to the report can see it.

Useful in a report: the version shown in the admin area under "Diagnostics" (or the commit), the phone model and
Android version, what you did and what happened, and whether the phone was provisioned as Device Owner. Leave out
admin PINs, Telegram bot tokens and chat IDs, phone numbers and other personal data. The app's event export holds
diagnostic details such as times, package names, settings changes and short crash traces; look through any
attachment, Android system logs above all, before you send it.

## What to expect

This is a personal project maintained in spare time. Reports are read as time permits; there is no guaranteed
reply, no response time and no bug bounty. A fix, if there is one, is published as a normal release. Phones with
self-update switched on can install it by themselves once the conditions described under "Updates" in `docs/updates.md`
are met.

## Supported versions

Only the latest release is maintained.

## Scope

Of particular interest:

- a way past the admin PIN;
- a way to lift or bypass the Device Owner restrictions without the PIN or adb;
- a self-update that accepts an APK it should refuse, for example one whose signing certificate differs from the
  installed app's;
- a leak of the Telegram bot token or chat ID;
- a way to make the app crash from outside it. On a Device Owner phone repeated crashes within a short time lift
  the restrictions on purpose (see "Crash-loop escape" in `docs/device-owner.md`).

Outside the scope: what the admin PIN, authorised adb access or the release signing key allow as intended, the
public build PIN of the project's releases (`docs/administration.md`, "The project's releases"), the documented
behaviour with "Ask for PIN" switched off, and the
limits `docs/` documents under "Known gaps" (`docs/testing.md`) and in the sections on each feature.
