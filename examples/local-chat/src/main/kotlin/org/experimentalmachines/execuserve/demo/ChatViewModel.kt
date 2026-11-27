package org.experimentalmachines.execuserve.demo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.experimentalmachines.execuserve.client.ChatEvent
import org.experimentalmachines.execuserve.client.ChatMessage
import org.experimentalmachines.execuserve.client.ChatRequest
import org.experimentalmachines.execuserve.client.ExecuServe
import org.experimentalmachines.execuserve.client.ExecuServeClient
import org.experimentalmachines.execuserve.client.ExecuServeException
import org.experimentalmachines.execuserve.client.ModelInfo
import org.experimentalmachines.execuserve.client.ServerStatus
import org.experimentalmachines.execuserve.client.StartResult
import java.io.IOException

/** Where ExecuServe is, as far as this app can tell. */
enum class ServerPhase { CHECKING, NOT_INSTALLED, STOPPED, RUNNING }

/** Whether ExecuServe accepts the key the person pasted. */
enum class KeyState { MISSING, UNCHECKED, ACCEPTED, REFUSED }

/** Where one exchange is: waiting for the first token, thinking, answering, or over. */
enum class TurnPhase { WAITING, THINKING, ANSWERING, DONE, STOPPED, FAILED }

@Immutable
data class Settings(
    /** ExecuServe's port on this phone. The host is always loopback: this app talks to nothing else. */
    val port: Int = ExecuServe.DEFAULT_PORT,
    val apiKey: String = "",
    val systemPrompt: String = "",
    /** 0 decodes greedily: the same prompt gets the same answer. */
    val temperature: Float = 0.7f,
    val maxTokens: Int = 512,
    /** Sent only to models that can reason (Qwen3, SmolLM3). */
    val thinking: Boolean = false,
) {
    val serverUrl: String get() = "http://127.0.0.1:$port"
}

@Immutable
data class TurnStats(
    val firstTokenMs: Long?,
    val promptTokens: Int,
    val completionTokens: Int,
    val cachedTokens: Int,
    val totalMs: Long,
    val tokensPerSecond: Double?,
    val finishReason: String?,
)

/** One exchange: the person's message and the model's reply to it. */
@Immutable
data class Turn(
    val id: Long,
    val prompt: String,
    val model: String,
    val reply: String = "",
    val reasoning: String = "",
    val phase: TurnPhase = TurnPhase.WAITING,
    /** While a long prompt is read: how far, 0 to 1. */
    val promptProgress: Float? = null,
    val chunks: Int = 0,
    val stats: TurnStats? = null,
    val error: String? = null,
    val errorCode: String? = null,
) {
    val active: Boolean get() = phase == TurnPhase.WAITING || phase == TurnPhase.THINKING || phase == TurnPhase.ANSWERING
}

@Immutable
data class UiState(
    val phase: ServerPhase = ServerPhase.CHECKING,
    val keyState: KeyState = KeyState.MISSING,
    val status: ServerStatus? = null,
    val models: List<ModelInfo> = emptyList(),
    val modelsLoaded: Boolean = false,
    /** This app's choice only. ExecuServe loads the model when a message asks for it. */
    val selectedId: String? = null,
    val serverError: String? = null,
    val turns: List<Turn> = emptyList(),
    val settings: Settings = Settings(),
    /** A passing message about something the person did: a start declined, a key rejected. */
    val notice: String? = null,
) {
    val selected: ModelInfo? get() = models.firstOrNull { it.id == selectedId }
    val streaming: Boolean get() = turns.lastOrNull()?.active == true
    val ready: Boolean get() = phase == ServerPhase.RUNNING && keyState == KeyState.ACCEPTED && selected != null
}

/**
 * ExecuServe is shared by every app on the phone, so this app only reads its state and sends
 * chat requests: it never loads, unloads or stops anything for anyone. Choosing a model changes
 * nothing on the server; the first message to it loads it, as it would for any client, and
 * ExecuServe decides what stays in memory.
 */
