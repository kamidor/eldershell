package dev.eldershell.app.guard

import dev.eldershell.app.guard.GuardAction.LiftDnd
import dev.eldershell.app.guard.GuardAction.RaiseVolume
import dev.eldershell.app.guard.GuardAction.RingerNormal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeDecisionTest {
    // Pixel emulator (Android 15): ring and notification have 7 steps.
    private val ok = AudioSnapshot(
        ringVolume = 5,
        ringMax = 7,
        notificationVolume = 5,
        notificationMax = 7,
        ringerMode = RingerMode.NORMAL,
        interruptionFilter = InterruptionFilter.ALL,
        callActive = false,
    )

    private fun decide(s: AudioSnapshot) = VolumeDecision.decide(s, 70, 70)

    @Test
    fun minimumRoundsUp() {
        assertEquals(5, VolumeDecision.minimumIndex(70, 7)) // 4.9
        assertEquals(11, VolumeDecision.minimumIndex(70, 15)) // 10.5
        assertEquals(7, VolumeDecision.minimumIndex(100, 7))
        assertEquals(1, VolumeDecision.minimumIndex(1, 15)) // 0.15
        assertEquals(3, VolumeDecision.minimumIndex(20, 15)) // exactly 3.0: no overshoot
    }

    @Test
    fun minimumClampsOddInput() {
        assertEquals(0, VolumeDecision.minimumIndex(70, 0))
        assertEquals(0, VolumeDecision.minimumIndex(70, -1))
        assertEquals(0, VolumeDecision.minimumIndex(0, 7))
        assertEquals(0, VolumeDecision.minimumIndex(-5, 7))
        assertEquals(7, VolumeDecision.minimumIndex(150, 7))
    }

    @Test
    fun nothingToDo() {
        assertEquals(emptyList<GuardAction>(), decide(ok))
    }

    @Test
    fun raisesLowVolumes() {
        assertEquals(
            listOf(RaiseVolume(GuardStream.RING, 5), RaiseVolume(GuardStream.NOTIFICATION, 5)),
            decide(ok.copy(ringVolume = 1, notificationVolume = 4)),
        )
    }

    @Test
    fun fifteenStepStream() {
        val s = ok.copy(ringVolume = 10, ringMax = 15, notificationVolume = 11, notificationMax = 15)
        assertEquals(listOf(RaiseVolume(GuardStream.RING, 11)), decide(s))
    }

    @Test
    fun neverLowers() {
        assertEquals(emptyList<GuardAction>(), decide(ok.copy(ringVolume = 7, notificationVolume = 6)))
    }

    @Test
    fun maxZeroMeansNoMinimum() {
        assertEquals(
            emptyList<GuardAction>(),
            decide(ok.copy(ringVolume = 0, ringMax = 0, notificationVolume = 0, notificationMax = 0)),
        )
    }

    @Test
    fun silentAndVibrateGoBackToNormalBeforeVolumes() {
        // Muted streams report 0 while silent or vibrate.
        val silent = ok.copy(ringerMode = RingerMode.SILENT, ringVolume = 0, notificationVolume = 0)
        assertEquals(
            listOf(RingerNormal, RaiseVolume(GuardStream.RING, 5), RaiseVolume(GuardStream.NOTIFICATION, 5)),
            decide(silent),
        )
        assertEquals(listOf(RingerNormal), decide(ok.copy(ringerMode = RingerMode.VIBRATE)))
    }

    @Test
    fun ringerComesFirstAndDndHasItsOwnAction() {
        // During priority DND the ringer reads SILENT.
        val dnd =
            ok.copy(interruptionFilter = InterruptionFilter.PRIORITY, ringerMode = RingerMode.SILENT, ringVolume = 0)
        assertEquals(listOf(RingerNormal, LiftDnd, RaiseVolume(GuardStream.RING, 5)), decide(dnd))
        // Lifted even if the ringer reads NORMAL.
        assertEquals(listOf(LiftDnd), decide(ok.copy(interruptionFilter = InterruptionFilter.PRIORITY)))
    }

    @Test
    fun nothingDuringACall() {
        val bad =
            ok.copy(
                ringVolume = 0,
                ringerMode = RingerMode.SILENT,
                interruptionFilter = InterruptionFilter.PRIORITY,
                callActive = true,
            )
        assertEquals(emptyList<GuardAction>(), decide(bad))
    }

    @Test
    fun separateMinimums() {
        assertEquals(
            listOf(RaiseVolume(GuardStream.NOTIFICATION, 7)),
            VolumeDecision.decide(ok, minRingPercent = 50, minNotificationPercent = 100),
        )
    }

    @Test
    fun everyDndFilterIsLiftedButUnknownIsNot() {
        for (f in listOf(InterruptionFilter.PRIORITY, InterruptionFilter.ALARMS, InterruptionFilter.NONE)) {
            assertEquals(listOf(LiftDnd), decide(ok.copy(interruptionFilter = f)))
        }
        assertEquals(emptyList<GuardAction>(), decide(ok.copy(interruptionFilter = InterruptionFilter.UNKNOWN)))
    }

    @Test
    fun liftCountsOnlyWithFilterAll() {
        assertTrue(VolumeDecision.isDone(LiftDnd, ok))
        assertFalse(VolumeDecision.isDone(LiftDnd, ok.copy(interruptionFilter = InterruptionFilter.PRIORITY)))
        // Unreadable afterwards is not proof of success.
        assertFalse(VolumeDecision.isDone(LiftDnd, ok.copy(interruptionFilter = InterruptionFilter.UNKNOWN)))
    }

    @Test
    fun ringerCountsOnlyWhenNormal() {
        assertTrue(VolumeDecision.isDone(RingerNormal, ok))
        assertFalse(VolumeDecision.isDone(RingerNormal, ok.copy(ringerMode = RingerMode.SILENT)))
        assertFalse(VolumeDecision.isDone(RingerNormal, ok.copy(ringerMode = RingerMode.VIBRATE)))
    }

    @Test
    fun volumeCountsOnlyAtOrAboveTheMinimum() {
        val raiseRing = RaiseVolume(GuardStream.RING, 5)
        assertTrue(VolumeDecision.isDone(raiseRing, ok))
        assertTrue(VolumeDecision.isDone(raiseRing, ok.copy(ringVolume = 7)))
        assertFalse(VolumeDecision.isDone(raiseRing, ok.copy(ringVolume = 4)))
        val raiseNotification = RaiseVolume(GuardStream.NOTIFICATION, 11)
        assertFalse(VolumeDecision.isDone(raiseNotification, ok.copy(notificationVolume = 10, notificationMax = 15)))
        assertTrue(VolumeDecision.isDone(raiseNotification, ok.copy(notificationVolume = 11, notificationMax = 15)))
    }

    @Test
    fun onlyRelevantSettingsKeysTrigger() {
        assertTrue(VolumeDecision.isRelevantSettingsKey(null))
        assertTrue(VolumeDecision.isRelevantSettingsKey("volume_ring_speaker"))
        assertTrue(VolumeDecision.isRelevantSettingsKey("volume_notification_speaker"))
        assertTrue(VolumeDecision.isRelevantSettingsKey("mode_ringer_streams_affected"))
        assertTrue(VolumeDecision.isRelevantSettingsKey("zen_mode"))
        assertFalse(VolumeDecision.isRelevantSettingsKey("screen_brightness"))
        assertFalse(VolumeDecision.isRelevantSettingsKey("font_scale"))
        assertFalse(VolumeDecision.isRelevantSettingsKey("volume_music_speaker"))
        assertFalse(VolumeDecision.isRelevantSettingsKey("volume_alarm_speaker"))
    }

    /**
     * Mirrors VolumeGuardService.perform on a mutable snapshot. [stockDnd]: setting the ringer to normal also lifts
     * DND (stock Android 15, targetSdk 36); false is HyperOS, where DND stays. setInterruptionFilter never lifts user
     * DND at targetSdk 36. [ringerThrows]: setRingerMode throws (no notification policy access).
     */
    private class FakeAudio(var state: AudioSnapshot, val stockDnd: Boolean, val ringerThrows: Boolean = false) {
        val performed = mutableListOf<String>()

        private fun setRingerNormal() {
            if (ringerThrows) throw SecurityException("no policy access")
            state = state.copy(ringerMode = RingerMode.NORMAL)
            if (stockDnd) state = state.copy(interruptionFilter = InterruptionFilter.ALL)
        }

        fun perform(action: GuardAction) {
            performed += action.id
            when (action) {
                // Like the service: the ringer first, then setInterruptionFilter (no effect), then rethrow.
                LiftDnd -> setRingerNormal()
                RingerNormal -> setRingerNormal()
                is RaiseVolume -> state = when (action.stream) {
                    GuardStream.RING -> state.copy(ringVolume = action.atLeast)
                    GuardStream.NOTIFICATION -> state.copy(notificationVolume = action.atLeast)
                }
            }
        }
    }

    private fun run(audio: FakeAudio) = runCorrections(decide(audio.state), { audio.state }, audio::perform)

    private val dndSilentLow = ok.copy(
        interruptionFilter = InterruptionFilter.PRIORITY,
        ringerMode = RingerMode.SILENT,
        ringVolume = 0,
        notificationVolume = 0,
    )

    @Test
    fun dndThatStaysDoesNotBlockRingerAndVolumes() {
        // HyperOS: the ringer goes back to normal, DND stays. The ringer correction is recorded.
        val audio = FakeAudio(dndSilentLow, stockDnd = false)
        val result = run(audio)
        assertEquals(listOf("ringer", "dnd", "ring", "notification"), audio.performed)
        assertEquals(listOf("ringer", "ring", "notification"), result.applied)
        assertEquals(listOf("dnd"), result.failed)
        assertEquals(RingerMode.NORMAL, audio.state.ringerMode)
        assertEquals(5, audio.state.ringVolume)
        assertEquals(5, audio.state.notificationVolume)
    }

    @Test
    fun ringerIsRecordedWhenVolumesNeedNothing() {
        // HyperOS, volumes fine: the only success is the ringer, and it must not disappear behind the DND failure.
        val audio =
            FakeAudio(
                ok.copy(interruptionFilter = InterruptionFilter.PRIORITY, ringerMode = RingerMode.VIBRATE),
                stockDnd = false,
            )
        val result = run(audio)
        assertEquals(listOf("ringer"), result.applied)
        assertEquals(listOf("dnd"), result.failed)
    }

    @Test
    fun throwingRingerAndDndDoNotBlockVolumes() {
        val audio = FakeAudio(dndSilentLow, stockDnd = false, ringerThrows = true)
        val result = run(audio)
        assertEquals(listOf("ring", "notification"), result.applied)
        assertEquals(listOf("ringer:SecurityException", "dnd:SecurityException"), result.failed)
        assertEquals(2, result.errors.size)
    }

    @Test
    fun dndWithNormalRingerStillCorrectsVolumes() {
        // HyperOS: DND and ringer are independent; DND on with the ringer NORMAL.
        val audio =
            FakeAudio(ok.copy(interruptionFilter = InterruptionFilter.PRIORITY, ringVolume = 1), stockDnd = false)
        val result = run(audio)
        assertEquals(listOf("ring"), result.applied)
        assertEquals(listOf("dnd"), result.failed)
    }

    @Test
    fun stockDndLiftedByTheRingerCountsAsApplied() {
        // Stock Android 15: the ringer action lifts DND too, so LiftDnd is not run again but is credited.
        val audio = FakeAudio(dndSilentLow, stockDnd = true)
        val result = run(audio)
        assertEquals(listOf("ringer", "ring", "notification"), audio.performed)
        assertEquals(listOf("ringer", "dnd", "ring", "notification"), result.applied)
        assertEquals(emptyList<String>(), result.failed)
    }

    @Test
    fun alreadyDoneAtTheStartIsNotCredited() {
        val result = runCorrections(listOf(RingerNormal, RaiseVolume(GuardStream.RING, 5)), { ok }) {}
        assertEquals(emptyList<String>(), result.applied)
        assertEquals(emptyList<String>(), result.failed)
    }

    @Test
    fun unreadableStateCountsAsFailedAndNeverThrows() {
        val result = runCorrections(listOf(RingerNormal, RaiseVolume(GuardStream.RING, 5)), { error("audio gone") }) {}
        assertEquals(emptyList<String>(), result.applied)
        assertEquals(listOf("ringer", "ring"), result.failed)
    }
}

