package dev.eldershell.app.policy

import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.SettingsCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DeviceValuesTest {
    private val defaults = DeviceSettings.DEFAULTS

    /** The settings tables in memory; every read and write is recorded. */
    private class FakeAccess(
        val values: MutableMap<Pair<SettingsTable, String>, String?> = mutableMapOf(),
        var secure: Boolean = true,
        var system: Boolean = true,
    ) : DeviceValueAccess {
        val reads = mutableListOf<String>()
        val writes = mutableListOf<String>()
        val unreadable = mutableSetOf<String>()
        val refused = mutableSetOf<String>()
        val throwing = mutableSetOf<String>()

        /** Keys whose write is accepted but the value read afterwards stays the old one (a ROM ignoring it). */
        val ignored = mutableSetOf<String>()

        override fun granted(grant: DeviceValueGrant) = when (grant) {
            DeviceValueGrant.WRITE_SECURE_SETTINGS -> secure
            DeviceValueGrant.WRITE_SETTINGS -> system
        }

        override fun read(table: SettingsTable, key: String): String? {
            reads += key
            if (key in unreadable) throw SecurityException("not readable: $key")
            return values[table to key]
        }

        override fun write(table: SettingsTable, key: String, value: String): Boolean {
            writes += "$key=$value"
            if (key in throwing) throw SecurityException("no permission")
            if (key in refused) return false
            if (key !in ignored) values[table to key] = value
            return true
        }

        fun set(table: SettingsTable, key: String, value: String?) {
            values[table to key] = value
        }

        fun get(table: SettingsTable, key: String) = values[table to key]
    }

    private var now = 0L
    private val warnings = mutableListOf<Pair<DeviceValue, String>>()

    private fun keeper(maxRestores: Int = 5) =
        DeviceValueKeeper({ now }, retryMillis = HOUR, maxRestores = maxRestores) { v, d -> warnings += v to d }

    /** A phone as it comes: SOS on, power button turns the screen off, auto-rotate on and turned, font 1.0. */
    private fun stockPhone() = FakeAccess().apply {
        set(SettingsTable.SECURE, DeviceValueKeys.EMERGENCY_GESTURE_ENABLED, "1")
        set(SettingsTable.SECURE, DeviceValueKeys.INCALL_POWER_BUTTON_BEHAVIOR, "1")
        set(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION, "1")
        set(SettingsTable.SYSTEM, DeviceValueKeys.USER_ROTATION, "1")
        set(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE, "1.0")
    }

    private fun stateOf(statuses: List<DeviceValueStatus>, value: DeviceValue) = statuses.first { it.value == value }

    @Test
    fun theDefaultsKeepThreeValuesAndLeaveTheFontAlone() {
        val wants = deviceValueWants(defaults).associate { it.value to it.targets }
        assertEquals(DeviceValue.entries.toList(), deviceValueWants(defaults).map { it.value })
        assertEquals(
            listOf(SettingTarget(SettingsTable.SECURE, "emergency_gesture_enabled", "0")),
            wants[DeviceValue.EMERGENCY_GESTURE],
        )
        assertEquals(
            listOf(SettingTarget(SettingsTable.SECURE, "incall_power_button_behavior", "2")),
            wants[DeviceValue.POWER_BUTTON_ENDS_CALL],
        )
        assertEquals(
            listOf(
                SettingTarget(SettingsTable.SYSTEM, "user_rotation", "0"),
                SettingTarget(SettingsTable.SYSTEM, "accelerometer_rotation", "0"),
            ),
            wants[DeviceValue.AUTO_ROTATE],
        )
        assertNull(wants[DeviceValue.FONT_SCALE])
        val font = deviceValueWants(defaults.copy(fontScalePercent = 115)).first { it.value == DeviceValue.FONT_SCALE }
        assertEquals(listOf(SettingTarget(SettingsTable.SYSTEM, "font_scale", "1.15")), font.targets)
        // A size that is not offered never reaches the phone.
        val odd = deviceValueWants(defaults.copy(fontScalePercent = 175)).first { it.value == DeviceValue.FONT_SCALE }
        assertNull(odd.targets)
    }

    @Test
    fun theHiddenKeysAreNotClaimedToWork() {
        assertFalse(DeviceValue.EMERGENCY_GESTURE.effectVisible)
        assertFalse(DeviceValue.POWER_BUTTON_ENDS_CALL.effectVisible)
        assertEquals(DeviceValueGrant.WRITE_SECURE_SETTINGS, DeviceValue.EMERGENCY_GESTURE.grant)
        assertEquals(DeviceValueGrant.WRITE_SETTINGS, DeviceValue.FONT_SCALE.grant)
        assertEquals(DeviceValueGrant.WRITE_SETTINGS, DeviceValue.AUTO_ROTATE.grant)
    }

    @Test
    fun theFontScaleIsComparedAsANumber() {
        val target = SettingTarget(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE, fontScaleText(115))
        assertEquals("1.15", target.value)
        assertTrue(holds(target, "1.15"))
        assertTrue(holds(target, "1.1500001"))
        assertFalse(holds(target, "1.3"))
        assertFalse(holds(target, null))
        assertFalse(holds(target, "large"))
        assertEquals(115, fontScalePercentOf("1.1500001"))
        assertEquals(100, fontScalePercentOf("1.0"))
        assertNull(fontScalePercentOf("x"))
        assertNull(fontScalePercentOf("NaN"))
        assertNull(fontScalePercentOf("Infinity"))
        // The other keys compare as text; a missing key never holds.
        val sos = SettingTarget(SettingsTable.SECURE, DeviceValueKeys.EMERGENCY_GESTURE_ENABLED, "0")
        assertTrue(holds(sos, " 0"))
        assertFalse(holds(sos, null))
        // Except user_rotation: Android reads a missing one as 0.
        val orientation = SettingTarget(SettingsTable.SYSTEM, DeviceValueKeys.USER_ROTATION, "0")
        assertTrue(holds(orientation, null))
        assertFalse(holds(orientation, "1"))
    }

    @Test
    fun aDifferingValueIsWrittenAndAHoldingOneIsLeftAlone() {
        val phone = stockPhone()
        val k = keeper()
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals("0", phone.get(SettingsTable.SECURE, DeviceValueKeys.EMERGENCY_GESTURE_ENABLED))
        assertEquals("2", phone.get(SettingsTable.SECURE, DeviceValueKeys.INCALL_POWER_BUTTON_BEHAVIOR))
        assertEquals("0", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION))
        assertEquals("0", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.USER_ROTATION))
        // The orientation is written before rotation goes off; the font size is not managed and untouched.
        assertEquals(
            listOf(
                "emergency_gesture_enabled=0",
                "incall_power_button_behavior=2",
                "user_rotation=0",
                "accelerometer_rotation=0",
            ),
            phone.writes,
        )
        assertEquals("1.0", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
        // Only what differs: a second run writes nothing.
        phone.writes.clear()
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals(emptyList<String>(), phone.writes)
        val status = k.status(deviceValueWants(defaults), phone)
        assertEquals(
            listOf(DeviceValueState.SET, DeviceValueState.SET, DeviceValueState.SET, DeviceValueState.NOT_MANAGED),
            status.map { it.state },
        )
        assertEquals(emptyList<Pair<DeviceValue, String>>(), warnings)
    }

    @Test
    fun onlyTheKeyThatDiffersIsWritten() {
        val phone = stockPhone()
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.USER_ROTATION, "0")
        val rotationOnly = defaults.copy(keepEmergencyGestureOff = false, keepPowerButtonEndsCall = false)
        keeper().enforce(deviceValueWants(rotationOnly), phone)
        assertEquals(listOf("accelerometer_rotation=0"), phone.writes)
    }

    @Test
    fun aValueChangedByHandIsSetAgain() {
        val phone = stockPhone()
        val k = keeper()
        val wants = deviceValueWants(defaults.copy(fontScalePercent = 130))
        k.enforce(wants, phone)
        assertEquals("1.3", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
        // The person changes it in the phone's settings.
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE, "1.0")
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION, "1")
        phone.set(SettingsTable.SECURE, DeviceValueKeys.EMERGENCY_GESTURE_ENABLED, "1")
        assertEquals(DeviceValueState.DIFFERS, stateOf(k.status(wants, phone), DeviceValue.FONT_SCALE).state)
        now += 30_000
        k.enforce(wants, phone)
        assertEquals("1.3", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
        assertEquals("0", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION))
        assertEquals("0", phone.get(SettingsTable.SECURE, DeviceValueKeys.EMERGENCY_GESTURE_ENABLED))
    }

    @Test
    fun aValueThatIsNotManagedIsNeitherReadNorWritten() {
        val phone = stockPhone()
        val loose =
            defaults.copy(keepEmergencyGestureOff = false, keepPowerButtonEndsCall = false, keepAutoRotateOff = false)
        val k = keeper()
        k.enforce(deviceValueWants(loose), phone)
        assertEquals(emptyList<String>(), phone.reads)
        assertEquals(emptyList<String>(), phone.writes)
        val status = k.status(deviceValueWants(loose), phone)
        assertTrue(status.all { it.state == DeviceValueState.NOT_MANAGED })
        assertEquals(emptyList<String>(), phone.reads)
        // Switching a value to "not managed" writes nothing back: the old value is not known.
        val kept = keeper()
        kept.enforce(deviceValueWants(defaults), phone)
        phone.writes.clear()
        kept.enforce(deviceValueWants(loose), phone)
        assertEquals(emptyList<String>(), phone.writes)
        assertEquals("0", phone.get(SettingsTable.SECURE, DeviceValueKeys.EMERGENCY_GESTURE_ENABLED))
    }

    @Test
    fun withoutItsGrantNothingIsWrittenAndNothingIsReported() {
        val phone = stockPhone().apply {
            secure = false
            system = false
        }
        val k = keeper()
        val wants = deviceValueWants(defaults.copy(fontScalePercent = 115))
        repeat(3) {
            k.enforce(wants, phone)
            now += 30_000
        }
        assertEquals(emptyList<String>(), phone.writes)
        assertEquals(emptyList<Pair<DeviceValue, String>>(), warnings)
        val status = k.status(wants, phone)
        assertTrue(status.all { it.state == DeviceValueState.PERMISSION_MISSING })
        // The actual value is still shown.
        assertEquals(listOf<String?>("1.0"), stateOf(status, DeviceValue.FONT_SCALE).actual)
        // One grant given: only its values follow.
        phone.system = true
        k.enforce(wants, phone)
        assertEquals(listOf("user_rotation=0", "accelerometer_rotation=0", "font_scale=1.15"), phone.writes)
    }

    @Test
    fun aWriteThatDoesNotHoldIsReportedOnceAndRetriedOnlyAfterTheBackOff() {
        val phone = stockPhone()
        phone.ignored += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val k = keeper()
        val wants = deviceValueWants(defaults)
        k.enforce(wants, phone)
        assertEquals(1, phone.writes.count { it.startsWith("emergency") })
        val status = stateOf(k.status(wants, phone), DeviceValue.EMERGENCY_GESTURE)
        assertEquals(DeviceValueState.DIFFERS, status.state)
        assertEquals(DeviceValueProblem.NOT_KEPT, status.problem)
        // Every tick for the next hour: no write, no further event.
        repeat(100) {
            now += 30_000
            k.enforce(wants, phone)
        }
        assertEquals(1, phone.writes.count { it.startsWith("emergency") })
        // After the back-off: one more try, still only the one event of this process.
        now += HOUR
        k.enforce(wants, phone)
        assertEquals(2, phone.writes.count { it.startsWith("emergency") })
        assertEquals(listOf(DeviceValue.EMERGENCY_GESTURE), warnings.map { it.first })
        // The other values are not held back by it.
        assertEquals(DeviceValueState.SET, stateOf(k.status(wants, phone), DeviceValue.POWER_BUTTON_ENDS_CALL).state)
    }

    @Test
    fun aRefusedOrThrowingWriteIsAProblemNeverAnException() {
        val phone = stockPhone()
        phone.throwing += DeviceValueKeys.INCALL_POWER_BUTTON_BEHAVIOR
        phone.refused += DeviceValueKeys.USER_ROTATION
        val k = keeper()
        val wants = deviceValueWants(defaults)
        k.enforce(wants, phone)
        val status = k.status(wants, phone)
        assertEquals(DeviceValueProblem.WRITE_FAILED, stateOf(status, DeviceValue.POWER_BUTTON_ENDS_CALL).problem)
        assertEquals(DeviceValueProblem.WRITE_FAILED, stateOf(status, DeviceValue.AUTO_ROTATE).problem)
        // A refused first key stops the value: rotation is not switched off with the orientation still turned.
        assertFalse(phone.writes.contains("accelerometer_rotation=0"))
        assertEquals(DeviceValueState.SET, stateOf(status, DeviceValue.EMERGENCY_GESTURE).state)
        assertEquals(
            setOf(DeviceValue.POWER_BUTTON_ENDS_CALL, DeviceValue.AUTO_ROTATE),
            warnings.map { it.first }.toSet(),
        )
        assertEquals(2, warnings.size)
        // An access that throws everywhere: still no exception.
        val broken = object : DeviceValueAccess {
            override fun granted(grant: DeviceValueGrant): Boolean = throw IllegalStateException("x")
            override fun read(table: SettingsTable, key: String): String? = throw IllegalStateException("x")
            override fun write(table: SettingsTable, key: String, value: String): Boolean =
                throw IllegalStateException("x")
        }
        keeper().enforce(wants, broken)
        val brokenStates = keeper().status(wants, broken).map { it.state }.toSet()
        assertEquals(setOf(DeviceValueState.PERMISSION_MISSING, DeviceValueState.NOT_MANAGED), brokenStates)
    }

    @Test
    fun aValueThatKeepsChangingIsLeftAloneForAWhile() {
        val phone = stockPhone()
        val k = keeper(maxRestores = 3)
        val wants = deviceValueWants(defaults.copy(fontScalePercent = 115))
        // The first write follows the setting and does not count.
        k.enforce(wants, phone)
        assertEquals(1, phone.writes.count { it.startsWith("font_scale") })
        fun flap() {
            phone.set(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE, "1.0")
            now += 30_000
            k.enforce(wants, phone)
        }
        repeat(10) { flap() }
        // Three restores within the hour, then left alone, with one event.
        assertEquals(4, phone.writes.count { it.startsWith("font_scale") })
        val status = stateOf(k.status(wants, phone), DeviceValue.FONT_SCALE)
        assertEquals(DeviceValueState.DIFFERS, status.state)
        assertEquals(DeviceValueProblem.KEEPS_CHANGING, status.problem)
        assertEquals(listOf(DeviceValue.FONT_SCALE), warnings.map { it.first })
        // Once the first restore is an hour old, it is set again.
        now += HOUR
        k.enforce(wants, phone)
        assertEquals(5, phone.writes.count { it.startsWith("font_scale") })
        assertEquals(DeviceValueState.SET, stateOf(k.status(wants, phone), DeviceValue.FONT_SCALE).state)
        assertNull(stateOf(k.status(wants, phone), DeviceValue.FONT_SCALE).problem)
    }

    @Test
    fun aKeyThatCannotBeReadIsWrittenOncePerProcess() {
        // A release build reading emergency_gesture_enabled (not @Readable) gets a SecurityException.
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val k = keeper()
        val wants = deviceValueWants(defaults)
        assertFalse(stateOf(k.status(wants, phone), DeviceValue.EMERGENCY_GESTURE).written)
        repeat(5) {
            k.enforce(wants, phone)
            now += 30_000
        }
        assertEquals(listOf("emergency_gesture_enabled=0"), phone.writes.filter { it.startsWith("emergency") })
        val status = stateOf(k.status(wants, phone), DeviceValue.EMERGENCY_GESTURE)
        assertEquals(DeviceValueState.UNREADABLE, status.state)
        assertTrue(status.written)
        assertNull(status.problem)
        assertEquals(emptyList<Pair<DeviceValue, String>>(), warnings)
        // Not read again on every pass once known (one read by status() before the first pass, one by the pass).
        assertEquals(2, phone.reads.count { it == DeviceValueKeys.EMERGENCY_GESTURE_ENABLED })
        // Let go and kept again: written once more.
        k.enforce(deviceValueWants(defaults.copy(keepEmergencyGestureOff = false)), phone)
        k.enforce(wants, phone)
        assertEquals(2, phone.writes.count { it.startsWith("emergency") })
    }

    @Test
    fun aFailedBlindWriteIsAProblemNotSetAndIsTriedAgainAfterTheWait() {
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        phone.refused += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val k = keeper()
        val wants = deviceValueWants(defaults)
        k.enforce(wants, phone)
        var status = stateOf(k.status(wants, phone), DeviceValue.EMERGENCY_GESTURE)
        assertEquals(DeviceValueState.UNREADABLE, status.state)
        assertEquals(DeviceValueProblem.WRITE_FAILED, status.problem)
        assertFalse(status.written)
        assertEquals(listOf(DeviceValue.EMERGENCY_GESTURE), warnings.map { it.first })
        // Not before the wait.
        repeat(100) {
            now += 30_000
            k.enforce(wants, phone)
        }
        assertEquals(1, phone.writes.count { it.startsWith("emergency") })
        // After it, once more; this time the phone takes it.
        phone.refused.clear()
        now += HOUR
        k.enforce(wants, phone)
        assertEquals(2, phone.writes.count { it.startsWith("emergency") })
        status = stateOf(k.status(wants, phone), DeviceValue.EMERGENCY_GESTURE)
        assertTrue(status.written)
        assertNull(status.problem)
        assertEquals(1, warnings.size)
    }

    @Test
    fun aKeyThatCannotBeReadIsWrittenAgainAfterAPauseAndAfterItsGrantCameBack() {
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val k = keeper()
        val wants = deviceValueWants(defaults)
        k.enforce(wants, phone)
        assertEquals(1, phone.writes.count { it.startsWith("emergency") })
        // Maintenance mode (or the escape): nothing is written, and it is no longer "set by the app".
        k.pause()
        assertFalse(stateOf(k.status(wants, phone), DeviceValue.EMERGENCY_GESTURE).written)
        // Ended: written again at the first pass, then left alone.
        k.enforce(wants, phone)
        k.enforce(wants, phone)
        assertEquals(2, phone.writes.count { it.startsWith("emergency") })
        // The grant taken away and given back: written again.
        phone.secure = false
        k.enforce(wants, phone)
        val missing = stateOf(k.status(wants, phone), DeviceValue.EMERGENCY_GESTURE)
        assertEquals(DeviceValueState.PERMISSION_MISSING, missing.state)
        phone.secure = true
        k.enforce(wants, phone)
        assertEquals(3, phone.writes.count { it.startsWith("emergency") })
        assertEquals(emptyList<Pair<DeviceValue, String>>(), warnings)
    }

    @Test
    fun aDeliberateChangeIsAppliedAtOnceAndDoesNotCountAsChangingFromOutside() {
        val phone = stockPhone()
        val k = keeper(maxRestores = 5)
        // Trying the sizes within a few minutes: every pick is applied.
        for (percent in listOf(100, 115, 130, 115, 100, 115, 130, 100)) {
            now += 30_000
            k.enforce(deviceValueWants(defaults.copy(fontScalePercent = percent)), phone)
            assertEquals(fontScaleText(percent), phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
        }
        assertEquals(emptyList<Pair<DeviceValue, String>>(), warnings)
        // A size the phone does not keep waits; another pick is applied at once all the same.
        phone.ignored += DeviceValueKeys.FONT_SCALE
        k.enforce(deviceValueWants(defaults.copy(fontScalePercent = 130)), phone)
        assertEquals(
            DeviceValueProblem.NOT_KEPT,
            stateOf(k.status(deviceValueWants(defaults.copy(fontScalePercent = 130)), phone), DeviceValue.FONT_SCALE)
                .problem,
        )
        phone.ignored.clear()
        now += 30_000
        val wants115 = deviceValueWants(defaults.copy(fontScalePercent = 115))
        k.enforce(wants115, phone)
        assertEquals("1.15", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
        assertNull(stateOf(k.status(wants115, phone), DeviceValue.FONT_SCALE).problem)
        // Not managed and back: also at once.
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE, "1.0")
        k.enforce(deviceValueWants(defaults), phone)
        k.enforce(wants115, phone)
        assertEquals("1.15", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
    }

    @Test
    fun anUnsetOrientationIsNotADeviation() {
        val phone = stockPhone()
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.USER_ROTATION, null)
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION, "0")
        val k = keeper()
        val wants = deviceValueWants(defaults)
        assertEquals(DeviceValueState.SET, stateOf(k.status(wants, phone), DeviceValue.AUTO_ROTATE).state)
        k.enforce(wants, phone)
        assertFalse(phone.writes.any { it.startsWith("user_rotation") || it.startsWith("accelerometer") })
    }

    /** Settings that block every read until [release] is opened. */
    private class SlowAccess(val inner: DeviceValueAccess) : DeviceValueAccess by inner {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun read(table: SettingsTable, key: String): String? {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            return inner.read(table, key)
        }
    }

    private class Conditions(val access: DeviceValueAccess, var settings: DeviceSettings? = DeviceSettings.DEFAULTS) :
        DeviceValueConditions {
        @Volatile var owner = true

        @Volatile var paused = false

        /** Turns [paused] on the first time it is asked during a pass (maintenance starts while a pass runs). */
        @Volatile var pauseOnFirstWriteCheck = false
        private var checks = 0

        override fun isDeviceOwner() = owner
        override fun settings() = settings
        override fun paused(): Boolean {
            if (pauseOnFirstWriteCheck && checks++ == 1) paused = true
            return paused
        }
        override fun access() = access
    }

    @Test(timeout = 10_000)
    fun aSlowSettingsCallDelaysNeitherTheRequestNorTheStatus() {
        // The guard tick and HomeActivity.onCreate only request a pass (PolicyApplier.enforceAsOwner): the Binder calls
        // run on the runner's own thread, and the admin area's status never waits for that pass.
        val slow = SlowAccess(stockPhone())
        val k = keeper()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val runner = DeviceValueRunner(executor, k, Conditions(slow))
            val start = System.nanoTime()
            runner.request()
            assertTrue(slow.entered.await(5, TimeUnit.SECONDS))
            // A pass is stuck in a read: further requests and the status return at once.
            runner.request()
            runner.request()
            val status = k.status(deviceValueWants(defaults), stockPhone())
            val tookMillis = (System.nanoTime() - start) / 1_000_000
            assertTrue("request and status took $tookMillis ms", tookMillis < 2_000)
            assertEquals(DeviceValueState.DIFFERS, stateOf(status, DeviceValue.AUTO_ROTATE).state)
            slow.release.countDown()
        } finally {
            slow.release.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
        assertEquals("0", slow.inner.read(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION))
    }

    @Test
    fun theRunnerWritesOnlyAsDeviceOwnerWithSettingsAndOutsideMaintenance() {
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val k = keeper()
        val conditions = Conditions(phone)
        val runner = DeviceValueRunner({ it.run() }, k, conditions)
        conditions.owner = false
        runner.pass()
        conditions.owner = true
        conditions.settings = null
        runner.pass()
        assertEquals(emptyList<String>(), phone.writes)
        conditions.settings = defaults
        runner.pass()
        assertEquals(4, phone.writes.size)
        // Maintenance: changes by hand stay, and the blind write is done again afterwards.
        phone.writes.clear()
        conditions.paused = true
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION, "1")
        runner.pass()
        assertEquals(emptyList<String>(), phone.writes)
        conditions.paused = false
        runner.request()
        assertEquals(listOf("emergency_gesture_enabled=0", "accelerometer_rotation=0"), phone.writes)
        // Maintenance starting during a pass: asked again right before each write, so nothing after it.
        phone.writes.clear()
        phone.set(SettingsTable.SECURE, DeviceValueKeys.INCALL_POWER_BUTTON_BEHAVIOR, "1")
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.ACCELEROMETER_ROTATION, "1")
        conditions.pauseOnFirstWriteCheck = true
        runner.pass()
        assertEquals(emptyList<String>(), phone.writes)
    }

    @Test
    fun maintenanceForgetsTheBlindWriteAlsoWhileTheSettingsAreUnknown() {
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val conditions = Conditions(phone)
        val runner = DeviceValueRunner({ it.run() }, keeper(), conditions)
        runner.pass()
        assertEquals(1, phone.writes.count { it.startsWith("emergency") })
        // Maintenance while the settings cannot be read: still a pause, so the key is written again afterwards.
        conditions.paused = true
        conditions.settings = null
        runner.pass()
        conditions.paused = false
        conditions.settings = defaults
        runner.pass()
        assertEquals(2, phone.writes.count { it.startsWith("emergency") })
    }

    /** Calls [onFontRead] right before each read of the font size (the admin changes the settings mid-pass). */
    private class FontReadHook(val inner: DeviceValueAccess, val onFontRead: () -> Unit) : DeviceValueAccess by inner {
        override fun read(table: SettingsTable, key: String): String? {
            if (key == DeviceValueKeys.FONT_SCALE) onFontRead()
            return inner.read(table, key)
        }
    }

    @Test
    fun aPassNeverWritesAWantedValueThatWasChangedMeanwhile() {
        for (next in listOf(130, DeviceSettings.FONT_SCALE_NOT_MANAGED)) {
            val phone = stockPhone()
            lateinit var conditions: Conditions
            val access = FontReadHook(phone) { conditions.settings = defaults.copy(fontScalePercent = next) }
            conditions = Conditions(access, defaults.copy(fontScalePercent = 115))
            val runner = DeviceValueRunner({ it.run() }, keeper(), conditions)
            // The pass started with 115 %; the admin picks another size (or "not managed") while it runs.
            runner.pass()
            assertFalse("next=$next: ${phone.writes}", phone.writes.any { it.startsWith("font_scale") })
            assertEquals("1.0", phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
            // The pass queued by that change applies the new choice.
            runner.pass()
            val expected = if (next == DeviceSettings.FONT_SCALE_NOT_MANAGED) "1.0" else fontScaleText(next)
            assertEquals(expected, phone.get(SettingsTable.SYSTEM, DeviceValueKeys.FONT_SCALE))
            assertFalse(phone.writes.contains("font_scale=1.15"))
        }
    }

    @Test
    fun aProblemIsShownOnlyForTheWantedValueItWasRecordedFor() {
        val phone = stockPhone()
        phone.ignored += DeviceValueKeys.FONT_SCALE
        val k = keeper()
        val wants130 = deviceValueWants(defaults.copy(fontScalePercent = 130))
        k.enforce(wants130, phone)
        assertEquals(DeviceValueProblem.NOT_KEPT, stateOf(k.status(wants130, phone), DeviceValue.FONT_SCALE).problem)
        // Another size chosen, before the next pass: the problem of 130 % is not the one of 115 %.
        val wants115 = deviceValueWants(defaults.copy(fontScalePercent = 115))
        val status = stateOf(k.status(wants115, phone), DeviceValue.FONT_SCALE)
        assertEquals(DeviceValueState.DIFFERS, status.state)
        assertNull(status.problem)
    }

    @Test
    fun aFailedWriteOfOneOfTwoKeysIsAProblemOfTheValue() {
        // Only accelerometer_rotation differs and is refused: the problem is recorded for the whole wanted value.
        val phone = stockPhone()
        phone.set(SettingsTable.SYSTEM, DeviceValueKeys.USER_ROTATION, "0")
        phone.refused += DeviceValueKeys.ACCELEROMETER_ROTATION
        val k = keeper()
        val wants = deviceValueWants(defaults)
        k.enforce(wants, phone)
        assertEquals(listOf("accelerometer_rotation=0"), phone.writes.filter { it.startsWith("acc") })
        val status = stateOf(k.status(wants, phone), DeviceValue.AUTO_ROTATE)
        assertEquals(DeviceValueState.DIFFERS, status.state)
        assertEquals(DeviceValueProblem.WRITE_FAILED, status.problem)
    }

    @Test
    fun theSettingsDecideWhatIsManaged() {
        // Through the codec as the admin area and an import change it.
        val loose = SettingsCodec.decode(mapOf("schema_version" to "5", "keep_auto_rotate_off" to "false")).settings
        assertNull(deviceValueWants(loose).first { it.value == DeviceValue.AUTO_ROTATE }.targets)
        assertTrue(deviceValueWants(loose).first { it.value == DeviceValue.EMERGENCY_GESTURE }.managed)
    }

    /** Calls [onWrite] right after each write of [key] went through. */
    private class WriteHook(val inner: DeviceValueAccess, val key: String, val onWrite: () -> Unit) :
        DeviceValueAccess by inner {
        override fun write(table: SettingsTable, key: String, value: String): Boolean =
            inner.write(table, key, value).also { if (key == this.key) onWrite() }
    }

    @Test
    fun nothingIsWrittenOnceTheReleaseBegan() {
        // "Remove Device Owner" begins between the two keys of auto-rotate.
        val phone = stockPhone()
        val k = keeper()
        var stopped = false
        k.enforce(
            deviceValueWants(defaults),
            WriteHook(phone, DeviceValueKeys.USER_ROTATION) { stopped = k.stopWrites(1_000) },
        )
        assertTrue(stopped)
        assertTrue(phone.writes.contains("user_rotation=0"))
        assertFalse(phone.writes.any { it.startsWith("accelerometer_rotation") })
        // Nor in any later pass, until the release did not go through.
        phone.writes.clear()
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals(emptyList<String>(), phone.writes)
        k.releaseEnded(released = false)
        k.enforce(deviceValueWants(defaults), phone)
        assertTrue(phone.writes.contains("accelerometer_rotation=0"))
    }

    @Test
    fun theReleaseForgetsTheBlindWrite() {
        // A blind write of the old owner does not count after a release and a new owner.
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val k = keeper()
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals(1, phone.writes.count { it.startsWith("emergency") })
        k.stopWrites(1_000)
        k.releaseEnded(released = true)
        assertTrue(k.resumeWrites())
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals(2, phone.writes.count { it.startsWith("emergency") })
    }

    @Test
    fun aGainOfDeviceOwnerDuringTheReleaseDoesNotResumeTheWrites() {
        // A queued owner-gained broadcast runs while "Remove Device Owner" is under way.
        val phone = stockPhone()
        val k = keeper()
        k.stopWrites(1_000)
        assertFalse(k.resumeWrites())
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals(emptyList<String>(), phone.writes)
        // The release went through: still nothing; the app becomes Device Owner again: writes again.
        k.releaseEnded(released = true)
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals(emptyList<String>(), phone.writes)
        assertTrue(k.resumeWrites())
        k.enforce(deviceValueWants(defaults), phone)
        assertTrue(phone.writes.contains("accelerometer_rotation=0"))
    }

    @Test
    fun aReleaseThatDidNotGoThroughResumesTheWrites() {
        // No state in which writes stay stopped while the app is Device Owner.
        val phone = stockPhone()
        val k = keeper()
        k.stopWrites(1_000)
        k.releaseEnded(released = false)
        assertFalse(k.resumeWrites())
        k.enforce(deviceValueWants(defaults), phone)
        assertTrue(phone.writes.contains("accelerometer_rotation=0"))
    }

    @Test
    fun aResumeWhileWritingForgetsNothing() {
        // Every enforce as Device Owner resumes: while nothing was stopped that changes nothing.
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val k = keeper()
        k.enforce(deviceValueWants(defaults), phone)
        assertFalse(k.resumeWrites())
        k.enforce(deviceValueWants(defaults), phone)
        assertEquals(1, phone.writes.count { it.startsWith("emergency") })
    }

    @Test
    fun stopWritesWaitsForAWriteOnAnotherThread() {
        // The release thread waits for a write in flight on the device
        // values thread, at most as long as asked.
        val phone = stockPhone()
        val k = keeper()
        val writing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val worker = Thread {
            k.enforce(
                deviceValueWants(defaults),
                WriteHook(phone, DeviceValueKeys.USER_ROTATION) {
                    writing.countDown()
                    finish.await()
                },
            )
        }
        worker.start()
        assertTrue(writing.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(k.stopWrites(100))
        finish.countDown()
        worker.join(5_000)
        assertTrue(k.stopWrites(1_000))
        assertFalse(phone.writes.any { it.startsWith("accelerometer_rotation") })
    }

    @Test
    fun aPassWithoutDeviceOwnerForgetsTheBlindWrite() {
        // Owner removed with dpm and given again in the same process.
        val phone = stockPhone()
        phone.unreadable += DeviceValueKeys.EMERGENCY_GESTURE_ENABLED
        val conditions = Conditions(phone)
        val runner = DeviceValueRunner({ it.run() }, keeper(), conditions)
        runner.pass()
        conditions.owner = false
        runner.pass()
        conditions.owner = true
        runner.pass()
        assertEquals(2, phone.writes.count { it.startsWith("emergency") })
    }

    @Test
    fun maintenanceStartingBetweenTwoKeysStopsTheSecond() {
        val phone = stockPhone()
        val k = keeper()
        var paused = false
        k.enforce(deviceValueWants(defaults), WriteHook(phone, DeviceValueKeys.USER_ROTATION) { paused = true }) {
            !paused
        }
        assertTrue(phone.writes.contains("user_rotation=0"))
        assertFalse(phone.writes.any { it.startsWith("accelerometer_rotation") })
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
