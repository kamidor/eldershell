package dev.eldershell.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Tripwire: the screens the elderly person sees (home screen, contact list, dialler, call confirmation, PIN entry)
 * know nothing of the reports. Everything of the Telegram target lives in the PIN-protected admin area
 * ([ReportSection]); its status reaches only the admin area's "Device status" card.
 */
class SeniorScreensReportSourceTest {
    @Test
    fun seniorScreensDoNotReferToReports() {
        val dir = listOf("src/main/kotlin/dev/eldershell/app/ui", "app/src/main/kotlin/dev/eldershell/app/ui")
            .map(::File).firstOrNull { it.isDirectory } ?: error("ui sources not found")
        val found = SENIOR_SCREENS.flatMap { name ->
            val text = File(dir, name).readText()
            FORBIDDEN.filter { text.contains(it, ignoreCase = true) }.map { "$name: $it" }
        }
        assertEquals(emptyList<String>(), found)
    }

    private companion object {
        val SENIOR_SCREENS = listOf(
            "HomeScreen.kt",
            "AllContactsScreen.kt",
            "DialPadScreen.kt",
            "ConfirmCallDialog.kt",
            "PinScreen.kt",
        )
        val FORBIDDEN = listOf("telegram", "ReportSection", "statusEntries", "statusSummary", "report.ReportWork")
    }
}
