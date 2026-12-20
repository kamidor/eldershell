package dev.eldershell.app.ui

import dev.eldershell.app.net.NetworkUse
import dev.eldershell.app.update.UpdateGate
import dev.eldershell.app.update.Updater
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every reason id that holds an update back has a text in the admin area, never the raw
 * id. The ids are collected from the install conditions (`UpdateGate`) and the updater's own holds.
 */
class BlockReasonTextTest {
    @Test
    fun everyBlockingReasonHasAText() {
        val roots = listOf("src/main/kotlin/dev/eldershell/app", "app/src/main/kotlin/dev/eldershell/app")
        val root = roots.map(::File).first { it.isDirectory }
        val gate = File(root, "update/UpdateGate.kt").readText()
        // `-> "id"`, `else "id"` and an id alone on its line (the end of a longer condition).
        val ids = Regex("""(?:-> |else |^\s+)"([a-z_]+)"\s*$""", RegexOption.MULTILINE).findAll(gate)
            .map { it.groupValues[1] }.toSet() +
            Regex("""blocked\("([a-z_]+)"\)""").findAll(File(root, "update/Updater.kt").readText())
                .map { it.groupValues[1] } +
            listOf(
                UpdateGate.CALL_UNKNOWN,
                Updater.CANCELLED,
                Updater.NOT_DEVICE_OWNER,
                NetworkUse.WAITS_FOR_UNMETERED,
                NetworkUse.NO_NETWORK,
            )
        assertTrue("ids: $ids", ids.size >= 16 && "call_recent" in ids && "battery_low" in ids)
        for (id in ids) assertNotNull(id, blockReasonText(id))
    }
}
