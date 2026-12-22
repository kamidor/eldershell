package dev.eldershell.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The order of [ElderShellApp.onCreate], read from its source: what must come before what. */
class StartOrderTest {
    private val body: String = run {
        val candidates = listOf("src/main/kotlin/dev/eldershell/app", "app/src/main/kotlin/dev/eldershell/app")
        val root = candidates.map(::File).firstOrNull { it.isDirectory } ?: error("main sources not found")
        val text = File(root, "ElderShellApp.kt").readText()
        text.substringAfter("override fun onCreate()").substringBefore("\n    }\n")
    }

    private fun at(call: String): Int = body.indexOf(call).also { assertTrue("$call not in onCreate", it >= 0) }

    @Test
    fun theCrashRecorderIsInstalledBeforeAnyBackgroundWork() {
        // A crash on a background thread started here must reach the crash recorder.
        val recorder = at("installCrashRecorder(this)")
        assertTrue(at("crashGuard(this)") < recorder)
        for (work in listOf(
            "Events.startArchive(",
            "OldAppPolicyCleanup.request(",
            "DeviceSettingsStore.preload(",
            "afterSettingsLoaded()",
            "DebugHooks.install(",
            "CallQuietObserver.ensure(",
            "CacheReportFiles.deleteLater(",
            "UpdateWork.onProcessStart(",
            "ReportWork.onProcessStart(",
            "ProcessExitWork.recordLater(",
        )) {
            assertTrue("$work before the crash recorder", recorder < at(work))
        }
    }

    @Test
    fun earlierExitsAreRecordedAfterTheReportStartHook() {
        // An important entry asks the automatic report for a check, which does nothing before its start hook.
        assertTrue(at("ReportWork.onProcessStart(") < at("ProcessExitWork.recordLater("))
    }

    @Test
    fun theUpdateJobFollowsTheSettingsOnceTheyAreLoaded() {
        // A start that could not read the settings left the update job's network requirement as it was.
        val root = listOf("src/main/kotlin/dev/eldershell/app", "app/src/main/kotlin/dev/eldershell/app")
            .map(::File).first { it.isDirectory }
        val after = File(root, "ElderShellApp.kt").readText()
            .substringAfter("private fun afterSettingsLoaded()").substringBefore("\n    }\n")
        assertTrue(after.indexOf("store.flow.first") < after.indexOf("UpdateWork.sync(this@ElderShellApp)"))
        assertTrue(after.indexOf("store.flow.first") >= 0)
        // The automatic report's jobs follow the loaded switch the same way, inside the coroutine that waits for it.
        val launched = after.substringAfter("launch {", "").substringBefore("\n            }\n")
        val loaded = launched.indexOf("store.flow.first")
        assertTrue("settings wait not in the launch body", loaded >= 0)
        assertTrue(loaded < launched.indexOf("ReportWork.settingsChanged(this@ElderShellApp)"))
    }
}
