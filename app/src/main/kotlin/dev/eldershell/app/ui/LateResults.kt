package dev.eldershell.app.ui

/**
 * Whether the result of work that started in foreground session [sessionAtStart] may still navigate or start an
 * activity now: only while the app is in the foreground ([started]: lifecycle at least STARTED) and has not been
 * stopped since ([sessionNow], counted up on every ON_STOP). A stopped activity does not recompose, so a coroutine of
 * a screen that was closed on ON_STOP can still finish while the app is in the background or after it came back; its
 * result is then dropped.
 */
fun lateResultMayAct(started: Boolean, sessionAtStart: Int, sessionNow: Int): Boolean =
    started && sessionAtStart == sessionNow

/**
 * Whether a PIN check that ended with the right PIN may open the admin area: only for the PIN screen that is still
 * shown ([current]) in the foreground session it was opened in (see [lateResultMayAct]). Anything else (the app was
 * left, the screen turned off, Back or Home meanwhile) needs the PIN again.
 */
fun pinCheckMayOpenAdmin(current: Screen, started: Boolean, sessionAtStart: Int, sessionNow: Int): Boolean =
    current == Screen.Pin && lateResultMayAct(started, sessionAtStart, sessionNow)

/**
 * Whether a way into the admin area (the long press, a picked settings document, "Remove Device Owner") needs the
 * PIN: unless the PIN prompt is switched off on this phone. [pinAsked] reads that switch; if it throws, the PIN is
 * asked. Never throws.
 */
fun pinNeeded(pinAsked: () -> Boolean): Boolean = try {
    pinAsked()
} catch (t: Throwable) {
    true
}
