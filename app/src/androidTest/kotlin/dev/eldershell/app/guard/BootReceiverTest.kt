package dev.eldershell.app.guard

import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * The boot receiver's wiring on the UI test emulator: what it ignores is ignored without a throw. The three actions it
 * handles are not sent here: they start the guard service and the uninstall sweep and need a real broadcast's
 * asynchronous result (the acceptance script's reboot and update checks run them). The request and steps they use
 * are in the JVM test PolicyStepsTest.
 */
@RunWith(AndroidJUnit4::class)
class BootReceiverTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun anIntentWithoutAnActionOrWithAnotherActionIsIgnored() {
        val ignored = listOf(
            Intent(),
            Intent(""),
            Intent("not.an.action"),
            Intent("android.intent.action.QUICKBOOT_POWERON"),
            Intent(Intent.ACTION_SCREEN_ON),
            Intent(Intent.ACTION_BOOT_COMPLETED.lowercase()),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).putExtra("extra", Bundle()),
            Intent("not.an.action").putExtra("bad", ByteArray(0)).setPackage("nobody"),
        )
        for (intent in ignored) BootReceiver().onReceive(app, intent)
    }

    @Test
    fun theReceiverWorksWithTheSystemsOwnContextOfTheProcess() {
        // The receiver takes the application context when there is one, and the given one otherwise.
        BootReceiver().onReceive(app.applicationContext, Intent("not.an.action"))
        BootReceiver().onReceive(app, Intent())
    }
}
