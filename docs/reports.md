# Reports over Telegram

The app can send its status and event log to a Telegram chat of the person who looks after the phone (the admin),
who does not see the phone often and wants to know that it runs and when something went wrong. Nothing of it appears
on the screens the person sees; everything is in the admin area, section "Reports".

**Off by default.** While the per-device setting "Send reports via Telegram" is off, only a test message the admin
sends by hand goes to Telegram. The bot token and chat ID are never exported: a settings file imported on another
phone can switch the reports on there, but that phone sends nothing until its own values are entered.

## Setting it up

1. In Telegram, open the chat with @BotFather, send `/newbot` and answer its questions (a name, and a user name
   ending in `bot`). It answers with the bot token (`<digits>:<letters, digits, _ and ->`). Treat it like a password.
2. Open the chat with the new bot and tap "Start" (or send it any message): a bot can only write to a chat that has
   started it. For a group, add the bot to the group.
3. Find the chat ID, for example on your own computer: open `https://api.telegram.org/bot<bot token>/getUpdates` in
   a browser after step 2 and take the number after `"chat":{"id":`. A person's chat ID is a positive number, a
   group's starts with `-`. A user name (`@name`) is not accepted. That address contains the bot token, and a browser
   keeps it in its history: use a private window, or `curl` in a terminal, on your own computer, never on the phone.
4. On the phone: admin area -> "Reports" -> "Telegram bot". Enter "Bot token" and "Chat ID" (each field has
   "Paste"), then "Save". "Save" stays off until both have a valid format. The bot token is shown as dots while it
   is typed; the dialog blocks screenshots and screen sharing. The app asks autofill and the keyboard to stay out,
   but an autofill service or a keyboard may still see what is typed. If that matters, enter the token on a phone
   without a third-party autofill service or keyboard. Afterwards the row shows both values only masked.
5. Tap "Send test message". It sends a short test message at once, also while the reports are switched off, and
   shows the result. Keep the admin area open until the result shows; it gives up after 90 seconds.
6. Switch on "Send reports via Telegram". The first alive notice normally follows soon after, once an allowed
   network is there; Android decides when the job starts. Entries already in the event log then never alert.

The steps in Telegram (1 to 3) are as Telegram describes them; the app was only ever tested against a local stand-in
for the Bot API, never against the real one.

## What is sent, and when

- **Alert**, soon after important events (a crash, also a native crash or an ANR seen at the next start, the crash-loop
  escape, a volume guard that could not start, a version marked faulty, a failed update): one line per event, at most
  20. Everything else in the event log waits for the report file. A burst becomes one alert; alerts normally come at least 15 minutes apart and at most 10 within 24 hours, after
  which they pause while the alive notice goes on.
- **Alive notice**, about once a week: "ElderShell alive <time>", the app version, whether the volume guard runs,
  the battery level, the deviations of "Device status", the last phone start and the number of new log entries. A
  notice missing for well over a week means something is wrong: the phone is off, has had no allowed network, the
  app does not run, or sending fails ("Telegram status" says why, and is worth a look in between).
- **Report file**, built like "Share events" (status and event log), with the status lines as its caption. It goes out
  after an alert, when the deviations in "Device status" (other than Telegram's own) change (checked about every 6
  hours, at most one file for this every 4 hours), and with an alive notice while the status or the event log could not
  be read. A new log entry alone brings no file; it is in the next one. A file that could not go out is normally sent
  later.

## Telegram status

"Telegram status" in the "Reports" section says what the automatic reports do. The red states count as a deviation
in "Device status", but only while the switch is on.

| It says | Meaning | What to do |
|---|---|---|
| "Switched off" | the switch is off | nothing |
| "Not set up: ..." (red) | the switch is on, nothing stored | enter both values, or switch off |
| "Stopped until set up again: ..." (red) | Telegram refused the setup | see below |
| "Several messages in a row were rejected" (red) | refused for their content | test message; in a group, bot rights |
| "<time>: sending failed (...)" (red) | a send failed; retried by itself | if it stays, check the network |
| "Waiting: an unmetered connection ..." | "Only over Wi-Fi" is on, network metered | nothing |
| "Waiting: no network" | no network | nothing |
| "Waiting: locked until ... unlocked" | restarted and not unlocked yet | unlock the phone once |
| "Bot token and chat ID could not be read" | their file could not be read this time | look again later |
| "Status could not be read" (red) | nothing is sent while that lasts | look again later |
| "Ready" / "Last sent <time>" | nothing sent yet / last automatic send | nothing |

