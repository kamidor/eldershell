# Setting up a phone with ElderShell

A step-by-step guide for the person who looks after the phone. You need not be a developer, but should be comfortable
typing commands into a terminal. Background is in the [other docs files](../README.md#documentation).

How sure each step is:

- **Tested on a Redmi Note 13 4G with HyperOS**: done on that phone (Android 15), with a debug APK and an earlier
  version of the app (before the Apps page and the markers). A release APK (0.2.0) has been set up on that phone once;
  on the emulator, a release APK signed with a throwaway key went through steps 5 and 6, the update fallback of
  section 7 and the removal of section 8.
- **Tested on the emulator**: done on the Android 15 emulator, not on a real phone.
- **Not yet tested**: from the technical reference, from experience or from manufacturer documentation, never tried
  on a real phone. Expect differences.

Menus differ between phone models and software versions. Each menu path below is only a hint; the reliable way is
the search field at the top of the Settings app, with the search term given in quotes.

## 1. What ElderShell is

ElderShell replaces the home screen with a very simple one ([user guide](user-guide.md)). As the phone's *Device
Owner*, a special administrator role, it blocks settings that are easy to change by accident and keeps the ringtone
loud enough; it is not a kiosk. Behind the clock is a PIN-protected admin area for you. On the phone the app is
called "Home screen" ("Startbildschirm" in German).

**Before you start, understand this:**

- Some settings can no longer be changed until you turn on maintenance mode or remove the Device Owner again.
- Setting it up needs a **factory reset**: everything on the phone is erased.
- The notices from the README apply in full, in short:

> [!WARNING]
> **No warranty. Not for emergencies.** This software comes without any warranty (see "License" in
> [README.md](../README.md#license)). Emergency calls go through the phone's own Phone app; ElderShell must not be
> relied on to make or allow them. For an emergency number the app only hands the number to the system's Phone app
> (dialer), where the call must be started by hand. Emergency numbers were never dialled in testing, and must not be
> dialled to test the app. Test every device yourself with ordinary incoming and outgoing calls before you give it to
> someone. As Device Owner the app has far-reaching control over the phone: a defect or a failed update can make a
> factory reset necessary, so back up what matters first.

## 2. What you need

- **The phone**, with Android 13 or newer, its SIM card inserted, and the SIM PIN if the card has one.
- **A USB cable** that carries data, not only power.
- **A computer with x86_64 Linux and the Nix package manager** (with flakes enabled). The project's tools (`adb`, the
  build tools, the scripts) come from its Nix shell; macOS, Windows and ARM computers are not supported.
- **A copy of the ElderShell source code** (from its git repository). Run every command below from its top folder.
- **A signed release APK** (the app file) that updates itself: your own build (the next points), or the project's
  release (the last point).
  - Set your own signing key and admin PIN as described in [Release signing](updates.md#release-signing) and
    [Setting the admin PIN](administration.md#setting-the-admin-pin).
  - In the same `~/.gradle/gradle.properties`, set the **update repository**, the GitHub repository whose releases
    the phone installs, as `owner/name` (without `https://github.com/` and `.git`). It must be **public**. It is built
    into the APK; the phone looks for updates nowhere else. Each update is a GitHub release there with the APK
    attached as `eldershell-<versionCode>.apk` ("Publishing a release" in [Updates](updates.md#updates)).

    ```
    eldershell.updateRepository=<owner>/<name>
    ```

  - Run `nix develop -c ./gradlew assembleRelease`; the APK is `app/build/outputs/apk/release/app-release.apk`.
    Without the update repository the build stops with a message about `eldershell.updateRepository`.
  - **Do not use `-Peldershell.noUpdates=true`** for a phone you give away: that APK never looks for an update, so
    every later fix needs the computer, the cable and the phone in your hands.
  - **Keep the key safe: every later update must be signed with the same key.** Without it, the app can only be
    replaced by removing the Device Owner and provisioning again (section 9).
  - The debug APK (`app-debug.apk`) is for emulators only; the setup script refuses it unless `--allow-test-only`
    is given. Switching a phone from debug to release later means removing the Device Owner, uninstalling the app
    and provisioning again on a phone without accounts.
  - **The project's release instead of your own build:** from version 0.2.3 on, download `eldershell-<number>.apk`
    from the project's GitHub Releases. It is an early version; use it at your own risk
    ([what is tested](../README.md#status)). Two things come with it. The phone installs by itself what the
    project's maintainer publishes ([Updates](updates.md#updates); "Channel" > "Off" in the admin area stops that).
    And its built-in admin PIN is public
    ([The project's releases](administration.md#the-projects-releases)). For a secret PIN or your own updates,
    build the app yourself.
- **Time**: roughly half a day for the first phone, more if the Nix shell (several gigabytes) must first be
  downloaded or the phone needs system updates.

## 3. Before the factory reset

1. Back up photos, contacts, notes and the Signal messages (with Signal's own backup or transfer; they are lost
   otherwise).
2. Note the signed-in accounts (Google, Mi account, Samsung account) and make sure you know their passwords.
3. **Sign out of all accounts now, before the reset**, and on Xiaomi turn off "Find device" (search "Find device";
   signing out of the Mi account also does it). Remove the Google and Samsung accounts (search "accounts").
   Otherwise the phone asks for that account's password after the reset before it can be set up again. *Not yet
   tested on a real phone* (from manufacturer documentation).
4. Know the SIM PIN, the Wi-Fi name and password.
5. If ElderShell is already Device Owner on the phone, use "Export settings" (step 13), copy the file off the phone,
   then remove the Device Owner (section 8). The factory reset is blocked while ElderShell is Device Owner.

## 4. Setting up the phone

The steps are the same for every phone. Read the section for your phone first: [Xiaomi (HyperOS)](#5-xiaomi-hyperos)
or [Samsung (One UI)](#6-samsung-one-ui); they add steps at certain points.

### Step 1: Factory reset

In Settings, search for "reset" and choose the option that erases all data (often "Factory reset" or "Erase all
data"). Confirm. *You should see:* the welcome screen of the first-time setup. *If not:* if the option is missing or
greyed out, an old Device Owner may still block it (section 8).

### Step 2: First-time setup without any account

Choose the **language** and join the **Wi-Fi** now: after provisioning, both are locked (maintenance mode unlocks
them for 30 minutes). Skip every account: **do not sign in to Google**, skip "restore from backup" and the Samsung
account. On Xiaomi you need a Mi account for a while (section 5). Why: Android lets an app become Device Owner only
while the phone has no accounts and only one user.

*You should see:* the normal home screen, no Google account in Settings > Accounts. *If not:* remove the account
(search "accounts"), or reset again.

### Step 3: Developer options and USB debugging

1. In Settings, open "About phone" and tap "Build number" seven times (Xiaomi: "OS version"). Enter the screen lock
   if asked. *You should see:* "You are now a developer" or similar.
2. Search Settings for "developer options" (or look under System or Additional settings) and turn on **"USB
   debugging"**. Xiaomi needs two more switches (section 5).

### Step 4: Connect and authorise

1. In a terminal in the ElderShell folder, run `nix develop -c adb devices`. The first run of `nix develop`
   downloads a lot and can take a long time.
2. Connect the phone with the USB cable. If it asks what the connection is for, "File transfer" is fine.
3. On "Allow USB debugging?", tick "Always allow from this computer" and tap "Allow".
4. Run `nix develop -c adb devices` again.

*You should see:* one line with a serial and the word `device`. *If not:* `unauthorized`: plug in again and accept
the prompt. `no permissions`: your Linux user may not access the phone over USB (look up udev rules for Android for
your distribution). No line: try another cable or port, and check that USB debugging is still on.

### Step 5: Run the provisioning script

In the repository folder, with the release APK from section 2:

```sh
nix develop -c scripts/provision.sh app/build/outputs/apk/release/app-release.apk
```

Give another path if the APK is elsewhere (in quotes if it contains spaces). If more than one phone or emulator is
connected, add the serial from `adb devices` at the end. What the script checks: [Setup
(provisioning)](development.md#setup-provisioning). Lines starting with `+` show the commands it runs. You should see:

1. `APK: ... (dev.eldershell.app, testOnly: no, debuggable: no)` and `Device: <serial>, <maker and model>, Android ...`.
2. `No accounts, only one user: fine.`
3. A `WARNING` that this Device Owner can only be removed in the app's admin area, and `Type YES to continue:`. Type
   `YES` in capitals and press Enter.
4. `Installing ...` and `Success`. **Watch the phone**: some phones ask to confirm the installation (Xiaomi does).
5. `Setting Device Owner ...`, a line starting with `Success:`, `Checking Device Owner ...`, `Device Owner is set.`
6. `Allowing notification access (app button marker) ...` and `Notification access is allowed.`
7. `Granting the device-value permissions (WRITE_SECURE_SETTINGS, WRITE_SETTINGS) ...`, then
   `WRITE_SECURE_SETTINGS is granted.` and `WRITE_SETTINGS is allowed.`
8. `Starting the app ...`, then the block `Manual follow-up (cannot be automated):`.

*Success:* no line starting with `ERROR:`. ElderShell is the home screen, and the phone shows "This device belongs to
your organization" (on the Android 15 emulator at the bottom of the quick settings, after swiping down twice; other
phones may show it elsewhere).
*If not:* see section 9. Two warnings do not stop the setup: without notification access only the app button marker
and the direct opening of a single conversation are missing, and an app's ongoing call is seen only through the
phone's call state and audio (allow it later with "Open notification access" in the admin area); if `WRITE_SECURE_SETTINGS` or
`WRITE_SETTINGS` is not granted, the admin area shows those device values as "permission missing" and the app does
not set them (Xiaomi: turn on "USB debugging (Security settings)", section 5, and run the command the warning names).

### Step 6: Open the admin area

Hold your finger on the **clock** for 3 seconds, type the PIN set when the APK was built (the project's releases from
0.2.3 on: `82973515`, debug builds: `1234`) and tap "OK". *You should see:* the screen "Admin" with "Device status"
saying "Everything as configured", and under "Device and restrictions" the line "Device Owner" with "yes". *If
not:* the card names each deviation. After three wrong PINs the pad pauses for 30 seconds. Leaving the admin area
locks it again. Details:
[Home page and admin area](administration.md#home-page-and-admin-area).

### Step 7: Add the Google account

Open Settings from the admin area (Apps > "Open Settings"), search "accounts" and add the person's Google account.
*Not yet tested on a real phone;* ElderShell does not block accounts, so it is expected to work. *If not:* note the
exact message; there is no known fix yet ([What is tested](testing.md#what-is-tested-and-what-is-not)).

### Step 8: Install and set up Signal

Install Signal from the Play Store (admin area > Apps > "Open Play Store") and register it as usual. *Not yet tested
on a real phone.* Within about a minute ElderShell blocks uninstalling Signal; the admin area then shows "Uninstall
blocked: Signal" without a deviation. Allow Signal's notifications: the Signal button shows "Signal · new" only
while Signal shows a notification.

### Step 8a: Switch off the notifications of apps the person does not use

Advertising and reminders from preinstalled apps lead the person into apps they cannot find the way back from, and
ElderShell does not switch them off. In Settings (admin area > Apps > "Open Settings") > Notifications, switch off
every app the person does not need. Leave them on for the phone app, messages, Signal and ElderShell itself (its
"Volume guard running" notification keeps the guard alive).

### Step 9: Contacts and favourites

Contacts are kept in the Contacts app (admin area > Apps > "Open Contacts app") or in the Google account. A contact with
a **star** and a phone number becomes a large tile; all others are under "All contacts". Star them one at a time in the
order you want the tiles, returning to ElderShell after each: a newly starred contact goes to the end ([changing the
order later](administration.md#home-page-and-admin-area)). SIM card contacts are hidden (setting "Hide SIM contacts").

*You should see:* the tiles on the home screen. *If not:* check that the contact has a phone number and a star, and
that "Read contacts" is granted (admin area > Diagnostics).

### Step 10: Change the admin PIN (optional)

Admin area > Configuration > "Change PIN": the current PIN, then the new one (4 to 8 digits, not `1234` or `0000`)
twice. *You should see:* "PIN changed. The built-in PIN keeps working as a fallback PIN." The build PIN always stays
valid, so a changed PIN is never stronger than it ([Setting the admin PIN](administration.md#setting-the-admin-pin)).
Do not write the build PIN on or near the phone.

### Step 11: Check the per-device settings

Ranges and defaults: [Per-device settings](administration.md#per-device-settings). Changes apply at once; changes
that lower the protection ask first ("Please confirm"). Worth a look:

- Volume: minimum ringtone and notification volume (default 70 %), "Protect call volume", "Call volume when a call
  starts" and "Minimum call volume".
- Configuration: "App on the home page" (Signal by default), "Ask before calling", "Mark missed calls", "Mark the app
  button for new messages", "Photos on the contact tiles", "Hide SIM contacts", "Home screen after a call",
  "“Please charge” hint below".
- Device and restrictions: each restriction has a "managed" switch. Leave them on unless you have a reason.
- Device values ([details](administration.md#device-values)): the app keeps Emergency SOS (five presses of the power
  button) off, makes the power button end a call and keeps auto-rotate off. Emergency numbers stay dialable with SOS
  off. If you pick a "Font size the app keeps", the admin area closes: look at the home screen, then reopen it. In a
  release APK the Emergency SOS row shows "unknown · set to off by the app; this app version cannot read it back":
  that is expected. Check by looking only that the phone's own Emergency SOS switch (search "Emergency SOS") is off;
  **never press the power button five times to test it**.
- Updates: "Channel", the waiting time, the installation time and "Only over Wi-Fi" (default on). With it on,
  updates and Telegram reports use only networks Android does not count as metered. A mobile Wi-Fi router may count
  as Wi-Fi: mark such a network as "Metered" in Android's Wi-Fi settings (needs maintenance mode). Leave the setting
  on without a data flat rate: one update can be more than 30 MB. Details: [Updates](updates.md#updates).
  Then tap "Check for updates now" once. *You should see:* under "Last check" a time and "OK". If it says "failed"
  with `http_404`, `eldershell.updateRepository` does not name a public repository: better found now than when an
  update is needed.

### Step 11a: Telegram reports (optional)

The phone can send a daily sign of life, alerts and status reports to your own Telegram chat. It is off by default
and nothing needs it. **Telegram can read these messages** (the chat is not end-to-end encrypted). In the admin area
under "Reports": "Telegram bot" (bot token and chat ID), "Send test message", then "Send reports via Telegram".

- An autofill service or a third-party keyboard may see the bot token while you type it. If that matters, enter it
  on a phone without them.
- The chat ID is found with a web address that contains the bot token: open it on your own computer in a private
  window (or with `curl`), never on the phone.

Steps, content and limits: [Reports over Telegram](reports.md#reports-over-telegram).

### Step 12: Screen lock

Choose a screen lock the person can manage. No lock at all ("None") carries a small risk that a swipe lock avoids
([Home screen after a call](device-owner.md#home-screen-after-a-call)).

### Step 13: Export the settings as a backup

Admin area > Configuration > "Export settings". The file picker opens and the admin area closes; choose a place that
survives a reset of the phone (a cloud drive, or copy the file to the computer), then enter the PIN again if
asked. *You should see:* "Settings exported." The file holds only the per-device settings: no PIN, contacts,
extra apps, tile order, Telegram bot token or chat ID. "Import settings" reads it back on this or another phone
([Export and import](administration.md#export-and-import)).

### Step 14: Final checklist

Try each of these, as the person would. Calls are always placed and answered by hand.

- [ ] Open any app, press the Home button: ElderShell comes back. Do the same from Settings.
- [ ] Restart the phone: after unlocking (and the SIM PIN), ElderShell is the home screen, and the notification
      "Volume guard running" is there.
- [ ] Turn the ringtone volume all the way down and switch to silent or vibrate: within a few seconds it is back to
      normal at the minimum volume.
- [ ] Tap a favourite tile, confirm with "Call", talk, hang up: the call works, and afterwards the home page comes
      back by itself (setting "Home screen after a call").
- [ ] Call the phone from another phone: it rings audibly. Leave a starred contact's call unanswered: "Missed call".
- [ ] "Dial a number": type a number you know (for example your own mobile), "Call", then hang up.
- [ ] Try to turn on airplane mode and to turn Wi-Fi off in Settings: both are blocked.
- [ ] Admin area: "Device status" says "Everything as configured". Under Diagnostics > "Events", look for "Home
      screen shown after a call" after your test call, and for "Home screen after a call: not shown" (a problem).
- [ ] Send a Signal message to the phone: the button shows "Signal · new".
- [ ] Next morning the "Volume guard running" notification is still there and "Volume guard" shows "running".
- [ ] An incoming call never asks "Complete action using": only one phone app may handle calls.

## 5. Xiaomi (HyperOS)

Search terms are for English menus. Background:
[Xiaomi: manual steps](development.md#xiaomi-manual-steps-mostly-not-tested).

**At steps 2 and 3, before any other account is added:**

1. Sign in to a **Mi account** and keep the **SIM card** inserted; according to reports the security switch below
   needs both (not checked without them).
2. In the developer options, turn on **"USB debugging"**, **"USB debugging (Security settings)"** and **"Install via
   USB"**. *Tested on a Redmi Note 13 4G with HyperOS.* Without the security switch the phone refuses the Device
   Owner commands with a `SecurityException`.
3. Then **sign out of the Mi account** (search "Mi account") and remove any other account. Delete "Second space" and
   "Dual apps" if set up. *Tested:* after signing out, the phone accepted the Device Owner (with a debug APK).

**Before step 5 (not yet tested):** turning off "MIUI optimization" in the developer options is optional. If you do
it, do it now (the phone restarts) and never switch it again: according to reports, switching it resets app
permissions and special app access given in step 5. If it was switched after step 5, run the step 5 command again.

**At step 5:** every installation over USB shows a Xiaomi window with a countdown of about 10 seconds. Tap "Install"
in time; otherwise the installation fails with `INSTALL_FAILED_USER_RESTRICTED`. *Tested.*

**After step 5 (not yet tested):** so that the system does not stop the volume guard, allow autostart for "Home
screen" (search "Autostart") and set its battery setting to "No restrictions" (search "Battery saver").

**Do Not Disturb:** *tested:* the volume guard cannot lift "Do Not Disturb" on HyperOS, and HyperOS then blocks most
calls. Remove the "Do Not Disturb" tile from the quick settings (swipe down, edit the tiles).

**Home screen after a call (not yet tested on HyperOS):** if the event log shows "Home screen after a call: not
shown", allow "Display pop-up windows while running in the background" for "Home screen" in its app info.

Also *tested:* the home button, the airplane mode and Wi-Fi blocks and maintenance mode (as Device Owner), and the
volume guard, a call placed from a tile and hidden SIM contacts (before the Device Owner was set).

## 6. Samsung (One UI)

**Nothing here is tested: no Samsung phone has been set up with ElderShell yet.** The steps come from experience and
Samsung's documentation.

- **Before step 5:** remove the **Samsung account** too. Turn off **Auto Blocker** (search "Auto Blocker"): it
  blocks commands over the USB cable. If you turn it back on later, an update over USB (section 7) needs it off.
- **After step 5:** add "Home screen" to the **"Never sleeping apps"** (search "never sleeping" or "background usage
  limits"), so One UI does not stop the volume guard.
- **Side key:** make a long press open the power-off menu instead of Bixby (search "side key").
- **Edge panels:** turn them off (search "edge panels"); the handle at the screen edge is easily touched by accident.
- **SOS messages:** check the emergency SOS settings (search "Emergency SOS"). According to Samsung's support pages,
  the automatic emergency call after pressing the side key several times cannot be turned off on current versions.
  Do not trigger it to test.
- **Phone app:** the confirmation, the call volume protection and the return to the home screen after a call are
  untested with the Samsung Phone app; do the call checks of step 14 carefully.

## 7. Updates

A release APK with an update repository (section 2) updates itself. With the project's release there is nothing
to do. With your own build: publish a new release there, signed with the **same key** and with a higher version
code ([Raising the version](updates.md#raising-the-version), "Publishing a release" in
[Updates](updates.md#updates)). The phone installs it at night, by default only over Wi-Fi and after the waiting
time (step 11); "Update now" in the admin area installs it at once. *Tested on the Redmi twice* (by
itself), otherwise on the emulator, also against the real GitHub.

**Fallback with the computer** (for example if the phone cannot install a release, or for an APK built with
`-Peldershell.noUpdates=true`): for the project's release, download a newer APK of it that is not marked
"Pre-release"; for your own build, build the new APK as above (same key, higher version code, same
`eldershell.updateRepository`). Then connect the phone as in step 4 and run the step 5 command with the new APK.

*You should see:* `This app is already Device Owner: it is only updated and started.`, `Installing ...`, `Success`,
`Device Owner is set.`, usually `Notification access is already allowed.`, the permission lines as in step 5, and
the follow-up block. No
account check and no `YES` this time; accounts may stay. Settings, PIN and contacts are kept. On Xiaomi, confirm the
install window again. A final `Warning: Activity not started, intent has been delivered to currently running
top-most instance.` is harmless. Diagnostics > "App version" then shows the new version (for example "0.3.0 (code
3)"). *Tested on the emulator* (also with a release APK); *not yet tested* on a real phone, in particular whether
"Install via USB" on Xiaomi keeps working after the Mi account was removed.

*If the installation fails:* the script stops with a line starting with `ERROR:`; see section 9.

## 8. Maintenance

**Maintenance mode:** admin area > Device and restrictions > "Maintenance mode" lifts the settings restrictions for
30 minutes, for example to set up a new Wi-Fi; the fixed home screen and the volume guard stay. It ends after the
time, on a restart or with the switch ([Maintenance mode](device-owner.md#maintenance-mode)).

**Crash-loop escape:** after three crashes within two minutes the app lifts the settings restrictions and the fixed
home screen, so the phone stays usable. Open "Home screen" again; once the crashes have stopped (Diagnostics >
"Events"), tap **"Turn restrictions back on"** in the admin area. Tested on the emulator only
([Crash-loop escape](device-owner.md#crash-loop-escape)).

**Giving the phone back to normal:** admin area > Danger zone > **"Remove Device Owner"**, "Enter PIN
again" if asked, confirm with "Remove now". *You should see:* "Device Owner was removed." All restrictions, the
fixed home screen and the uninstall blocks are gone. The phone may ask which home app to use (on the emulator it
did not, and "Home screen" stayed); choose another in Settings (search "default apps", then "Home app"), or uninstall
"Home screen". What stays:

- The changed PIN and the per-device settings, as long as the app is installed.
- **Telegram reports go on without Device Owner.** To end them, switch off "Send reports via Telegram" and use
  "Telegram bot" > "Remove bot token and chat ID" before you remove the Device Owner, or uninstall the app.
- The device values (Emergency SOS, power button, auto-rotate, font size) stay as the app last set them and are no
  longer kept; change them in the phone's settings if needed.

Two other results are possible:

- "Not removed. These items could not be lifted or completed:" (or only "Not removed."): usually the Device Owner is
  still set, though some restrictions may already be lifted. Reopen the admin area and look at the "Device Owner"
  row before you try again.
- "Device Owner was removed, but the following did not succeed:" with "Reset internal status data": the removal went
  through; the app finishes the rest by itself later. Do not try to remove it again.

Turning the restrictions back on afterwards needs a new provisioning (section 4).
[Getting out again](device-owner.md#getting-out-again).

**With a release APK, the Device Owner can only be removed in the admin area, never with the computer.** Only a debug
APK can also be removed with the computer. *Not yet tested on a real phone:* the removal from the admin area (tested
on the emulator).

## 9. Troubleshooting

Messages from `scripts/provision.sh`, and what to do:

- `aapt2 not found`, `apksigner not found` or `adb not found`: run it inside the Nix shell,
  `nix develop -c scripts/provision.sh ...`.
- `Wrong APK: the package name is ...`: you picked another app's APK. Nothing was changed on the phone.
- `The APK is a debug build` or `The APK is debuggable but not testOnly`: use the signed release APK.
- `The signature check with apksigner failed`: the APK is unsigned or damaged; download the project's APK
  again, or for your own build set up [Release signing](updates.md#release-signing) and build again.
- `No device attached.`, `Device ... is not ready (state: unauthorized)`: check the cable, USB debugging and the
  "Allow USB debugging?" prompt (step 4).
- `More than one device attached.`: add the serial from `adb devices` at the end of the command.
  `Device ... is not attached`: the serial you typed is not connected.
- `Android ... is too old`: the app needs Android 13 or newer.
- `The device still has N account(s) set up` or `The device has N users`: remove all accounts (Google, Mi, Samsung)
  and Second space, Dual apps, the guest or other users, then run the script again.
- `Another Device Owner or a Profile Owner is already set`: something else manages the phone (for example a work
  profile). Remove it or factory reset.
- `'dpm list-owners' failed:` or `... is not readable:`, with `SecurityException`: Xiaomi: turn on "USB debugging
  (Security settings)" (section 5).
- `Device Owner could not be set`: read the output above it. Usual reasons: an account or user is left, or (Xiaomi)
  the security switch is off. The APK is already installed; fix the cause and run the script again.
- `WARNING: WRITE_SECURE_SETTINGS is not granted` or `WARNING: WRITE_SETTINGS is not allowed`: Xiaomi: turn on "USB
  debugging (Security settings)", then run the command printed below the warning. The rest of the setup is complete.
- `Cancelled (no confirmation)`: you did not type `YES` in capitals. Nothing was changed.
- `Installation refused by the phone`: the reason is in the adb output below it; nothing on the phone was changed.
  With `INSTALL_FAILED_USER_RESTRICTED` (Xiaomi): tap "Install" on the phone in time, and check "Install via USB".
- `The result of the installation is unknown`: adb could not confirm it (for example a broken USB connection); the
  APK may or may not be installed. Connect again (step 4), check the version with the command the script prints (or
  Diagnostics > "App version"), then run the same command again.
- `Installation refused: the APK is signed with a different key than the app already on the phone`
  (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`): build again with the original key. **There is no other way:** without that
  key the app can only be replaced by removing the Device Owner, uninstalling the app and provisioning again, which
  needs a phone without accounts (step 2). Nothing on the phone was changed.
- `Installation refused: the APK is older (lower version code) than the app already on the phone`
  (`INSTALL_FAILED_VERSION_DOWNGRADE`): use the newest APK ([Raising the version](updates.md#raising-the-version)).
  Nothing on the phone was changed.
- `Device Owner is already set; the device is only partly set up`: a later step failed. Fix the cause (for example
  plug the cable in again) and run the same command again; it finishes the remaining steps (no account check, no
  `YES`; on Xiaomi confirm the install window). Only if that is not possible, run the `adb` commands the script
  prints, then check the admin area.

On the phone:

- **"No Device Owner: the restrictions are not enforced."** in the admin area: provisioning did not finish. Run the
  script again; that needs a phone without accounts and extra users (step 2).
- **"Allow access" button on the home page:** a permission is missing; check Diagnostics in the admin area.
- **Mobile data can still be switched in the quick settings:** a known gap, see [Known gaps](testing.md#known-gaps).
- **Forgotten changed PIN:** the build PIN still works
  ([Setting the admin PIN](administration.md#setting-the-admin-pin)).
