# ElderShell

A simple Android home screen for older adults, made to keep everyday phone use easy and accidental changes unlikely.

It shows starred contacts as large tiles and, by default, asks before calling.

It is also for the person who looks after the phone from far away: settings that are easy to change by accident
(airplane mode, Wi-Fi, language and others) stay as they were set, the ringtone stays loud enough, and the app can
update itself and, if wanted, report its status.

ElderShell is the phone's home screen and, optionally, its Device Owner, a special administrator role that makes
those restrictions possible. It is not a kiosk launcher: whoever knows how can still reach the system settings.

![Four screens of ElderShell: the home page with two contact tiles, the call confirmation, the Apps page and the configuration part of the admin area](docs/img/screens.png)

ElderShell is a personal project at an early stage. It is built for one phone model and has been tried on that
phone and on the Android 15 emulator (see [Status](#status)). To build it, see [Getting started](#getting-started).

> [!WARNING]
> **No warranty. Not for emergencies.** This software comes without any warranty (see "License"). Emergency calls
> go through the phone's own Phone app; ElderShell must not be relied on to make or allow them. For an emergency
> number the app only hands the number to the system's Phone app (dialer), where the call must be started by hand.
> Emergency numbers were never dialled in testing, and must not be dialled to test the app. Test every device
> yourself with ordinary incoming and outgoing calls before you give it to someone.

> [!WARNING]
> **Security and device administration.** ElderShell is made to prevent accidental changes to the phone's
> settings. It does not protect against intentional manipulation or unauthorised administrative access. The admin
> PIN is a convenience: in the project's releases the built-in PIN is public from version 0.2.3 on, so anyone
> with the unlocked phone can open the admin area, change settings and lift the restrictions.
>
> As Device Owner, ElderShell has extensive control over the phone. Software defects, failed updates or unexpected
> device behaviour may affect normal operation or make a factory reset necessary, with loss of data.
>
> Only install ElderShell on phones you own or are authorised to manage. Keep backups of important data and check
> the app's behaviour on the intended phone before you hand it over.

## Features

- **Contact tiles:** a clock and large tiles for the starred contacts; by default a tap first shows the number
  with "Call" and "Cancel".
- **Dial pad and contact list:** "Dial a number" and "All contacts".
- **Markers:** a missed call from a contact and new Signal messages are marked on the existing tiles and buttons;
  nothing moves or grows.
- **App button:** opens Signal, or another app chosen per phone in the admin area; that app is protected from
  uninstall, force stop and clear data.
- **Apps page:** camera, gallery and the apps the caretaker adds, in a fixed order.
- **Volume guard:** keeps the ringtone and notifications at a minimum volume and turns silent mode off.
- **Restrictions:** blocks settings that are easy to change by accident, such as airplane mode, Wi-Fi and factory
  reset (Device Owner only). A maintenance mode lifts them for 30 minutes.
- **Admin area behind a PIN:** hold the clock for 3 seconds. It shows the device status and the settings. The PIN
  guards against accidental changes only (see the notice above); the prompt can be switched off per phone.
- **Per-device settings:** one app for several phones; each phone's settings can be exported to a file and
  imported on another phone.
- **Automatic updates (Device Owner only):** installs signed updates from GitHub Releases at night, and does
  not install a version again that proved faulty. The phone then trusts whoever holds the app's signing key and
  publishes in its release repository.
- **Status reports over Telegram:** optional and off by default.
- **English and German:** the app follows the phone language.

## Design

- **Predictable:** new favourites and apps go to the end; nothing else changes place.
- **Unlikely, not impossible:** the aim is to prevent accidents, not to lock anyone out.
- **Off instead of broken:** a feature whose permission is missing stays off. If the app crashes three times within
  two minutes, the crash-loop escape lifts the restrictions and the fixed home screen so the phone stays usable.

## What it deliberately does not do

- No kiosk mode: there is no status bar lock and no lock task.
- No restriction of the volume buttons (that would mute the phone) and no restriction of app installation.
- No contact management: contacts are edited in the system's Contacts app.

## Status

- Built for a **Xiaomi Redmi Note 13 4G** (HyperOS, Android 15). On that phone the debug build runs as Device Owner
  and home screen, with the volume guard running and the restrictions applied. The return to the home screen after
  a call was tried by hand. The signed release build runs there as Device Owner too, and two self-updates from
  the real GitHub Releases installed by themselves (the first at night on the charger, 0.2.0 to 0.2.2). Export and
  import of the settings are not yet verified there.
- On the Android 15 emulator: setting the Device Owner, the restrictions, the volume guard, reboot, updates
  (including the self-update from a local test server), the removal of the Device Owner and the provisioning
  script. An acceptance script checks the Device Owner features there; there are also JVM unit tests and
  instrumented tests.
- The Telegram reports have not been tested against the real Bot API.
- A second model, a **Samsung Galaxy A17 5G**, is planned and not tested yet.

The full list is in [What is tested and what is not](docs/testing.md#what-is-tested-and-what-is-not) and
[Known gaps](docs/testing.md#known-gaps).

## Getting started

Requirements: x86-64 Linux with [Nix](https://nixos.org/) and flakes. The Nix shell provides the JDK, Gradle and the
Android SDK; there is no Android Studio setup. The phone needs Android 13 or newer; only Android 15 has been tried.

```sh
nix develop                              # shell with all build tools
nix develop -c ./gradlew assembleDebug   # debug APK: app/build/outputs/apk/debug/app-debug.apk
nix develop -c ./gradlew check           # unit tests, lint, ktlint and script checks
```

To set up a phone, follow [docs/setup-guide.md](docs/setup-guide.md). Device Owner setup starts with a factory
reset. For a phone you give to someone, use a release APK: your own build with your own signing key and admin PIN, or
the project's release from version 0.2.3 on, whose built-in admin PIN is public (section 2 of the guide).

## Documentation

| File | For | What it covers |
|---|---|---|
| [User guide](docs/user-guide.md) | interested visitors | what the app does and what the person using the phone sees |
| [Setup guide](docs/setup-guide.md) | caretakers setting up a phone | step by step from factory reset to a ready phone |
| [Administration](docs/administration.md) | caretakers | admin area, per-device settings, admin PIN, device values, event log |
| [Device Owner](docs/device-owner.md) | caretakers | restrictions, volume guard, crash-loop escape, maintenance mode, removal |
| [Updates and releases](docs/updates.md) | maintainers | self-update, release signing, publishing a release |
| [Reports over Telegram](docs/reports.md) | caretakers | optional status reports: setup, content, limits |
| [Development](docs/development.md) | developers | build commands, code checks, provisioning script, internal structure |
| [Testing](docs/testing.md) | developers | what is tested, emulators, acceptance test, known gaps |

## Contributing

Project rules, commands and the review process are in [CONTRIBUTING.md](CONTRIBUTING.md).

## Security

How to report a security problem privately is described in [SECURITY.md](SECURITY.md).

## License

Copyright (C) 2026 kamidor

ElderShell is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
version (SPDX: `GPL-3.0-or-later`). The full text of version 3 is in [LICENSE](LICENSE). It is distributed in the
hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
FITNESS FOR A PARTICULAR PURPOSE. See the licence for details.
