# Reports over Telegram

The optional status reports that the app sends to a Telegram chat of the person who looks after the phone: how
to set them up, what is sent and when, and their limits.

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
[Updates](updates.md#updates)): while it is on (the default), the automatic reports use only a network Android does not count as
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
  does not hold them (see [Event log](administration.md#event-log)). What the log does show is when things happened, including the end of calls
  ("Home screen shown after a call" and its failures) and failed call volume corrections: the reports tell when
  calls took place, not with whom. Package names of apps appear in deviations and in settings changes. Telegram also
  sees the phone's IP address and the times of the sends.
- The Telegram chat is **not end-to-end encrypted**: Telegram can read every notice and report file. The bot
  token dialog says so.
- The bot token and chat ID are kept in the file `telegram_credentials` (SharedPreferences) in the app's
  credential-protected storage, readable only after the first unlock. The app keeps them out of the settings export,
  the backup and a device transfer (see [Restrictions](device-owner.md#restrictions-device-owner-only)), the reports, the event log and its own log lines, and the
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
