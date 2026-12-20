package dev.eldershell.app.update

/** What the automatic end of the crash-loop escape looks at; null wherever a value cannot be read. */
data class EscapeAutoEndInputs(
    val escaped: Boolean?,
    /** The version that crashed when the escape fired (recorded with it); null if none is recorded. */
    val escapeVersion: Long?,
    /** The installed (running) version. */
    val installed: Long,
    /** The version whose probation is stored: only set for a version this app installed itself. */
    val probationCode: Long?,
    val probationCrashes: Long?,
    val bad: List<Long>,
    /** Where the probation period stands ([UpdateProbation.period], the probation's own rule). */
    val probationPeriod: ProbationPeriod,
    /** The version the escape last ended automatically for; null if never. */
    val lastAutoEndTo: Long?,
    /** The highest version that ever had an uncaught crash ([Updater.CRASHED_VERSION]); null if none is recorded. */
    val crashedVersion: Long?,
    /** The per-device settings can be read (the night window, and the restrictions that would come back). */
    val settingsReadable: Boolean,
    /** Device Owner, maintenance, calls, screen and time of day, as the install conditions read them. */
    val gate: GateInputs,
)

/**
 * Whether the crash-loop escape may end by itself. Only when the escape recorded the crashing version, a strictly
 * higher version was installed by the self-update afterwards and passed its whole probation (48 h, measured within one
 * boot) without a single counted crash, has never crashed at all (also not after its probation), and is not marked
 * bad; and only when nobody is using the phone: Device Owner (no "Remove Device Owner" under way), readable settings,
 * no maintenance mode, no call and none
 * within the call quiet time, the screen off and the night window of the updates. A version ends the escape at most
 * once. If it crashes into the escape again, the escape records that version, so the next automatic end needs a still
 * higher version with a clean probation of its own: no loop. Plain Kotlin.
 *
 * The 48 h while escaped do not exercise the home screen or the restrictions (another launcher is in front, the
 * restrictions are off): a bug there shows only after this end and makes the escape fire again, at most once per
 * version, and only if it is an uncaught Kotlin/Java crash.
 */
object EscapeAutoEnd {
    /** Null if the escape may end now, else the reason it stays. */
    fun decide(i: EscapeAutoEndInputs): String? = when {
        i.escaped != true -> "not_escaped"
        i.escapeVersion == null -> "no_version_recorded"
        i.installed <= i.escapeVersion -> "not_higher"
        i.probationCode != i.installed -> "not_self_installed"
        i.installed in i.bad -> "bad"
        i.probationCrashes != 0L -> "crashed"
        // Every crash is recorded, so an escape always has a record; none (or an unreadable one) is not trusted.
        i.crashedVersion == null -> "crash_record_missing"
        i.crashedVersion >= i.installed -> "crashed"
        // Only a whole period measured within one boot counts; after a reboot the wall clock may be wrong.
        i.probationPeriod != ProbationPeriod.OVER_IN_ONE_BOOT -> "probation_not_over"
        i.lastAutoEndTo == i.installed -> "ended_once_already"
        !i.settingsReadable -> "settings_unreadable"
        // "Remove Device Owner" under way counts as no Device Owner: the restrictions must not come back meanwhile.
        i.gate.deviceOwner != true || i.gate.releasingDeviceOwner != false -> "not_device_owner"
        i.gate.maintenance != false -> "maintenance"
        UpdateGate.callProblem(i.gate) != null -> UpdateGate.callProblem(i.gate)
        i.gate.screenOn != false -> "screen_on"
        i.gate.localMinuteOfDay == null || !i.gate.window.contains(i.gate.localMinuteOfDay) -> "outside_window"
        else -> null
    }
}

/**
 * What follows a change of the crash-loop escape outside its own job. The escape-end job ([EscapeEndScheduler]) is
 * kept only while the escape is on. After an automatic end the volume guard is started: its tick re-applies the core
 * policy, so a part that failed in the end's re-apply (the home app, a restriction) is retried within seconds, also
 * when the guard was not running during the escape.
 */
object EscapeFollowUp {
    interface Effects {
        fun syncJob(escaped: Boolean)

        fun startGuard(reason: String)
    }

    fun afterAutoEnd(effects: Effects) {
        effects.syncJob(false)
        effects.startGuard("escape auto end")
    }

    /** "Turn restrictions back on": the job goes unless the escape is still marked (the end was not stored). */
    fun afterManualEnd(stillEscaped: Boolean, effects: Effects) = effects.syncJob(stillEscaped)

    /**
     * Whether the escape-end job is kept: while the escape is on, unless the app is definitely no longer Device
     * Owner ([owner] false; an escape flag left over after "Remove Device Owner" has nothing to end). An owner state
     * that could not be read (null) keeps it.
     */
    fun jobWanted(escaped: Boolean, owner: Boolean?): Boolean = escaped && owner != false

    /** Device Owner given up: nothing is left to end. */
    fun afterRelease(released: Boolean, effects: Effects) {
        if (released) effects.syncJob(false)
    }
}
