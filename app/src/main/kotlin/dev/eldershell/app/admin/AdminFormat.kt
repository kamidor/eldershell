package dev.eldershell.app.admin

/** Whole minutes, rounded up, so "noch 1 Minute" is shown until the last second. */
fun ceilMinutes(millis: Long): Long = if (millis <= 0) 0 else (millis + 59_999) / 60_000

/** Age of an event in whole minutes, rounded down. */
fun agoMinutes(millis: Long): Long = if (millis <= 0) 0 else millis / 60_000
