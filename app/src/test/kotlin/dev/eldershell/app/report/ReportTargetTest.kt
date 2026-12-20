package dev.eldershell.app.report

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ReportTargetTest {
    /** A target without notices refuses one for this request only; it does not need setting up again. */
    @Test
    fun aNoticeToATargetWithoutNoticesIsRejected() = runBlocking {
        val target = object : ReportTarget {
            override val id = "plain"
            override val needsNetwork = false
            override val manualOnly = false
            override val storesLocally = emptyList<String>()
            override suspend fun isConfigured() = true
            override suspend fun send(report: Report, session: SendSession): SendResult = SendResult.Ok
        }
        assertEquals(false, target.supportsNotices)
        assertEquals(
            SendResult.Rejected("unsupported"),
            target.sendNotice(ReportNotice(ReportNotice.Kind.TEST, "x"), AutomaticSession),
        )
    }
}
