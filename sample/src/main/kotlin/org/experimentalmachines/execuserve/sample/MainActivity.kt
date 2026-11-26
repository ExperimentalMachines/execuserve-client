package org.experimentalmachines.execuserve.sample

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.experimentalmachines.execuserve.client.ChatEvent
import org.experimentalmachines.execuserve.client.ChatMessage
import org.experimentalmachines.execuserve.client.ChatRequest
import org.experimentalmachines.execuserve.client.ExecuServe
import org.experimentalmachines.execuserve.client.ExecuServeClient
import org.experimentalmachines.execuserve.client.ExecuServeException
import org.experimentalmachines.execuserve.client.ExecuServeProtocolException
import org.experimentalmachines.execuserve.client.ExecuServeUnreachableException
import org.experimentalmachines.execuserve.client.StartExecuServe
import org.experimentalmachines.execuserve.client.StartResult
import java.io.IOException

/**
 * Everything an app does to use ExecuServe, on one screen: see whether it is installed, ask
 * it to start, then stream a reply with a key the person copied from ExecuServe.
 */
class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var server: EditText
    private lateinit var key: EditText
    private lateinit var prompt: EditText
    private lateinit var output: TextView
    private var running: Job? = null

    private val start = registerForActivityResult(StartExecuServe()) { result ->
        status.text = when (result) {
            is StartResult.Running -> {
                // The address ExecuServe reports is the one to use: its port is the person's
                // setting. Null means it was already running; keep the address we had.
                result.openAiBaseUrl?.let { server.setText(ExecuServeClient(it, "").serverUrl) }
                "Running: ${result.openAiBaseUrl ?: "already running"}"
            }
            is StartResult.NotStarted -> "Not started: ${result.reason ?: "declined"}"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { contentDescription = "status" }
        server = EditText(this).apply {
            setText("http://127.0.0.1:${ExecuServe.DEFAULT_PORT}")
            contentDescription = "server"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        key = EditText(this).apply {
            hint = "API key from ExecuServe (Hosting, Keys)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(injectedKey())
        }
        prompt = EditText(this).apply { setText("What is the capital of France? Answer in one word.") }
        output = TextView(this).apply { contentDescription = "output" }
        val startButton = Button(this).apply {
            text = "Start ExecuServe"
            contentDescription = "start"
            setOnClickListener { start.launch(null) }
        }
        val askButton = Button(this).apply {
            text = "Ask"
            contentDescription = "ask"
            setOnClickListener { ask() }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(PADDING, PADDING * 3, PADDING, PADDING)
            listOf(status, startButton, server, key, prompt, askButton, output).forEach {
                addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        setContentView(ScrollView(this).apply { addView(column) })
        status.text = if (ExecuServe.isInstalled(this)) "ExecuServe is installed" else "ExecuServe is not installed"
    }

    /**
     * A key handed in by a test or adb (`am start -e key ...`), only in a debuggable build, and
     * removed from the intent once read so it does not outlive this screen.
     */
    private fun injectedKey(): String {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return ""
        val injected = intent.getStringExtra(EXTRA_KEY).orEmpty()
        intent.removeExtra(EXTRA_KEY)
        return injected
    }

    private fun ask() {
        running?.cancel()
        output.text = ""
        val client = try {
            ExecuServeClient(server.text.toString(), key.text.toString().trim())
        } catch (bad: IllegalArgumentException) {
            output.text = bad.message
            return
        }
        running = lifecycleScope.launch {
            try {
                if (!client.isUp()) {
                    output.text = "ExecuServe is not running at ${client.serverUrl}. Tap Start ExecuServe."
                    return@launch
                }
                val model = client.models().firstOrNull { "chat" in it.capabilities }
                if (model == null) {
                    output.text = "No chat model is installed in ExecuServe."
                    return@launch
                }
                val request = ChatRequest(model.id, listOf(ChatMessage.user(prompt.text.toString())), maxTokens = 256, thinking = false)
                client.chatStream(request).collect { event ->
                    when (event) {
                        is ChatEvent.Content -> output.append(event.text)
                        is ChatEvent.Completed -> output.append(
                            "\n\n${model.id} · ${event.usage.completionTokens} tokens" +
                                (event.timings?.let { " · %.1f tok/s".format(it.predictedPerSecond) } ?: ""),
                        )
                        else -> Unit
                    }
                }
            } catch (failure: ExecuServeException) {
                output.append("\nExecuServe refused: ${failure.code ?: failure.httpStatus} — ${failure.message}")
            } catch (failure: ExecuServeUnreachableException) {
                output.text = failure.message
            } catch (failure: ExecuServeProtocolException) {
                output.append("\n${failure.message}")
            } catch (failure: IOException) {
                // A timeout or a reset: the connection failed, not ExecuServe.
                output.append("\nConnection failed: ${failure.message}")
            }
        }
    }

    companion object {
        /** Lets a test (or adb) hand the key in, in debuggable builds only: `am start -e key ...`. */
        const val EXTRA_KEY = "key"
        private const val PADDING = 32
    }
}
