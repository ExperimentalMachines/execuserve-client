package org.experimentalmachines.execuserve.demo

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlinx.coroutines.runBlocking
import org.experimentalmachines.execuserve.client.ExecuServeClient
import org.json.JSONObject
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/**
 * Uses the installed app's own controls against the real ExecuServe and real models. Expects
 * ExecuServe stopped, this app's data cleared, and two chat models installed: the Qwen3 0.6B
 * export (it reasons) and Qwen2.5 0.5B Instruct (it does not). See run-ui-test.py.
 */
@RunWith(AndroidJUnit4::class)
class PublishedAppTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = "org.experimentalmachines.execuserve.demo"
    private val qwen3 = "qwen3-0.6b-8da4w-2k"
    private val qwen25 = "qwen2.5-0.5b-instruct-8da4w-gptq-2k"

    private fun find(tag: String): UiObject2? = device.findObject(By.res(tag))
    private fun control(tag: String, timeout: Long = 15_000): UiObject2 =
        device.wait(Until.findObject(By.res(tag)), timeout) ?: error("Missing control: $tag; server=${text("server_state")}")

    /** A node's text, or its children's for a composable that merges them. */
    private fun text(tag: String): String = try {
        val node = find(tag) ?: return ""
        node.text?.takeIf { it.isNotEmpty() } ?: node.children.joinToString(" ") { it.text.orEmpty() }
    } catch (_: StaleObjectException) { "" }

    private fun waitFor(what: String, timeout: Long = 120_000, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < until) {
            try { if (condition()) return } catch (_: StaleObjectException) { /* Recomposition. */ }
            SystemClock.sleep(100)
        }
        fail("Timed out waiting for $what; server=${text("server_state")} metrics=${text("metrics")}")
    }

    private fun shot(name: String) {
        val root = File(instrumentation.targetContext.getExternalFilesDir(null), "verification").apply { mkdirs() }
        assertTrue(device.takeScreenshot(File(root, "$name.png")))
    }

    private fun check(name: String) { Log.i("PublishedAppTest", "PASS $name") }

    private fun ask(prompt: String) {
        control("prompt").text = prompt
        waitFor("send to enable", 15_000) { control("send").isEnabled }
        control("send").click()
        // Until the new turn is drawn, "metrics" and "answer" still name the previous one.
        waitFor("the turn to appear", 15_000) { text("last_prompt") == prompt }
    }

    private fun answered(timeout: Long = 120_000): String {
        waitFor("an answer", timeout) { text("metrics").startsWith("First token") }
        return text("answer")
    }

    private fun closeSheet() {
        device.pressBack()
        waitFor("the sheet to close", 10_000) { find("model_picker") != null && find("settings_port") == null && find("refresh_models") == null }
    }

    /**
     * What ExecuServe holds in memory, read from the server beside the app: each model with the
     * moment it was loaded, so an unload and reload of the same model shows as a change too.
     */
    private fun resident(key: String): Map<String, Long> = runBlocking {
        val raw = ExecuServeClient("http://127.0.0.1:8080", key).status().rawJson
        val list = JSONObject(raw).getJSONArray("resident")
        (0 until list.length()).associate { i -> list.getJSONObject(i).let { it.getString("id") to it.getLong("loaded_at_ms") } }
    }

    @Test
    fun realAppUsesPublishedClient() {
        // A live token stream keeps the UI busy; don't wait seconds for it to go idle.
        Configurator.getInstance().setWaitForIdleTimeout(100)
        val key = InstrumentationRegistry.getArguments().getString("execuserveKey") ?: error("Missing test key")
        val context = instrumentation.targetContext
        context.startActivity(
            context.packageManager.getLaunchIntentForPackage(app)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        control("start", 30_000)
        waitFor("the stopped server", 15_000) { text("server_state") == "ExecuServe is stopped" }
        shot("01-setup")
        check("discovery")

        control("start").click()
        assertTrue(device.wait(Until.hasObject(By.text("Start ExecuServe?")), 15_000))
        shot("02-confirmation")
        device.findObject(By.text("Cancel")).click()
        waitFor("the refusal", 15_000) { text("notice").startsWith("Start cancelled") }
        check("startup-declined")

        control("start").click()
        assertTrue(device.wait(Until.hasObject(By.text("Start ExecuServe?")), 15_000))
        device.findObject(By.text("Start")).click()
        waitFor("the server to run", 60_000) { text("server_state").startsWith("Running") }
        check("startup-approved")

        control("api_key").text = key
        control("api_key_save").click()
        waitFor("the key to be accepted", 30_000) { text("server_state").startsWith("Serving") }
        shot("03-connected")
        check("key-accepted")

        control("model_picker").click()
        control("model:$qwen3")
        control("model:$qwen25")
        shot("04-models")
        control("model:$qwen3").click()
        waitFor("Qwen3 to be chosen", 10_000) { text("selected_model") == qwen3 }
        check("model-list-and-choice")

        ask("What is the capital of France? Answer in one word.")
        assertTrue(answered().contains("Paris"))
        shot("05-paris")
        check("streamed-answer")

        ask("And of Japan? Answer in one word.")
        assertTrue(answered().contains("Tokyo"))
        val cached = Regex("Cached (\\d+)").find(text("metrics"))?.groupValues?.get(1)?.toInt() ?: 0
        assertTrue("Expected cache reuse in a follow-up", cached > 0)
        check("follow-up-and-cache")

        control("new_conversation").click()
        control("thinking").click()
        ask("Is 7 a prime number? Think briefly, then answer yes or no.")
        waitFor("thinking to stream", 120_000) { text("reasoning").isNotBlank() }
        shot("06-thinking")
        val reply = answered(timeout = 300_000)
        // The thinking stays on screen apart from the answer: folded once an answer came, open if none did.
        assertTrue(if (reply.isNotBlank()) device.hasObject(By.text("Thought")) else text("reasoning").isNotBlank())
        control("thinking").click()
        check("thinking-shown-apart")

        // ExecuServe is shared by every app: the picker shows memory and offers no way to change it.
        control("model_picker").click()
        control("model:$qwen25")
        assertTrue(device.findObjects(By.res(Pattern.compile("(un)?load:.*"))).isEmpty())
        assertEquals("In memory", text("memory:$qwen3"))
        assertEquals("Not in memory", text("memory:$qwen25"))
        shot("07-models")
        val before = resident(key)
        assertTrue(qwen3 in before && qwen25 !in before)
        // Choosing the model already chosen, then another: neither may touch the server.
        control("model:$qwen3").click()
        waitFor("the sheet to close", 10_000) { find("refresh_models") == null }
        control("model_picker").click()
        control("model:$qwen25").click()
        waitFor("Qwen2.5 to be chosen", 10_000) { text("selected_model") == qwen25 }
        waitFor("the thinking switch to go", 5_000) { find("thinking") == null }
        // Longer than two polls: whatever the app would send on its own has been sent.
        SystemClock.sleep(6_000)
        assertEquals("Choosing a model must not change what ExecuServe holds", before, resident(key))
        check("choosing-changes-nothing-on-the-server")

        control("new_conversation").click()
        ask("What is the capital of France? Answer in one word.")
        assertTrue(answered().contains("Paris"))
        assertTrue("A message loads its model, as for any client", qwen25 in resident(key))
        shot("08-other-model")
        check("message-loads-its-model")

        control("new_conversation").click()
        ask("Count from 1 to 1000, separated by commas.")
        waitFor("the stream to start") { text("metrics") == "Answering…" && text("answer").isNotBlank() }
        control("stop").click()
        waitFor("the stop", 30_000) { text("metrics").startsWith("Stopped") }
        assertTrue(text("answer").isNotBlank())
        shot("09-stopped")
        check("cancel-during-stream")

        control("settings").click()
        // A key that cannot travel in an HTTP header is refused before it is saved.
        control("settings_api_key").text = "not-a-key\uD83D\uDD11"
        control("settings_api_key_problem")
        assertTrue(!control("settings_api_key_save").isEnabled)
        check("unusable-key-not-saved")
        control("settings_api_key").text = "deliberately-invalid-key"
        control("settings_api_key_save").click()
        closeSheet()
        waitFor("the refusal", 30_000) { text("server_state") == "Running · key refused" }
        control("prompt").text = "This must not be sent."
        assertTrue(!control("send").isEnabled)
        assertEquals("ExecuServe refused the key.", text("interrupted"))
        shot("10-invalid-key")
        check("invalid-key-refused")

        control("settings").click()
        control("settings_api_key").text = key
        control("settings_api_key_save").click()
        closeSheet()
        waitFor("the key to be accepted", 30_000) { text("server_state").startsWith("Serving") }
        ask("What is the capital of Japan? Answer in one word.")
        assertTrue(answered().contains("Tokyo"))
        assertEquals(qwen25, text("selected_model"))
        shot("11-recovered")
        check("recovery-after-errors")
    }
}
