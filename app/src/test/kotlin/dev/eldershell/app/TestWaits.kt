package dev.eldershell.app

/**
 * Waits for a condition that another thread makes true, for at most [timeoutMillis]; fails with [message] (and the
 * time waited) otherwise. Use it instead of a bare loop with a sleep, which hangs forever when the condition never
 * comes, and instead of a fixed sleep before an assertion that something has happened.
 */
fun awaitUntil(timeoutMillis: Long = 5_000, message: String = "condition", condition: () -> Boolean) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (!condition()) {
        if (System.nanoTime() - deadline >= 0) {
            throw AssertionError("timed out after $timeoutMillis ms waiting for: $message")
        }
        Thread.sleep(5)
    }
}
