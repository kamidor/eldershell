# Setting up a phone with ElderShell

A step-by-step guide for the person who looks after the phone. You do not need to be a developer, but you should be
comfortable installing software on a computer and typing commands into a terminal. The technical reference is in the
other files of this folder (listed in [README.md](../README.md#documentation)); this guide links to it instead of
repeating it.

How sure each step is:

- **Tested on a Redmi Note 13 4G with HyperOS**: done on that phone (Android 15), with a debug APK and an earlier
  version of the app (before the Apps page and the markers). A release APK has not been set up on a real phone yet;
  on the emulator, a release APK signed with a throwaway key went through steps 5 and 6, the update fallback of
  section 7 and the removal of section 8.
- **Tested on the emulator**: done on the Android 15 emulator, not on a real phone.
- **Not yet tested**: from the technical reference, from experience or from manufacturer documentation, never tried on a
  real phone. Expect differences.

Menus differ between phone models and software versions. Each menu path below is only a hint; the reliable way is
the search field at the top of the Settings app, with the search term given in quotes.

## 1. What ElderShell is

ElderShell replaces the home screen of an Android phone with a very simple one: a clock, large tiles for favourite
contacts, "All contacts", "Dial a number", a Signal button and an "Apps" button. It is set up as the phone's
*Device Owner*, a special administrator role that lets it block settings that are easy to change by
accident (airplane mode, Wi-Fi, language, factory reset and others) and keep the ringtone loud enough. It is not a
kiosk: it makes accidental changes unlikely, and whoever knows how can still reach the system settings. Behind the
clock is a PIN-protected admin area for you. On the phone the app is called "Home screen" ("Startbildschirm" in German).

**Before you start, understand this:**

- ElderShell changes how the phone works. Some settings can no longer be changed until you turn on maintenance mode
  or remove the Device Owner again.
- Setting it up needs a **factory reset**: everything on the phone is erased.
- The notice from the README applies in full:

> **No warranty. Not for emergencies.** This software comes without any warranty (see "License" in
> [README.md](../README.md#license)). Emergency calls go through the phone's own Phone app; ElderShell must not be
> relied on to make or allow them. For an emergency number the app only hands the number to the system's Phone app
> (dialer), where the call must be started by hand. Emergency numbers were never dialled in testing, and must not be
> dialled to test the app. Test every device yourself with ordinary incoming and outgoing calls before you give it to
> someone.

## 2. What you need

- **The phone**, with Android 13 or newer (the setup script refuses older versions), its SIM card inserted, and the
  SIM PIN if the card has one.
- **A USB cable** that carries data, not only power.
- **A computer with x86_64 Linux and the Nix package manager** (with flakes enabled). This is the only supported
  way: the project's tools (`adb`, the build tools, the scripts) come from its Nix shell, which is defined only for
  x86_64 Linux. macOS, Windows and ARM computers are not supported and have not been tried. The scripts are bash and
  could in principle run elsewhere with `adb`, `aapt2` and `apksigner` installed by hand; that is not tested.
- **A copy of the ElderShell source code** on that computer (from its git repository). Run every command below from
  the top folder of that copy.
- **The APK** (the app file) for the phone. For a phone you give to someone, use a **signed release APK** that
  updates itself:
  - Building it needs your own signing key and your admin PIN, set as described in the sections
    [Release signing](updates.md#release-signing) and [Setting the admin PIN](administration.md#setting-the-admin-pin).
  - It also needs the **update repository**: the GitHub repository whose releases the phone installs by itself
    ([Updates](updates.md#updates)). Add it to the same `~/.gradle/gradle.properties` as the signing
    settings, as `owner/name` the way GitHub shows it, without `https://github.com/` and without `.git`:

    ```
    eldershell.updateRepository=<owner>/<name>
    ```

    The repository must be **public** (private ones are not supported), and every update is published there as a GitHub
    release with the APK attached as `eldershell-<versionCode>.apk`, as "Publishing a release" in
    [updates.md](updates.md#updates) describes. The repository is built into the APK; the phone looks for updates
    nowhere else.
  - Then run `nix develop -c ./gradlew assembleRelease`; the signed APK is
    `app/build/outputs/apk/release/app-release.apk`. Without the update repository the build stops with a message
    about `eldershell.updateRepository`: set it, as above.
  - **Do not use `-Peldershell.noUpdates=true`** for a phone you give away. It builds an APK without updates, on
    purpose: the phone it reaches never looks for an update again, so every later fix needs the computer, the cable
    and the phone in your hands.
  - Keep the key safe: every later update must be signed with the same key.
  - The debug APK (`app-debug.apk`) is for trying things out on an emulator only; the setup script refuses it unless
    `--allow-test-only` is given. A Device Owner set with it can be removed with the computer. Switching the phone
    from debug to release later means removing the Device Owner, uninstalling the app and provisioning again on a
    phone without accounts.
  - Downloadable release APKs are not available yet.
- **Time**: a rough estimate is half a day for the first phone, more if the computer first has to download the Nix
  shell (several gigabytes) or the phone needs system updates.

## 3. Before the factory reset

1. Back up what the phone holds: photos, contacts, notes, and the Signal messages (with Signal's own backup or
   transfer; they are lost otherwise). Everything on the phone is erased.
2. Write down the accounts that are signed in (Google, Mi account, Samsung account) and make sure you know their
   passwords. You add the Google account back later.
3. **Sign out of all accounts now, before the reset**, and on Xiaomi turn off "Find device" (search "Find device";
   signing out of the Mi account also turns it off and asks for its password). Remove the Google account and the
   Samsung account in Settings (search "accounts"). Why: if an account is still on the phone when it is reset, the
   phone asks for that account's password before it can be set up again (Google's factory reset protection,
   Xiaomi's activation lock, Samsung's reactivation lock). *Not yet tested on a real phone* (from manufacturer
   documentation).
4. Know the SIM PIN, the Wi-Fi name and password.
5. If ElderShell is already on the phone as Device Owner, open the admin area, use "Export settings" (see step 13)
   and copy the file off the phone, then remove the Device Owner (section 8). The factory reset itself is blocked
   while ElderShell is Device Owner.

## 4. Setting up the phone

The steps are the same for every phone. Read the section for your phone first: [Xiaomi (HyperOS)](#5-xiaomi-hyperos)
or [Samsung (One UI)](#6-samsung-one-ui); they add steps at certain points.

### Step 1: Factory reset

In Settings, search for "reset" and choose the option that erases all data (often "Factory reset" or "Erase all
data"). Confirm.

*You should see:* the phone restarts into the welcome screen of the first-time setup.
*If not:* if the option is missing or greyed out, an old Device Owner may still block it (section 8).

### Step 2: First-time setup without any account

Go through the setup. Choose the **language** now and join the **Wi-Fi** now: after provisioning, both settings are
locked (maintenance mode unlocks them for 30 minutes). Skip every account: **do not sign in to Google**, skip
"restore from backup", and skip the Samsung account. On Xiaomi you need a Mi account for a while (section 5).

Why: Android lets an app become Device Owner only while the phone has no accounts and only one user. You add the
Google account after provisioning.

*You should see:* the normal home screen of the phone, no Google account in Settings > Accounts.
*If not:* if you signed in by mistake, remove the account in Settings (search "accounts"), or reset again.

### Step 3: Developer options and USB debugging

1. In Settings, open "About phone" and tap "Build number" seven times (Xiaomi: "OS version"). Enter the screen lock
   if asked. *You should see:* "You are now a developer" or similar.
2. Search Settings for "developer options", open them and turn on **"USB debugging"**. Xiaomi needs two more
   switches (section 5).

*If not:* if the search finds nothing, look under Settings > System or Additional settings.

### Step 4: Connect and authorise

1. On the computer, open a terminal in the ElderShell folder and run `nix develop -c adb devices`. The first run of
   `nix develop` downloads a lot and can take a long time.
2. Connect the phone with the USB cable. If the phone asks what the USB connection is for, "File transfer" is a safe
   choice.
3. The phone asks "Allow USB debugging?" with a key fingerprint. Tick "Always allow from this computer" and tap
   "Allow".
4. Run `nix develop -c adb devices` again.

*You should see:* one line with a serial and the word `device`.
*If not:* `unauthorized`: unplug, plug in again and accept the prompt on the phone. `no permissions`: your Linux
user may not access the phone over USB; how to allow that depends on your Linux distribution (udev rules for
Android devices). No line at all: try another cable or port, and check that USB debugging is still on.

### Step 5: Run the provisioning script

Run it in the repository folder, with the release APK from section 2:

```sh
nix develop -c scripts/provision.sh app/build/outputs/apk/release/app-release.apk
```

If the APK is somewhere else, give its path instead, in quotes if it contains spaces, for example
`nix develop -c scripts/provision.sh "/home/me/ElderShell APKs/app-release.apk"`. If more than one phone or emulator is connected, add the serial
from `adb devices` at the end. What the script does
and refuses is described in [Setup (provisioning)](development.md#setup-provisioning). Lines starting with `+` show the
commands it runs. In order, you should see:

1. `APK: ... (dev.eldershell.app, testOnly: no, debuggable: no)` and then
   `Device: <serial>, <maker and model>, Android ...`.
2. `No accounts, only one user: fine.`
3. A `WARNING` that this Device Owner can only be removed in the app's admin area, with device and package, and
   `Type YES to continue:`. Type `YES` in capitals and press Enter.
4. `Installing ...` and `Success`. **Watch the phone**: some phones ask to confirm the installation (Xiaomi does).
5. `Setting Device Owner ...`, a line starting with `Success:`, `Checking Device Owner ...`, `Device Owner is set.`
6. `Allowing notification access (Signal marker) ...` and `Notification access is allowed.`
7. `Granting the device-value permissions (WRITE_SECURE_SETTINGS, WRITE_SETTINGS) ...`, then
   `WRITE_SECURE_SETTINGS is granted.` and `WRITE_SETTINGS is allowed.`
8. `Starting the app ...`, then the block `Manual follow-up (cannot be automated):`.

*Success:* the script ends with the follow-up block and shows no line starting with `ERROR:`. On the phone,
ElderShell is the home screen, and the phone shows "This device belongs to your organization" (always shown with a
Device Owner; on the Android 15 emulator it is at the bottom of the quick settings, after swiping down from the top
twice, not among the notifications; other phones may show it elsewhere).
*If not:* see section 9. A `WARNING` about notification access does not stop the setup; only the Signal marker is
missing then, and you can allow it later with "Open notification access" in the admin area. A `WARNING` that
`WRITE_SECURE_SETTINGS` or `WRITE_SETTINGS` is not granted does not stop it either: the admin area then shows those
device values as "permission missing" and the app does not set them. On Xiaomi, turn on "USB debugging (Security
settings)" (section 5) and run the command the warning names.

### Step 6: Open the admin area

Hold your finger on the **clock** for 3 seconds, then type the PIN and tap "OK". The PIN is the one set when the APK
was built (debug builds: `1234`). The screen "Admin" opens; at the top, the card "Device status".

*You should see:* "Device status" with "Everything as configured", and under "Device and restrictions" the line
"Device Owner" with "yes". *If not:* the card names each deviation; a missing permission or notification access shows
up there. After three wrong PINs the pad pauses for 30 seconds.

Leaving the admin area locks it again. Details: [Home page and admin area](administration.md#home-page-and-admin-area).

### Step 7: Add the Google account

The Wi-Fi joined in step 2 still works. Open Settings from the admin area (Apps > "Open Settings"), search
"accounts" and add the person's Google account.

*Not yet tested on a real phone:* adding a Google account after the Device Owner is set. ElderShell does not block
accounts, so it is expected to work. *If not:* note the exact message; there is no known fix yet (see
[What is tested and what is not](testing.md#what-is-tested-and-what-is-not)).

### Step 8: Install and set up Signal

Install Signal from the Play Store (admin area > Apps > "Open Play Store") and register it as usual. *Not yet tested
on a real phone.* Within about a minute ElderShell blocks uninstalling Signal; in the admin area, "Uninstall blocked:
Signal" should then appear without a deviation. If Signal asks for notification permission, allow it: the Signal
button on the home page shows "Signal · new" only while Signal shows a notification.

### Step 8a: Switch off the notifications of apps the person does not use

Many preinstalled apps show advertising, recommendations or reminders. For someone who uses the phone only for calls
and messages these are confusing: a tap on one opens an app the person cannot find the way back from alone, and a
full notification bar hides the ones that matter. ElderShell does not switch any other app's notifications off, so do
it once by hand: open Settings from the admin area (Apps > "Open Settings"), go to Notifications and its list of
apps, and switch off every app the person does not need. Leave them on for the phone app, messages, Signal and
ElderShell itself (its "Volume guard running" notification keeps the guard alive).

### Step 9: Contacts and favourites

Contacts are kept in the phone's Contacts app (admin area > Apps > "Open Contacts app") or in the Google account. A
contact with a **star** and a phone number becomes a large tile on the home page; all others are under "All contacts".
Star them in the order you want the tiles: a newly starred contact always goes to the end. Changing the order later is
described in [Home page and admin area](administration.md#home-page-and-admin-area). Contacts stored on the SIM card are
hidden (setting "Hide SIM contacts").

*You should see:* the tiles after returning to the home screen. *If not:* check that the contact has a phone number
and a star, and that "Read contacts" is granted (admin area > Diagnostics).

### Step 10: Change the admin PIN (optional)

Admin area > Configuration > "Change PIN": the current PIN, then the new one (4 to 8 digits, not `1234` or `0000`)
twice. *You should see:* "PIN changed. The built-in PIN keeps working as a fallback PIN." The build PIN always stays
valid, so a changed PIN is never stronger than it; see [Setting the admin PIN](administration.md#setting-the-admin-pin).
Do not write the build PIN on or near the phone.

### Step 11: Check the per-device settings

These are set per phone in the admin area; the table with ranges and defaults is in
[Per-device settings](administration.md#per-device-settings). Worth a look:

- Volume: minimum ringtone and notification volume (default 70 %), "Protect call volume", "Call volume when a call
  starts" and "Minimum call volume".
- Configuration: "Ask before calling", "Mark missed calls", "Mark the Signal button for new messages", "Photos on the
  contact tiles", "Hide SIM contacts", "Home screen after a call", "“Please charge” hint below".
- Device and restrictions: each restriction has a "managed" switch. Leave them on unless you have a reason.
- Device values: the app keeps Emergency SOS (five presses of the power button) off, makes the power button end a
  call and keeps auto-rotate off ("Keep this value", default on); each row shows the wanted and the actual value.
  "Font size the app keeps" is "not managed" by default; if you pick a size (100, 115 or 130 %), the admin area
  closes (the screens are redrawn): look at the home screen, then open the admin area again. Emergency numbers stay
  dialable with SOS off. In a release APK the Emergency SOS row shows "unknown · set to off by the app; this app
  version cannot read it back": that is expected, and "Device status" still says "Everything as configured". Check
  on the phone, by looking only, that its own Emergency SOS switch (search "Emergency SOS") now shows off; never press the power button five times to test it.
  Details: [Device values](administration.md#device-values).
- Updates (only in a build with an update repository): "Which versions", the waiting time, the installation time and
  "Only over Wi-Fi" (default on; in a build without an update repository it is in the "Reports" section instead, and
  it is on the screen only once). With it on, the app looks for and downloads updates, and sends the reports via
  Telegram (step 11a), only over a network Android does not count as metered (in practice Wi-Fi; mobile data is
  normally metered). The app relies on Android here: Android
  usually marks another phone's hotspot as metered by itself, but a mobile Wi-Fi router, or a hotspot Android does
  not recognise, counts as Wi-Fi. If the phone uses such a network, mark it as metered in Android's Wi-Fi settings
  (the network's details, "Metered"); with ElderShell as Device Owner that needs maintenance mode. Leave the setting
  on if the person has no data flat rate: one update can be more than 30 MB. Switching it off asks first (the question
  names updates and reports via Telegram). "Check for
  updates now" and "Update now" on a metered network ask before they use it for that one check or update; the
  Updates section says why updates wait (mobile data, a Wi-Fi marked as metered, or no network).

Changes apply at once. Changes that lower the protection ask first ("Please confirm").

### Step 11a: Telegram reports (optional)

If you want the phone's status and event log in your own Telegram chat (a short sign of life about once a
week, an alert soon after important events, the detailed report after an alert, when the deviations in
"Device status" change, or with a sign of life when the status or the event log could not be read), set it up in the admin
area under "Reports": "Telegram bot" (bot token and chat ID),
"Send test message", then "Send reports via Telegram". It is off by default and nothing needs it. Telegram can read
these messages (the Telegram chat is not end-to-end encrypted). For the dialog for the bot token and chat ID, Android is
asked to block screenshots and screen sharing, and the admin area does not appear in the recent apps; the app marks the
dialog as not meant for autofill and asks the keyboard not to learn from it, but an autofill service or keyboard may
still see what is typed. If that matters, enter the token on a phone without a third-party autofill service or keyboard.
The chat ID is found with a web address that contains the bot token: open it on your own computer in a private window
(or with `curl`), never on the phone.
The reports follow "Only over Wi-Fi" like the updates. The steps, what is sent and what the status row means are in
[Reports over Telegram](reports.md#reports-over-telegram).

### Step 12: Screen lock

Choose the screen lock the person can manage. The technical reference notes a small risk with no lock screen at all
("None") that a swipe lock avoids; see [Home screen after a call](device-owner.md#home-screen-after-a-call).

### Step 13: Export the settings as a backup

Admin area > Configuration > "Export settings". The file picker opens and the admin area closes; choose a place that
survives a reset of the phone (a cloud drive, or copy the file to the computer afterwards). After choosing, enter the
PIN again. *You should see:* "Settings exported." The file holds only the per-device settings: no PIN, no contacts, no
list of extra apps, no tile order, no Telegram bot token or chat ID (only whether the reports are switched on; on
another phone they must be entered again, step 11a). "Import settings" reads it back on this or another phone. Details:
[Export and import](administration.md#export-and-import).

### Step 14: Final checklist

Try each of these, as the person would. Calls are always placed and answered by hand.

- [ ] Open any app, press the Home button: ElderShell comes back. Do the same from Settings.
- [ ] Restart the phone: after unlocking (and the SIM PIN), ElderShell is the home screen, and the notification
      "Volume guard running" is there.
- [ ] Turn the ringtone volume all the way down and switch to silent or vibrate: within a few seconds it is back to
      normal at the minimum volume.
- [ ] Tap a favourite tile, confirm with "Call", talk, hang up: the call works, and afterwards the home page comes
      back by itself (setting "Home screen after a call").
- [ ] Call the phone from another phone: it rings audibly. Let one call from a starred contact go unanswered:
      its tile shows "Missed call".
- [ ] "Dial a number": type a number you know (for example your own mobile),
      "Call", then hang up.
- [ ] Try to turn on airplane mode and to turn Wi-Fi off in Settings: both are blocked.
- [ ] Admin area: "Device status" says "Everything as configured". Under Diagnostics > "Events", look for "Home
      screen shown after a call" after your test call, and for "Home screen after a call: not shown" (a problem).
- [ ] Send a Signal message to the phone: the button shows "Signal · new".
- [ ] Leave the phone overnight; next morning the "Volume guard running" notification is still there, and the
      admin area shows "Volume guard" as "running" (section Volume).
- [ ] An incoming call never asks "Complete action using": only one phone app may handle calls.

## 5. Xiaomi (HyperOS)

Search terms are for English menus; other languages use their own words.

**At steps 2 and 3, before any other account is added:**

1. Sign in to a **Mi account** and keep the **SIM card** inserted. The Xiaomi steps in
   [development.md](development.md#xiaomi-manual-steps-mostly-not-tested) say the switch below needs both (from reports;
   on the tested phone both were present, so not checked without them).
2. In the developer options, turn on **"USB debugging"**, **"USB debugging (Security settings)"** and **"Install via
   USB"**. *Tested on a Redmi Note 13 4G with HyperOS.* Without the security switch the phone refuses the Device
   Owner commands with a `SecurityException` (seen with adb by hand; the script stops at its `dpm list-owners`
   check).
3. Then **sign out of the Mi account** (search "Mi account") and remove any other account. Delete "Second space" and
   "Dual apps" if set up. *Tested:* after signing out, the phone accepted the Device Owner (with a debug APK; a
   release APK was not yet provisioned on it).

**Before step 5 (not yet tested):** the Xiaomi steps in
[development.md](development.md#xiaomi-manual-steps-mostly-not-tested) list turning off "MIUI optimization" in the
developer options as optional; whether it matters was not tested. If you turn it off, do it now, before step 5 (the
phone restarts), and do not switch it again afterwards: according to reports, switching it resets app permissions and
special app access, which would undo the notification access and the two device-value permissions that step 5 gives. If
it was switched after step 5 anyway, run the step 5 command again.

**At step 5:** every installation over USB shows a Xiaomi window on the phone with a countdown of about 10 seconds.
Tap "Install" within that time; otherwise the installation fails with `INSTALL_FAILED_USER_RESTRICTED`. *Tested.*

**After step 5 (not yet tested):** the system may stop the volume guard to save battery. In the app settings of "Home
screen" (search "Autostart"), allow autostart, and set its battery setting to "No restrictions" (search "Battery
saver" or open the app's info page).

**Do Not Disturb:** *tested:* the volume guard cannot lift "Do Not Disturb" on HyperOS, and HyperOS then blocks most
calls. Remove the "Do Not Disturb" tile from the quick settings (swipe down, edit the tiles).

**Home screen after a call (not yet tested on HyperOS):** HyperOS has its own permission "Display pop-up windows while
running in the background", which may stop the home page from coming back after a call. If the event log shows "Home
screen after a call: not shown", allow that permission for "Home screen" in its app info.

Also *tested:* the home button, the airplane mode and Wi-Fi blocks and maintenance mode (as Device Owner), and the
volume guard, a call placed from a tile and hidden SIM contacts (before the Device Owner was set).

## 6. Samsung (One UI)

**Nothing here is tested: no Samsung phone has been set up with ElderShell yet.** The steps come from experience and
Samsung's documentation.

- **Before step 5:** remove the **Samsung account** too (search "accounts"), like the Google account. Turn off
  **Auto Blocker** (search "Auto Blocker"): it blocks commands over the USB cable and is on by default on newer
  versions. Whether to turn it back on after the setup is up to you; an update over USB (the fallback in section 7)
  then needs it off again.
- **After step 5:** add "Home screen" to the **"Never sleeping apps"** (search "never sleeping" or "background usage
  limits"), so One UI does not stop the volume guard.
- **Side key:** make a long press open the power-off menu instead of Bixby (search "side key").
- **Edge panels:** turn them off (search "edge panels"); the handle at the screen edge is easily touched by accident.
- **SOS messages:** check the emergency SOS settings (search "Emergency SOS"; Settings > Safety and emergency).
  According to Samsung's support pages, the automatic emergency call after pressing the side key several times cannot
  be turned off on current versions. Do not trigger it to test.
- **Phone app:** Samsung phones use the Samsung Phone app. The confirmation, the call volume protection and the return
  to the home screen after a call are untested with it; do the call checks of step 14 carefully.

## 7. Updates

A release APK built with the update repository (section 2) updates itself: you publish a new release in that
repository (signed with the **same key**, with a higher version code, see
[Raising the version](updates.md#raising-the-version) and "Publishing a release" under
[Updates](updates.md#updates)), and the phone installs it by itself, at night, while charging, by default only
over Wi-Fi and only after the waiting time (step 11). "Update now" in the admin area installs it at once. Nothing
needs the computer. *Not yet tested on a real phone or against the real GitHub* (only on the emulator with a local
test server).

**Fallback with the computer** (for example if a release cannot be installed by the phone): build the new APK as
above (same key, higher version code, the same `eldershell.updateRepository`), connect the phone as in step 4 and
run the same command as in step 5 with the new APK.

*You should see:* `This app is already Device Owner: it is only updated and started.`, then `Installing ...`,
`Success`, `Device Owner is set.`, a line on notification access (usually `Notification access is already
allowed.`; if it was missing, the script gives it again, or prints a `WARNING` and continues, as in step 5), the
lines on the two permissions as in step 5, and the follow-up block. After `Starting the app ...` Android may print `Warning: Activity not started, intent has been
delivered to currently running top-most instance.`: that is harmless (the home screen was already open). No account
check and no `YES` question this time; accounts may stay on the phone. Settings, PIN and contacts are kept.
Afterwards Diagnostics in the admin area shows the new version code under "App version" (for example "0.3.0 (code
3)"): that is the check that the update went in. On Xiaomi, watch for the install
window again. *Tested on the emulator* (the update itself, also with a release APK); *not yet tested* on a real
phone, in particular whether "Install via USB" on Xiaomi keeps working after the Mi account was removed.
*If the installation fails:* the script stops right after `Installing ...` with a line starting with `ERROR:`,
followed by the output of `adb install`. `ERROR: Installation refused` means the phone refused the APK and nothing on it was changed; see
section 9 for `INSTALL_FAILED_UPDATE_INCOMPATIBLE` and `INSTALL_FAILED_VERSION_DOWNGRADE`. `ERROR: The result of the
installation is unknown` means adb could not confirm the result (a broken USB connection is one possible cause):
the update may or may not be installed. Connect the phone
again and check the version (the command the script prints, or Diagnostics > "App version") before you go on, then
run the same command again.
Below the adb output the script also prints the steps that follow the Device Owner ("Device Owner was already set
before this run. ...") and the follow-up block. A package-manager refusal leaves the installed version as it was:
fix the reported cause before you run the command again. The follow-up steps may still be needed if an earlier
provisioning run stopped partway through.

After an update from a version without Telegram reports, the admin area has the new section "Reports" with "Send
reports via Telegram" off and "Telegram bot" "Not set up"; nothing is sent until you set it up (step 11a).
Diagnostics > "Settings of this phone" may still show the older schema number (for example "saved (schema 5)") until
a setting is changed; that is expected.

An APK built with `-Peldershell.noUpdates=true` never updates itself: every update of that phone needs this
fallback.

## 8. Maintenance

**Admin area:** hold the clock for 3 seconds, enter the PIN (step 6).

**Maintenance mode:** admin area > Device and restrictions > "Maintenance mode". It lifts the 8 settings restrictions
(airplane mode, Wi-Fi settings, turning Wi-Fi on and off, mobile network settings, factory reset, safe mode, adding
users, language) for 30 minutes, for
example to set up a new Wi-Fi. It ends by itself after the time, on a restart, or when you turn the switch off; the
restrictions may come back a few minutes late. The fixed home screen and the volume guard stay. See
[Maintenance mode](device-owner.md#maintenance-mode).

**Crash-loop escape:** if the app crashes three times within two minutes, it lifts the settings restrictions and the
fixed home screen by itself, so the phone stays usable (it may then ask which home app to use, or show the phone's
own one). Open "Home screen" again; its admin area then shows "Crash escape: after repeated crashes, ..." and the
button **"Turn restrictions back on"**, which ends it (and a running maintenance mode with it; the "Maintenance mode"
switch is greyed out meanwhile and cannot end it). Only do that once the crashes have stopped (look under
Diagnostics > "Events"). Tested on the emulator only; see [Crash-loop escape](device-owner.md#crash-loop-escape).

**Giving the phone back to normal:** admin area > Device and restrictions > **"Remove Device Owner"**, enter the PIN
again ("Enter PIN again"), confirm with "Remove now". *You should see:* "Device Owner was removed." All restrictions,
the fixed home screen and the uninstall blocks are gone. The phone may ask which home app to use; on the emulator
it did not, and "Home screen" simply stayed the home app. To use another one, choose it in Settings (search
"default apps", then "Home app"), or uninstall "Home screen" like any other app; the phone then falls back to its
own home screen. The changed PIN and the
per-device settings stay as long as the app is installed. Telegram reports (step 11a) go on without Device Owner:
if they should end, switch off "Send reports via Telegram" and remove the bot token and chat ID ("Telegram bot" >
"Remove bot token and chat ID") before you remove the Device Owner, or uninstall the app. The device values (Emergency SOS, power button,
auto-rotate, font size) stay as the app last set them and are no longer kept; change them in the phone's settings
if needed. Two other results are possible:
- "Not removed. These items could not be lifted or completed:" (or only "Not removed."): usually the Device Owner is
  still set, though some restrictions may already be lifted; it can also mean that the removal went through but
  could not be confirmed. Leave and reopen the admin area and look at the "Device Owner" row before you try again.
- "Device Owner was removed, but the following did not succeed:" with "Reset internal status data": the removal
  went through; only the app's own records were not reset. The app retries that whenever it next checks itself and
  finds no Device Owner (for example after the phone restarts). Nothing more to do; do not try to remove it again.

To turn the restrictions
back on afterwards you need a new provisioning (section 4). See [Getting out again](device-owner.md#getting-out-again).

When you need the computer: with a release APK, never for removing the Device Owner; it only works in the admin area.
Only a debug APK can also be removed with the computer. You need the computer for a new provisioning, and for an
update only as the fallback of section 7.
*Not yet tested on a real phone:* the removal from the admin area (tested on the emulator).

## 9. Troubleshooting

Messages from `scripts/provision.sh`, and what to do:

- `aapt2 not found`, `apksigner not found` or `adb not found`: run the command inside the Nix shell,
  `nix develop -c scripts/provision.sh ...`.
- `Wrong APK: the package name is ...`: you picked another app's APK. Nothing was changed on the phone.
- `The APK is a debug build`: use the signed release APK. `--allow-test-only` is meant for emulators.
- `The APK is debuggable but not testOnly`: a debug build made for a test; it is never accepted. Use the signed
  release APK.
- `The signature check with apksigner failed`: the release APK is unsigned. Set up signing
  ([Release signing](updates.md#release-signing)) and build again.
- `No device attached.`: check the cable and USB debugging (step 4).
- `More than one device attached.`: add the serial from `adb devices` at the end of the command.
- `Device ... is not ready (state: unauthorized)`: accept "Allow USB debugging?" on the phone (step 4).
- `Device ... is not attached`: the serial you typed is not connected; check `adb devices`.
- `Android ... is too old`: the app needs Android 13 or newer.
- `The device still has N account(s) set up`: remove all accounts (Google, Mi, Samsung) in Settings and run the
  script again.
- `The device has N users`: delete Second space, Dual apps, the guest or other users, then run again.
- `Another Device Owner or a Profile Owner is already set`: something else manages the phone (for example a work
  profile). Remove it or factory reset.
- `'dpm list-owners' failed:` or `... is not readable:`, with `SecurityException`: Xiaomi: turn on "USB debugging
  (Security settings)" (section 5).
- `Device Owner could not be set`: read the output above it. Usual reasons: an account or user is left, or (Xiaomi)
  the security switch is off. The APK is already installed; fix the cause and run the script again.
- `WARNING: WRITE_SECURE_SETTINGS is not granted` or `WARNING: WRITE_SETTINGS is not allowed`: Xiaomi: turn on "USB
  debugging (Security settings)" (section 5), then run the command printed below the warning. The setup itself is
  complete; only those device values are not set until then.
- `Cancelled (no confirmation)`: you did not type `YES` in capitals. Nothing was changed.
- `Installation refused by the phone`: the reason is in the adb output below it; nothing on the phone was changed.
  With `INSTALL_FAILED_USER_RESTRICTED` (Xiaomi): tap "Install" on the phone in time, and check that "Install via
  USB" is on.
- `The result of the installation is unknown`: adb could not confirm the result; a broken USB connection (cable,
  USB debugging) is one possible cause. The APK may or may not be installed. Connect the phone again (step 4), check the installed version
  with the command the script prints (or in the admin area, Diagnostics > "App version"), then run the same command
  again.
- `Installation refused: the APK is signed with a different key than the app already on the phone`
  (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`): build the APK again with the original key. There is no other way: without
  that key the app can only be replaced by removing the Device Owner, uninstalling the app and provisioning again,
  which needs a phone without accounts (step 2). Nothing on the phone was changed.
- `Installation refused: the APK is older (lower version code) than the app already on the phone`
  (`INSTALL_FAILED_VERSION_DOWNGRADE`): for example an old APK used for a new provisioning. Use the newest APK
  ([Raising the version](updates.md#raising-the-version)). Nothing on the phone was changed.
- `Device Owner is already set; the device is only partly set up`: a later step failed. Fix the cause (for example
  plug the cable in again) and run the same command again: it finishes the remaining steps (no account check, no
  `YES` this time; on Xiaomi confirm the install window again). Only if that is not possible, run the `adb`
  commands the script prints below the message, then check the admin area.

On the phone:

- **"No Device Owner: the restrictions are not enforced." in the admin area:** provisioning did not finish. Run the
  script again; that needs a phone without accounts and extra users (step 2).
- **"Allow access" button on the home page:** a permission is missing. With a Device Owner the app grants them itself;
  check Diagnostics in the admin area.
- **Mobile data can still be switched in the quick settings:** a known gap, see
  [Known gaps](testing.md#known-gaps).
- **Forgotten changed PIN:** the build PIN still works ([Setting the admin PIN](administration.md#setting-the-admin-pin)).
