package org.experimentalmachines.execuserve.sample

import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsetsController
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
    private lateinit var stats: TextView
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
        val title = text(TITLE_SP, bold = true, color = INK).apply { setText("Client sample") }
        val subtitle = text(BODY_SP, color = MUTED).apply { setText("An ordinary app. The model runs in ExecuServe.") }
        status = text(BODY_SP, bold = true, color = INK).apply { contentDescription = "status" }
        server = EditText(this).apply {
            setText("http://127.0.0.1:${ExecuServe.DEFAULT_PORT}")
            contentDescription = "server"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setTextSize(TypedValue.COMPLEX_UNIT_SP, BODY_SP)
        }
        key = EditText(this).apply {
            hint = "API key from ExecuServe (Hosting, Keys)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(injectedKey())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, BODY_SP)
        }
        prompt = EditText(this).apply {
            setText("What is the capital of France? Answer in one word.")
            contentDescription = "prompt"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, BODY_SP)
        }
        output = text(ANSWER_SP, color = INK).apply {
            contentDescription = "output"
            minLines = 3
            setPadding(PADDING, PADDING, PADDING, PADDING)
            background = GradientDrawable().apply {
                setColor(CARD)
                cornerRadius = PADDING.toFloat()
            }
        }
        stats = text(SMALL_SP, color = MUTED).apply { contentDescription = "stats" }
        val startButton = Button(this).apply {
            text = "Start ExecuServe"
            contentDescription = "start"
            setOnClickListener { start.launch(null) }
        }
        val askButton = Button(this).apply {
            text = "Ask"
            contentDescription = "ask"
            backgroundTintList = ColorStateList.valueOf(INK)
            setTextColor(Color.WHITE)
            setOnClickListener { ask() }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(PADDING * 2, PADDING * 4, PADDING * 2, PADDING)
            listOf(
                title, subtitle, gap(), status, startButton, gap(),
                label("Server"), server, label("Key"), key, label("Prompt"), prompt, askButton, gap(),
                output, stats,
            ).forEach { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        }
        setContentView(ScrollView(this).apply { addView(column) })
        // Dark status bar icons on this light screen, so the bar stays readable. Only once the
        // content view exists: before it, the window has no decor view to ask.
        window.insetsController?.setSystemBarsAppearance(
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
        )
        status.text = if (ExecuServe.isInstalled(this)) "ExecuServe is installed" else "ExecuServe is not installed"
    }

    private fun text(sp: Float, bold: Boolean = false, color: Int): TextView = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun label(name: String) = text(SMALL_SP, bold = true, color = MUTED).apply {
        setText(name)
        setPadding(0, PADDING / 2, 0, 0)
    }

    private fun gap() = TextView(this).apply { height = PADDING }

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
        stats.text = ""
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
                val started = SystemClock.elapsedRealtime()
                var firstTokenMs = -1L
                client.chatStream(request).collect { event ->
                    when (event) {
                        is ChatEvent.Content -> {
                            if (firstTokenMs < 0) firstTokenMs = SystemClock.elapsedRealtime() - started
                            output.append(event.text)
                        }
                        is ChatEvent.Completed -> stats.text = listOfNotNull(
                            model.id,
                            "${event.usage.completionTokens} tokens",
                            "first token $firstTokenMs ms",
                            event.timings?.let { "%.1f tok/s".format(it.predictedPerSecond) },
                        ).joinToString(" · ")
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
        private const val TITLE_SP = 30f
        private const val BODY_SP = 17f
        private const val ANSWER_SP = 19f
        private const val SMALL_SP = 14f
        private val INK = Color.rgb(0x26, 0x26, 0x26)
        private val MUTED = Color.rgb(0x5F, 0x63, 0x68)
        private val CARD = Color.rgb(0xF3, 0xF4, 0xF7)
    }
}