class GuardActionsTest {
    private val quiet = AudioSnapshot(
        ringVolume = 3,
        ringMax = 7,
        notificationVolume = 3,
        notificationMax = 7,
        ringerMode = RingerMode.NORMAL,
        interruptionFilter = InterruptionFilter.ALL,
        callActive = false,
    )
    private val defaults = dev.eldershell.app.settings.DeviceSettings.DEFAULTS

    @Test
    fun defaultsRaiseToSeventyPercent() {
        assertEquals(
            listOf(RaiseVolume(GuardStream.RING, 5), RaiseVolume(GuardStream.NOTIFICATION, 5)),
            guardActions(quiet, defaults),
        )
    }

    @Test
    fun aChangedSettingIsUsed() {
        // 40 % of 7 is 2.8, so 3: nothing to raise any more.
        assertEquals(
            emptyList<GuardAction>(),
            guardActions(quiet, defaults.copy(minRingPercent = 40, minNotificationPercent = 40)),
        )
        assertEquals(
            listOf(RaiseVolume(GuardStream.RING, 7)),
            guardActions(quiet, defaults.copy(minRingPercent = 100, minNotificationPercent = 40)),
        )
    }

    @Test
    fun notLoadedStillProtectsWithTheLowestMinimum() {
        // 30 % of 7 is 2.1, so 3: a muted, silent phone is still brought back before the settings are loaded.
        val silent = quiet.copy(ringVolume = 0, notificationVolume = 1, ringerMode = RingerMode.SILENT)
        assertEquals(
            listOf(
                GuardAction.RingerNormal,
                RaiseVolume(GuardStream.RING, 3),
                RaiseVolume(GuardStream.NOTIFICATION, 3),
            ),
            guardActions(silent, null),
        )
        // Above the lowest minimum nothing is lowered or raised: the loaded settings decide that.
        assertEquals(emptyList<GuardAction>(), guardActions(quiet, null))
    }
}