Causes of "Stopped until set up again": "Bot token invalid or revoked" or "Bot token not found": get the token from
@BotFather again and enter both values again; "Bot blocked or chat not started": open the bot's chat in Telegram,
unblock it or tap "Start"; "Chat ID not found": check the chat ID and that the chat was started; "The chat has a new
chat ID": a group was turned into a supergroup, enter its new chat ID; "Stored bot token or chat ID not valid":
enter both again. The stop ends when the bot token and chat ID are saved again (the same values count) or, normally,
when a test message goes through. After a failed send the app retries by itself, waiting longer each time.

## Only over Wi-Fi, calls, unlock

- The reports follow the per-device setting "Only over Wi-Fi", shared with the [updates](updates.md#updates): while
  it is on (the default), they use only a network Android does not count as metered; a test message on a metered
  network asks first ("Send over mobile data?").
- While the app sees a call, no automatic request starts; the run waits a few minutes and tries again.
- After a restart nothing runs until the phone is unlocked once: with a PIN, pattern or password, a phone that
  nobody unlocks sends nothing, and the missing alive notice is the only sign. With a swipe or no lock screen the
  reports start by themselves.
- The reports need no Device Owner and go on after "Remove Device Owner". Maintenance mode and the crash-loop escape
  do not pause them; during the escape the notice and alerts carry the line "Crash-loop escape active".

## Privacy and security

- This is the app's second outbound connection, besides the self-update, made only while the switch is on and a
  bot token and chat ID are stored, or for "Send test message". It goes only over HTTPS to `api.telegram.org`, with
  the system's certificate authorities only; a release build cannot be pointed anywhere else. The app accepts no
  commands: what anyone writes to the bot changes nothing on the phone.
- What leaves the phone: the bot token and chat ID (to Telegram only) and the texts above, so the status (app
  version and build, volume guard, battery, deviations, last phone start, the phone's time zone) and the event log
  (kinds, times, package names, error class names and the top 5 stack frames of crashes). Never contacts, contact
  names, phone numbers, the call log or the content of notifications or messages: the event log does not hold them
  (see [Event log](administration.md#event-log)). The log does show when things happened, including the end of calls
  and failed call volume corrections: the reports tell when calls took place, not with whom. Telegram also sees the
  phone's IP address and the times of the sends.
- The Telegram chat is **not end-to-end encrypted**: Telegram can read every notice and report file.
- The bot token and chat ID are kept in the app's credential-protected storage, readable only after the first
  unlock. They are left out of the settings export, the backup and a device transfer (see
  [Restrictions](device-owner.md#restrictions-device-owner-only)), the reports, the event log and the app's own log
  lines. The dialog starts empty, so a stored token is never shown again, only replaced.
- What that protects against: other apps reading the stored file, someone holding the phone before its first unlock
  (only with a PIN, pattern or password as screen lock), and someone with the admin PIN reading the token off the
  screen. What it does not protect against: someone with the unlocked phone and the admin PIN can replace or remove
  the values, switch the reports off or send test messages; on a rooted phone, or with `adb shell run-as` on a debug
  build, the file can be read in plain text (the app adds no encryption of its own). Whoever has the bot token
  controls the bot, not the phone.

## Switching it off and removing it

Switching "Send reports via Telegram" off stops the automatic reports; a message already on its way can still
arrive. "Telegram bot" -> "Remove bot token and chat ID" deletes both values without asking (if that fails, see
"Limits"). Removing the Device Owner keeps both; "Clear storage" or uninstalling the app deletes them. To make a
token useless, revoke it in the chat with @BotFather (`/revoke`, or `/deletebot` for the whole bot); the phone's
next send then ends in "Stopped until set up again: Bot token invalid or revoked" (checked only against the stand-in).

## Limits

- A message may arrive twice: a send cut off by a network change or a timeout is sent again, although Telegram may
  have received it.
- An alert can be late: it waits for an allowed network, the end of a call, the first unlock and Android.
- If "The bot token and chat ID could not be removed. Open this dialog again and check." appears, do that: in rare
  cases the stored state is not the old one.
- Deviations are compared only every few hours: one that comes and goes between two checks brings no file.

## Testing

A debug build can use a local stand-in for the Bot API (`scripts/TelegramTestServer.java`); see [Testing](testing.md).
