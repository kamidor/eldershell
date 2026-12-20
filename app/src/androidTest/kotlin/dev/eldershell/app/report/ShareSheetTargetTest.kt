package dev.eldershell.app.report

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The share sheet target with the real FileProvider; the chooser is captured, never started. */
@RunWith(AndroidJUnit4::class)
class ShareSheetTargetTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val report = Report(
        subject = "subject",
        status = "ElderShell report v1\n",
        eventsSource = "archive",
        eventLines = listOf("#1 18.12.2026 10:00:00 boot=12 up=0:01:01 BOOT x1 locked"),
        createdWallMillis = 0,
        highestSeq = 1,
    )

    @Test(timeout = 10_000)
    fun sendsOnlyWithAPersonAtThePhone() = runBlocking {
        assertEquals(
            SendResult.HeldBack("needs_person"),
            ShareSheetTarget(context).send(report, AutomaticSession),
        )
    }

    @Test(timeout = 10_000)
    fun oneFileReplacedEachTimeAndRemovedAtStart() = runBlocking {
        val opened = mutableListOf<Intent>()
        val target = ReportTargets.forShareButton(ReportTargets.all(context.applicationContext))!!
        assertEquals(SendResult.Ok, target.send(report, ManualSession { opened += it; true }))
        assertEquals(SendResult.Ok, target.send(report, ManualSession { opened += it; true }))
        val dir = File(context.cacheDir, "reports")
        assertEquals(listOf(CacheReportFiles.FILE_NAME), dir.list()!!.toList())
        CacheReportFiles.deleteAll(context)
        assertEquals(0, dir.list()!!.size)
        assertEquals(SendResult.RetryLater("start_failed"), target.send(report, ManualSession { false }))
    }

    @Test(timeout = 10_000)
    fun theStartCleanupKeepsAFileTheReceivingAppMayStillRead() = runBlocking {
        val target = ShareSheetTarget(context)
        assertEquals(SendResult.Ok, target.send(report, ManualSession { true }))
        val file = File(File(context.cacheDir, "reports"), CacheReportFiles.FILE_NAME)
        CacheReportFiles.deleteOlderThan(context, 10 * 60_000L)
        assertTrue(file.exists())
        assertTrue(file.setLastModified(System.currentTimeMillis() - 11 * 60_000L))
        CacheReportFiles.deleteOlderThan(context, 10 * 60_000L)
        assertFalse(file.exists())
    }

    @Test(timeout = 10_000)
    fun withoutAFileTheReportGoesAsText() = runBlocking {
        val opened = mutableListOf<Intent>()
        val target = ShareSheetTarget(
            context,
            files = object : ReportFileStore {
                override fun write(text: String): String? = null
            },
        )
        assertEquals(SendResult.Ok, target.send(report, ManualSession { opened += it; true }))
        val send = opened.single().getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertNull(send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java))
        assertTrue(send.getStringExtra(Intent.EXTRA_TEXT)!!.contains("#1 18.12.2026"))
        assertEquals(0, send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
