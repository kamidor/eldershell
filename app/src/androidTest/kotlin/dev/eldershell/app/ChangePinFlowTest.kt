package dev.eldershell.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.admin.PinChecker
import dev.eldershell.app.admin.PinHash
import dev.eldershell.app.admin.StoredPinCredentials
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.ui.ChangePinFlow
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom

/**
 * The "Change PIN" pads with the real hashing credentials (few iterations) on an in-memory store, checked in the
 * background like on the device.
 */
@RunWith(AndroidJUnit4::class)
class ChangePinFlowTest {
    @get:Rule
    val rule = createComposeRule()

    private class MemoryStore : KeyValueStore {
        val values = mutableMapOf<String, Any>()
        override fun getLong(key: String) = values[key] as? Long
        override fun putLong(key: String, value: Long): Boolean { values[key] = value; return true }
        override fun getString(key: String) = values[key] as? String
        override fun putString(key: String, value: String): Boolean { values[key] = value; return true }
        override fun remove(vararg keys: String): Boolean { keys.forEach { values.remove(it) }; return true }
        override fun putAll(values: Map<String, Any>): Boolean { this.values.putAll(values); return true }
    }

    private val random = SecureRandom()
    private val store = MemoryStore()
    private val checker = PinChecker(
        credentials = StoredPinCredentials(PinHash.create("4711", random, 10).encode(), store, random, iterations = 10),
        clock = { 0L },
        offload = Dispatchers.Default,
    )
    private var saved: Pair<String, String>? = null
    private var backs = 0

    private fun str(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun show() {
        rule.setContent {
            ChangePinFlow(checker = checker, onSave = { a, b -> saved = a to b }, onBack = { backs++ })
        }
    }

    /** Types and submits, then waits until a background check is over. */
    private fun typePin(pin: String) {
        pin.forEach { rule.onNode(hasText(it.toString()) and hasClickAction()).performClick() }
        rule.onNodeWithText(str(R.string.pin_ok)).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("pinChecking").fetchSemanticsNodes().isEmpty() }
    }

    private fun message() = rule.onNodeWithTag("pinMessage")

    @Test
    fun fullChangeHandsTheNewPinOver_andItIsStoredAsHash() {
        show()
        rule.onNodeWithText(str(R.string.admin_pin_current)).assertIsDisplayed()
        typePin("4711")
        rule.onNodeWithText(str(R.string.admin_pin_new)).assertIsDisplayed()
        typePin("2580")
        rule.onNodeWithText(str(R.string.admin_pin_repeat)).assertIsDisplayed()
        typePin("2580")
        assertEquals("2580" to "2580", saved)

        assertEquals(PinChecker.ChangeResult.Changed, checker.change("2580", "2580"))
        val stored = store.values[StoredPinCredentials.KEY] as String
        assertNotNull(PinHash.decode(stored))
        // The format's fixed head names the PBKDF2 hash; the PIN is not the stored text. (Not "contains": the random
        // hex of salt and hash holds any four digits now and then.)
        assertEquals(true, stored.startsWith("pbkdf2-sha256:"))
        assertEquals(false, stored == "2580")
        assertEquals(PinChecker.Result.Correct, checker.check("2580"))
        assertEquals(PinChecker.Result.Correct, checker.check("4711"))
    }

    @Test
    fun wrongCurrentPinCountsAsAttempt_andStays() {
        show()
        typePin("1111")
        rule.onNodeWithText(str(R.string.admin_pin_current)).assertIsDisplayed()
        message().assertTextEquals(str(R.string.pin_wrong).replace("%1\$d", "2"))
        assertNull(saved)
    }

    @Test
    fun trivialAndShortPinsAreRefusedWithAReason() {
        show()
        typePin("4711")
        typePin("1234")
        rule.onNodeWithText(str(R.string.admin_pin_new)).assertIsDisplayed()
        message().assertTextEquals(str(R.string.admin_pin_rule_trivial))
        typePin("0000")
        message().assertTextEquals(str(R.string.admin_pin_rule_trivial))
        typePin("258")
        message().assertTextEquals(str(R.string.admin_pin_rule_length))
        assertNull(saved)
        // Rule violations are not wrong attempts.
        assertEquals(0L, checker.lockedRemainingMillis())
    }

    @Test
    fun differentRepeatStartsTheNewPinOver() {
        show()
        typePin("4711")
        typePin("2580")
        typePin("2581")
        rule.onNodeWithText(str(R.string.admin_pin_new)).assertIsDisplayed()
        message().assertTextEquals(str(R.string.admin_pin_rule_mismatch))
        rule.onNodeWithTag("pinDisplay").assertTextEquals("")
        typePin("3690")
        typePin("3690")
        assertEquals("3690" to "3690", saved)
    }

    @Test
    fun changedPinIsAcceptedAsCurrentPin() {
        checker.change("2580", "2580")
        show()
        typePin("2580")
        rule.onNodeWithText(str(R.string.admin_pin_new)).assertIsDisplayed()
    }

    @Test
    fun backButtonLeavesOnEveryStep() {
        show()
        rule.onNodeWithText(str(R.string.back)).performClick()
        typePin("4711")
        rule.onNodeWithText(str(R.string.back)).performClick()
        assertEquals(2, backs)
        assertNull(saved)
    }
}
