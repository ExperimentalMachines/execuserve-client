package org.experimentalmachines.execuserve.sample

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
import org.experimentalmachines.execuserve.client.ExecuServeException
import org.experimentalmachines.execuserve.client.ExecuServeUnreachableException
import org.experimentalmachines.execuserve.client.StartExecuServe
import org.experimentalmachines.execuserve.client.StartResult

/**
 * Everything an app does to use ExecuServe, on one screen: see whether it is installed, ask
 * it to start, then stream a reply with a key the person copied from ExecuServe.
 */
class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var key: EditText
    private lateinit var prompt: EditText
    private lateinit var output: TextView
    private var running: Job? = null

    private val start = registerForActivityResult(StartExecuServe()) { result ->
        status.text = when (result) {
            is StartResult.Running -> "Running: ${result.openAiBaseUrl ?: "already running"}"
            is StartResult.NotStarted -> "Not started: ${result.reason ?: "declined"}"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { contentDescription = "status" }
        key = EditText(this).apply {
            hint = "API key from ExecuServe (Hosting, Keys)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(intent.getStringExtra(EXTRA_KEY).orEmpty())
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
            listOf(status, startButton, key, prompt, askButton, output).forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        }
        setContentView(ScrollView(this).apply { addView(column) })
        status.text = if (ExecuServe.isInstalled(this)) "ExecuServe is installed" else "ExecuServe is not installed"
    }

    private fun ask() {
        running?.cancel()
        val client = ExecuServe.localClient(key.text.toString().trim())
        output.text = ""
        running = lifecycleScope.launch {
            try {
                if (!client.isUp()) {
                    output.text = "ExecuServe is not running. Tap Start ExecuServe."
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
            } catch (failure: ExecuServeUnreachableException) {
                output.text = failure.message
            } catch (failure: ExecuServeException) {
                output.text = "ExecuServe refused: ${failure.code ?: failure.httpStatus} — ${failure.message}"
            }
        }
    }

    companion object {
        /** Lets a test (or adb) hand the key in: `am start -e key ...`. */
        const val EXTRA_KEY = "key"
        private const val PADDING = 32
    }
}
