package org.experimentalmachines.execuserve.demo

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.activity.ComponentActivity
import kotlinx.coroutines.*
import org.experimentalmachines.execuserve.client.*
import java.io.IOException
import java.util.Locale

/** A standalone app consuming the released Maven artifact, with no project dependency. */
class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var requestJob: Job? = null
    private val history = mutableListOf<ChatMessage>()
    private lateinit var server: EditText
    private lateinit var key: EditText
    private lateinit var prompt: EditText
    private lateinit var status: TextView
    private lateinit var answer: TextView
    private lateinit var metrics: TextView
    private lateinit var send: Button
    private lateinit var stop: Button

    private val start = registerForActivityResult(StartExecuServe()) { result ->
        when (result) {
            is StartResult.Running -> {
                result.openAiBaseUrl?.let { server.setText(it) }
                status.text = "ExecuServe is running. Ready to chat."
                Log.i(TAG, "START_RUNNING address=" + (result.openAiBaseUrl ?: "existing"))
            }
            is StartResult.NotStarted -> {
                status.text = "Start cancelled: " + (result.reason ?: "not approved")
                Log.i(TAG, "START_DECLINED")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(22))
        }
        fun add(v: View) { content.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        add(label("Local Chat", 32f, true))
        add(label("The model runs in ExecuServe. This app streams its answers.", 17f))
        add(gap())
        status = label(if (ExecuServe.isInstalled(this)) "ExecuServe is installed" else "ExecuServe is not installed", 16f, true).apply { contentDescription = "status" }
        add(status)
        add(button("Start ExecuServe", "start") {
            if (ExecuServe.isInstalled(this)) start.launch(null)
            else status.text = "Install ExecuServe and a chat model first."
        })
        add(gap())
        add(label("Server", 14f, true))
        server = input("server", "http://127.0.0.1:8080", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        add(server)
        add(label("API key from ExecuServe", 14f, true))
        key = input("api_key", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            hint = "Paste a key from Hosting → Keys"
            isSaveEnabled = false
        }
        add(key)
        add(gap())
        add(label("Message", 14f, true))
        prompt = input("prompt", "What is the capital of France? Answer in one word.", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply { minLines = 2 }
        add(prompt)
        val actions = LinearLayout(this)
        send = button("Send", "send") { ask() }.apply {
            backgroundTintList = ColorStateList.valueOf(Color.rgb(38, 38, 38))
            setTextColor(Color.WHITE)
        }
        stop = button("Stop", "stop") { requestJob?.cancel() }.apply { isEnabled = false }
        actions.addView(send, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        actions.addView(stop, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        add(actions)
        add(button("New conversation", "new_conversation") {
            if (requestJob?.isActive != true) {
                history.clear(); answer.text = ""; metrics.text = "Conversation cleared"
            }
        })
        add(gap())
        answer = label("Your answer will appear here.", 21f).apply {
            contentDescription = "answer"
            minLines = 3
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { setColor(Color.rgb(242, 244, 247)); cornerRadius = dp(14).toFloat() }
        }
        add(answer)
        metrics = label("ExecuServe client 0.1.0 · installed from Maven Central", 14f).apply { contentDescription = "metrics" }
        add(metrics)
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
        window.insetsController?.setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
        Log.i(TAG, "APP_READY installed=" + ExecuServe.isInstalled(this))
    }

    private fun ask() {
        if (requestJob?.isActive == true) return
        val message = prompt.text.toString().trim()
        if (message.isEmpty()) { status.text = "Enter a message first."; return }
        if (key.text.isBlank()) { status.text = "Paste your ExecuServe API key first."; return }
        val client = try { ExecuServeClient(server.text.toString().trim(), key.text.toString().trim()) }
        catch (e: IllegalArgumentException) { status.text = e.message; return }
        requestJob = scope.launch {
            send.isEnabled = false; stop.isEnabled = true
            status.text = "Connecting to ExecuServe…"
            answer.text = ""; metrics.text = "Waiting for the server…"
            var chunks = 0
            try {
                if (!client.isUp()) { status.text = "ExecuServe is stopped. Tap Start ExecuServe."; return@launch }
                val model = client.models().firstOrNull { "chat" in it.capabilities }
                    ?: run { status.text = "No chat model is installed in ExecuServe."; return@launch }
                val messages = history.toList() + ChatMessage.user(message)
                val text = StringBuilder()
                var first = -1L
                val began = SystemClock.elapsedRealtime()
                answer.text = ""; metrics.text = "Waiting for the first token…"
                status.text = "Asking " + model.id
                Log.i(TAG, "REQUEST model=" + model.id + " messages=" + messages.size)
                client.chatStream(ChatRequest(model.id, messages, maxTokens = 256, temperature = 0.0, thinking = false, reportProgress = true)).collect { event ->
                    when (event) {
                        is ChatEvent.Content -> {
                            if (first < 0) first = SystemClock.elapsedRealtime() - began
                            chunks++
                            text.append(event.text); answer.append(event.text)
                            status.text = "Streaming…"
                            Log.i(TAG, "CONTENT chunk=" + chunks)
                        }
                        is ChatEvent.PromptProgress -> metrics.text = "Reading prompt: " + event.processedChars + " / " + event.totalChars
                        is ChatEvent.Completed -> {
                            val elapsed = SystemClock.elapsedRealtime() - began
                            metrics.text = "First token " + first + " ms · " + event.usage.completionTokens + " tokens · " + elapsed + " ms total\n" +
                                "Cached " + event.usage.cachedTokens + " prompt tokens" +
                                (event.timings?.let { " · %.1f tok/s".format(Locale.US, it.predictedPerSecond) } ?: "")
                            status.text = "Answered by " + model.id
                            history.add(ChatMessage.user(message)); history.add(ChatMessage.assistant(text.toString()))
                            Log.i(TAG, "COMPLETED chunks=" + chunks + " first_ms=" + first + " total_ms=" + elapsed + " output_tokens=" + event.usage.completionTokens + " cached_tokens=" + event.usage.cachedTokens)
                        }
                        else -> Unit
                    }
                }
            } catch (e: CancellationException) {
                status.text = "Stopped. You can send another message."
                metrics.text = "Request cancelled"
                Log.i(TAG, "CANCELLED chunks=" + chunks)
                throw e
            } catch (e: ExecuServeException) {
                status.text = "ExecuServe: " + (e.code ?: e.httpStatus.toString())
                metrics.text = e.message
                Log.i(TAG, "SERVER_ERROR status=" + e.httpStatus + " code=" + e.code)
            } catch (e: IOException) {
                status.text = "Connection failed. Check the server address and try again."
                metrics.text = e.message
                Log.i(TAG, "CONNECTION_ERROR " + e.javaClass.simpleName)
            } finally {
                send.isEnabled = true; stop.isEnabled = false
            }
        }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private fun gap() = Space(this).apply { minimumHeight = dp(12) }
    private fun label(value: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(Color.rgb(38, 38, 38))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun input(id: String, initial: String, kind: Int) = EditText(this).apply {
        contentDescription = id; setText(initial); inputType = kind; textSize = 17f
    }
    private fun button(value: String, id: String, action: () -> Unit) = Button(this).apply {
        text = value; contentDescription = id; setOnClickListener { action() }
    }
    companion object { private const val TAG = "CentralChat" }
}