class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("local-chat", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UiState(settings = loadSettings(), selectedId = prefs.getString(SELECTED, null)))
    val state: StateFlow<UiState> = _state.asStateFlow()

    /**
     * Which port and key the work in flight belongs to. Every answer checks it before it is
     * written, so a reply meant for the old key or port never lands on the new one.
     */
    private var connection = 0
    /** Whether the screen is visible; nothing polls ExecuServe while it is not. */
    private var watching = false
    private var refreshJob: Job? = null
    private var requestJob: Job? = null
    private var noticeJob: Job? = null
    private var nextTurn = 0L

    init {
        if (_state.value.settings.apiKey.isNotBlank()) _state.update { it.copy(keyState = KeyState.UNCHECKED) }
    }

    /** Polls ExecuServe while the screen is visible: whether it runs, what it holds, what it is doing. */
    suspend fun watch() {
        watching = true
        try {
            while (true) {
                refreshNow()
                refreshJob?.join()
                delay(if (_state.value.phase == ServerPhase.RUNNING) 2_500 else 1_500)
            }
        } finally {
            // Leaving the screen ends the poll in flight too, not only the loop.
            watching = false
            refreshJob?.cancel()
        }
    }

    /** One poll at a time: a newer one replaces the one in flight. All on the main thread. */
    fun refreshNow() {
        if (!watching) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { refresh() }
    }

    private suspend fun refresh() {
        if (!ExecuServe.isInstalled(getApplication())) {
            _state.update { it.copy(phase = ServerPhase.NOT_INSTALLED, status = null) }
            return
        }
        val asked = connection
        val settings = _state.value.settings
        // Short timeouts: a poll that hangs must not keep a corrected port or key unchecked.
        val client = ExecuServeClient(settings.serverUrl, settings.apiKey, connectTimeoutMs = 2_000, readTimeoutMs = 8_000)
        val up = client.isUp()
        if (asked != connection) return
        if (!up) {
            _state.update { it.copy(phase = ServerPhase.STOPPED, status = null) }
            return
        }
        if (settings.apiKey.isBlank()) {
            _state.update { it.copy(phase = ServerPhase.RUNNING, keyState = KeyState.MISSING, status = null) }
            return
        }
        try {
            val status = client.status()
            val models = client.models()
            if (asked != connection) return
            _state.update { s ->
                s.copy(
                    phase = ServerPhase.RUNNING,
                    keyState = KeyState.ACCEPTED,
                    status = status,
                    models = models,
                    modelsLoaded = true,
                    selectedId = pick(models, s.selectedId),
                    serverError = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExecuServeException) {
            if (asked != connection) return
            _state.update {
                if (e.code == "invalid_api_key") it.copy(phase = ServerPhase.RUNNING, keyState = KeyState.REFUSED, status = null)
                else it.copy(phase = ServerPhase.RUNNING, serverError = explain(e))
            }
        } catch (_: IOException) {
            if (asked != connection) return
            _state.update { it.copy(phase = ServerPhase.STOPPED, status = null) }
        }
    }

    /** Keeps the person's choice while it is installed; otherwise a chat model already in memory. */
    private fun pick(models: List<ModelInfo>, current: String?): String? {
        val chat = models.filter { CHAT in it.capabilities }
        return chat.firstOrNull { it.id == current }?.id
            ?: chat.firstOrNull { it.loaded }?.id
            ?: chat.firstOrNull()?.id
    }

    /** Remembers which model this app asks for. Nothing is sent to ExecuServe. */
    fun select(id: String) {
        _state.update { it.copy(selectedId = id) }
        prefs.edit().putString(SELECTED, id).apply()
        Log.i(TAG, "SELECT model=$id")
    }

    /** Why [send] would refuse right now, or null when it would go. */
    private fun cannotSend(s: UiState): String? = when {
        s.streaming -> "Wait for the answer, or stop it."
        s.phase != ServerPhase.RUNNING -> "ExecuServe is not running."
        s.keyState != KeyState.ACCEPTED -> "ExecuServe has not accepted the key yet."
        s.selected == null -> "Choose a model first."
        else -> null
    }

    /** Sends [text] as the next message; with [replacing], in place of that failed turn. */
    fun send(text: String, replacing: Long? = null): Boolean {
        val s = _state.value
        val prompt = text.trim()
        if (prompt.isEmpty()) return false
        cannotSend(s)?.let { notice(it); return false }
        val model = s.selected!!
        val asked = connection
        val client = ExecuServeClient(s.settings.serverUrl, s.settings.apiKey)

        val messages = buildList {
            if (s.settings.systemPrompt.isNotBlank()) add(ChatMessage.system(s.settings.systemPrompt.trim()))
            // ExecuServe keeps no conversation: every request carries the history so far.
            for (t in s.turns) {
                if (t.id != replacing && t.reply.isNotBlank() && (t.phase == TurnPhase.DONE || t.phase == TurnPhase.STOPPED)) {
                    add(ChatMessage.user(t.prompt)); add(ChatMessage.assistant(t.reply))
                }
            }
            add(ChatMessage.user(prompt))
        }
        val request = ChatRequest(
            model = model.id,
            messages = messages,
            maxTokens = s.settings.maxTokens.coerceAtMost(model.contextLength ?: Int.MAX_VALUE),
            temperature = s.settings.temperature.toDouble(),
            thinking = if (REASONING in model.capabilities) s.settings.thinking else null,
            reportProgress = true,
        )
        val id = nextTurn++
        _state.update { it.copy(turns = it.turns.filterNot { t -> t.id == replacing } + Turn(id, prompt, model.id)) }
        Log.i(TAG, "REQUEST model=${model.id} messages=${messages.size} thinking=${request.thinking}")

        requestJob = viewModelScope.launch {
            val began = SystemClock.elapsedRealtime()
            var first: Long? = null
            var finish: String? = null
            try {
                client.chatStream(request).collect { event ->
                    when (event) {
                        is ChatEvent.PromptProgress -> turn(id) {
                            it.copy(promptProgress = if (event.totalChars > 0) event.processedChars.toFloat() / event.totalChars else null)
                        }
                        is ChatEvent.Reasoning -> {
                            if (first == null) first = SystemClock.elapsedRealtime() - began
                            turn(id) { it.copy(reasoning = it.reasoning + event.text, phase = TurnPhase.THINKING, promptProgress = null) }
                        }
                        is ChatEvent.Content -> {
                            if (first == null) first = SystemClock.elapsedRealtime() - began
                            turn(id) { it.copy(reply = it.reply + event.text, phase = TurnPhase.ANSWERING, promptProgress = null, chunks = it.chunks + 1) }
                        }
                        is ChatEvent.Finished -> finish = event.reason
                        is ChatEvent.Completed -> {
                            val stats = TurnStats(
                                firstTokenMs = first,
                                promptTokens = event.usage.promptTokens,
                                completionTokens = event.usage.completionTokens,
                                cachedTokens = event.usage.cachedTokens,
                                totalMs = SystemClock.elapsedRealtime() - began,
                                tokensPerSecond = event.timings?.predictedPerSecond,
                                finishReason = finish,
                            )
                            turn(id) { it.copy(stats = stats) }
                            Log.i(TAG, "COMPLETED model=${model.id} first_ms=$first output_tokens=${stats.completionTokens} cached_tokens=${stats.cachedTokens}")
                        }
                    }
                }
                turn(id) { it.copy(phase = TurnPhase.DONE, promptProgress = null) }
            } catch (e: CancellationException) {
                turn(id) { it.copy(phase = TurnPhase.STOPPED, promptProgress = null) }
                Log.i(TAG, "CANCELLED chunks=${_state.value.turns.firstOrNull { it.id == id }?.chunks}")
                throw e
            } catch (e: ExecuServeException) {
                turn(id) { it.copy(phase = TurnPhase.FAILED, error = explain(e), errorCode = e.code, promptProgress = null) }
                // Only about the key this request carried, if it is still the key in use.
                if (e.code == "invalid_api_key" && asked == connection) _state.update { it.copy(keyState = KeyState.REFUSED) }
                Log.i(TAG, "SERVER_ERROR status=${e.httpStatus} code=${e.code}")
            } catch (e: IOException) {
                turn(id) {
                    it.copy(phase = TurnPhase.FAILED, error = "Lost ExecuServe at ${client.serverUrl}. ${e.message.orEmpty()}".trim(), promptProgress = null)
                }
                Log.i(TAG, "CONNECTION_ERROR ${e.javaClass.simpleName}")
            } finally {
                // The server's line should not say "Answering" for a poll's length after the answer.
                refreshNow()
            }
        }
        return true
    }

    fun stop() { requestJob?.cancel() }

    fun newConversation() {
        if (_state.value.streaming) return
        _state.update { it.copy(turns = emptyList()) }
    }

    /** Sends a failed turn's message again. The failed turn stays unless the new one goes. */
    fun retry(turnId: Long) {
        val turn = _state.value.turns.firstOrNull { it.id == turnId } ?: return
        send(turn.prompt, replacing = turnId)
    }

    fun updateSettings(change: (Settings) -> Settings) {
        val before = _state.value.settings
        val after = change(before)
        if (after == before) return
        keyProblem(after.apiKey)?.let { notice(it); return }
        val reconnect = after.port != before.port || after.apiKey != before.apiKey
        if (reconnect) connection++
        _state.update {
            if (!reconnect) it.copy(settings = after)
            else it.copy(
                settings = after,
                keyState = if (after.apiKey.isBlank()) KeyState.MISSING else KeyState.UNCHECKED,
                // What the old port or key saw is not evidence about the new one.
                status = null,
                serverError = null,
            )
        }
        saveSettings(after)
        if (reconnect) refreshNow()
    }

    fun forgetKey() = updateSettings { it.copy(apiKey = "") }

    fun onStartResult(result: StartResult) {
        when (result) {
            is StartResult.Running -> {
                // Only the port is taken: in network mode ExecuServe may report its LAN address,
                // and this app talks to it on loopback either way.
                val port = result.openAiBaseUrl?.let { Uri.parse(it).port }?.takeIf { it in 1..65535 }
                port?.let { p -> updateSettings { it.copy(port = p) } }
                notice("ExecuServe is running.")
                Log.i(TAG, "START_RUNNING port=${port ?: "unchanged"}")
            }
            is StartResult.NotStarted -> {
                notice("Start cancelled: ${result.reason ?: "not approved"}")
                Log.i(TAG, "START_DECLINED")
            }
        }
        refreshNow()
    }

    fun notice(text: String) {
        noticeJob?.cancel()
        _state.update { it.copy(notice = text) }
        noticeJob = viewModelScope.launch {
            delay(4_000)
            _state.update { if (it.notice == text) it.copy(notice = null) else it }
        }
    }

    private fun turn(id: Long, change: (Turn) -> Turn) =
        _state.update { s -> s.copy(turns = s.turns.map { if (it.id == id) change(it) else it }) }

    private fun loadSettings(): Settings {
        val key = prefs.getString("key", null).orEmpty()
        return Settings(
            port = prefs.getInt("port", ExecuServe.DEFAULT_PORT),
            // Private to this app and excluded from backups (allowBackup="false"). A key that
            // could not go in an HTTP header is dropped rather than failing every poll.
            apiKey = if (keyProblem(key) == null) key else "",
            systemPrompt = prefs.getString("system", null).orEmpty(),
            temperature = prefs.getFloat("temperature", Settings().temperature),
            maxTokens = prefs.getInt("max_tokens", Settings().maxTokens),
            thinking = prefs.getBoolean("thinking", Settings().thinking),
        )
    }

    private fun saveSettings(s: Settings) = prefs.edit()
        .putInt("port", s.port)
        .putString("key", s.apiKey)
        .putString("system", s.systemPrompt)
        .putFloat("temperature", s.temperature)
        .putInt("max_tokens", s.maxTokens)
        .putBoolean("thinking", s.thinking)
        .apply()

    companion object {
        const val TAG = "LocalChat"
        const val CHAT = "chat"
        const val REASONING = "reasoning"
        private const val SELECTED = "selected_model"

        /**
         * Why [key] cannot be used, or null: the client refuses the same keys when it is made,
         * and this says so in words before the key is saved.
         */
        fun keyProblem(key: String): String? =
            if (key.all { it in '!'..'~' }) null else "A key is letters, digits and symbols, with no spaces or other characters."

        /** ExecuServe's error codes, in words a person can act on. */
        fun explain(e: ExecuServeException): String = when (e.code) {
            "invalid_api_key" -> "ExecuServe refused this key. Paste one from Settings → API keys in ExecuServe."
            "permission_denied" -> "This key may not chat. Allow Chat for it in ExecuServe → Settings → API keys."
            "model_not_permitted" -> "This key may not use that model. Allow it in ExecuServe → Settings → API keys, or choose another."
            "model_not_found" -> "That model is no longer installed in ExecuServe."
            "context_length_exceeded" -> "The conversation no longer fits this model's window. Start a new chat or pick a model with a longer one."
            "model_load_failed" -> "ExecuServe could not load the model, usually for lack of memory. Pick a smaller model, or free memory in ExecuServe."
            "server_overloaded" -> "ExecuServe is busy, or the phone is too hot. Try again in a moment."
            "rate_limit_exceeded" -> "Too many requests at once." + (e.retryAfterSeconds?.let { " Try again in $it s." } ?: "")
            "timeout" -> "ExecuServe's time limit for one request ran out."
            else -> e.message ?: "ExecuServe answered with an error (${e.httpStatus})."
        }
    }
}
