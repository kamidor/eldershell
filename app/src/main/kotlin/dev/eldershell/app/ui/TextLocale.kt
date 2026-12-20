package dev.eldershell.app.ui

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.eldershell.app.R
import dev.eldershell.app.markers.clockPattern
import java.util.Locale

/**
 * The language of the string resources (`R.string.locale_tag`). Dates, weekdays and times follow it rather than the
 * device language, so they never mix with the texts around them.
 */
@Composable
fun textLocale(): Locale = Locale.forLanguageTag(stringResource(R.string.locale_tag))

/** The system's 12/24-hour setting; every time the app shows follows it. */
@Composable
fun systemIs24Hour(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

/** The time pattern for the system's 12/24-hour setting. */
@Composable
fun systemClockPattern(): String = clockPattern(systemIs24Hour())
