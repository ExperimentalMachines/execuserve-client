package org.experimentalmachines.execuserve.sample

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import org.experimentalmachines.execuserve.client.ExecuServe
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [org.experimentalmachines.execuserve.client.StartExecuServe] end to end: the sample asks,
 * ExecuServe shows its confirmation, the test taps Start as the person would, and the sample
 * gets the address back. Run with ExecuServe stopped and `-e startFlow true`; the host stops
 * it first (its service is guarded by DUMP, which only the shell holds).
 */
@RunWith(AndroidJUnit4::class)
class StartFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Test
    fun askingToStartShowsExecuServesConfirmationAndReturnsTheAddress() {
        assumeTrue("run with -e startFlow true and ExecuServe stopped", InstrumentationRegistry.getArguments().getString("startFlow") == "true")
        val context = instrumentation.targetContext
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.wait(Until.findObject(By.desc("start")), WAIT_MS).click()

        // ExecuServe's own dialog, in its own process: the library cannot press it, a person must.
        val confirm = device.wait(Until.findObject(By.pkg(ExecuServe.PACKAGE).text("Start")), WAIT_MS)
        assertThat(confirm).isNotNull()
        assertThat(device.findObject(By.pkg(ExecuServe.PACKAGE).textContains("wants to start the model server"))).isNotNull()
        confirm.click()

        val running = device.wait(Until.findObject(By.desc("status").textStartsWith("Running:")), START_WAIT_MS)
        assertThat(running?.text).isEqualTo("Running: http://127.0.0.1:${ExecuServe.DEFAULT_PORT}/v1")
        // The sample now calls the address ExecuServe reported, normalised to the server's root.
        assertThat(device.findObject(By.desc("server")).text).isEqualTo("http://127.0.0.1:${ExecuServe.DEFAULT_PORT}")

        // Asked again while it runs: no dialog, an immediate yes without an address.
        device.findObject(By.desc("start")).click()
        val again = device.wait(Until.findObject(By.desc("status").text("Running: already running")), WAIT_MS)
        assertThat(again).isNotNull()
    }

    private companion object {
        const val WAIT_MS = 10_000L
        const val START_WAIT_MS = 40_000L
    }
}
