package dev.eldershell.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Starts the real activity; only checks that it comes up (whatever the device grants and logs). */
@RunWith(AndroidJUnit4::class)
class HomeActivityTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<HomeActivity>()

    @Test
    fun mainButtonsAreDisplayed() {
        // Substring: with a missed call in the device's call log the button reads "All contacts · 1 missed".
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.all_contacts),
            substring = true,
        ).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.dial_number)).assertIsDisplayed()
    }
}
