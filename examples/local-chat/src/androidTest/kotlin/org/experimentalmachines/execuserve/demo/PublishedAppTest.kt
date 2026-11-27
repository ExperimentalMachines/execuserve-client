package org.experimentalmachines.execuserve.demo

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.StaleObjectException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Uses the installed application's actual controls against the real server and model. */
@RunWith(AndroidJUnit4::class)
class PublishedAppTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = "org.experimentalmachines.execuserve.demo"
    private fun field(name: String) = device.findObject(By.desc(name)) ?: error("Missing control: " + name)
    private fun currentStatus() = device.findObject(By.desc("status"))?.text.orEmpty()
    private fun waitFor(timeout: Long = 90000, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < until) {
            try { if (condition()) return } catch (_: StaleObjectException) { /* Activity transition. */ }
            SystemClock.sleep(50)
        }
        fail("Timed out; status=" + device.findObject(By.desc("status"))?.text)
    }
    private fun shot(name: String) {
        val root = File(instrumentation.targetContext.getExternalFilesDir(null), "verification").apply { mkdirs() }
        assertTrue(device.takeScreenshot(File(root, name + ".png")))
    }
    private fun check(name: String) { Log.i("PublishedAppTest", "PASS " + name) }
    private fun prompt(text: String) { field("prompt").text = text }

    @Test
    fun realAppUsesPublishedClient() {
        // A live token stream keeps the UI busy; don't wait ten seconds for it to be idle.
        Configurator.getInstance().setWaitForIdleTimeout(100)
        val key = InstrumentationRegistry.getArguments().getString("execuserveKey") ?: error("Missing test key")
        val context = instrumentation.targetContext
        val launch = context.packageManager.getLaunchIntentForPackage(app)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(launch)
        assertTrue(device.wait(Until.hasObject(By.desc("api_key")), 15000))
        assertEquals("ExecuServe is installed", field("status").text)
        field("api_key").text = key
        check("discovery")

        field("start").click()
        assertTrue(device.wait(Until.hasObject(By.text("Start ExecuServe?")), 15000))
        shot("02-confirmation")
        device.findObject(By.text("Cancel")).click()
        waitFor { currentStatus().startsWith("Start cancelled") }
        check("startup-declined")
        field("start").click()
        assertTrue(device.wait(Until.hasObject(By.text("Start ExecuServe?")), 15000))
        device.findObject(By.text("Start")).click()
        waitFor { currentStatus().contains("running. Ready") }
        shot("03-started")
        check("startup-approved")

        prompt("What is the capital of France? Answer in one word.")
        field("send").click()
        waitFor { currentStatus().startsWith("Answered by") }
        assertTrue(field("answer").text.contains("Paris"))
        assertTrue(field("metrics").text.contains("First token"))
        shot("04-paris")
        check("streamed-answer")

        prompt("And of Japan? Answer in one word.")
        field("send").click()
        waitFor { currentStatus().startsWith("Answered by") }
        assertTrue(field("answer").text.contains("Tokyo"))
        val cached = Regex("Cached (\\d+)").find(field("metrics").text)?.groupValues?.get(1)?.toInt() ?: 0
        assertTrue("Expected cache reuse in a follow-up", cached > 0)
        shot("05-follow-up")
        check("follow-up-and-cache")

        field("new_conversation").click()
        prompt("Count from 1 to 1000, separated by commas.")
        field("send").click()
        waitFor { currentStatus() == "Streaming…" && field("answer").text.isNotBlank() }
        field("stop").click()
        waitFor { currentStatus().startsWith("Stopped.") }
        assertTrue(field("answer").text.isNotBlank())
        shot("06-cancelled")
        check("cancel-during-stream")

        field("api_key").text = "deliberately-invalid-key"
        prompt("What is the capital of France? Answer in one word.")
        field("send").click()
        waitFor { currentStatus() == "ExecuServe: invalid_api_key" }
        shot("07-invalid-key")
        check("invalid-key-error")

        field("api_key").text = key
        field("send").click()
        waitFor { currentStatus().startsWith("Answered by") }
        assertTrue(field("answer").text.contains("Paris"))
        shot("08-recovered")
        check("recovery-after-errors")
    }
}
