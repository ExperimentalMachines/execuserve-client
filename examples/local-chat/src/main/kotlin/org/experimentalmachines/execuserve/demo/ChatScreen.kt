package org.experimentalmachines.execuserve.demo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** What the screen asks of the Activity: things only an Activity can do. */
class Outside(val start: () -> Unit, val install: () -> Unit, val openExecuServe: () -> Unit)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun LocalChatApp(vm: ChatViewModel, outside: Outside) {
    val state by vm.state.collectAsStateWithLifecycle()
    var models by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        // UI Automator finds controls by these tags (By.res), as the instrumentation test does.
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { Header(state, onModels = { models = true }, onSettings = { settings = true }, onNewChat = vm::newConversation) },
        bottomBar = { Composer(state, vm) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (state.turns.isEmpty()) {
                Welcome(state, vm, outside, onModels = { models = true })
            } else {
                Column {
                    Interrupted(state, outside, onSettings = { settings = true })
                    Transcript(state, vm)
                }
            }
        }
    }
    if (models) ModelSheet(state, vm, outside, onDismiss = { models = false })
    if (settings) SettingsSheet(state, vm, outside, onDismiss = { settings = false })
}

@Composable
private fun Header(state: UiState, onModels: () -> Unit, onSettings: () -> Unit, onNewChat: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Local Chat", style = MaterialTheme.typography.titleLarge)
                    ServerLine(state)
                }
                IconButton(onClick = onNewChat, enabled = state.turns.isNotEmpty() && !state.streaming, modifier = Modifier.testTag("new_conversation")) {
                    Icon(Icons.Filled.Add, contentDescription = "New chat")
                }
                IconButton(onClick = onSettings, modifier = Modifier.testTag("settings")) {
                    Icon(Icons.Filled.Settings, contentDescription = "Settings")
                }
            }
            Spacer(Modifier.height(8.dp))
            ModelButton(state, onModels, Modifier.padding(end = 12.dp))
            AnimatedVisibility(state.notice != null) {
                Text(
                    state.notice.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, end = 12.dp).testTag("notice"),
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** The server's state as a light and a word. */
@Composable
private fun ServerLine(state: UiState) {
    val tones = LocalTones.current
    val (tone, words) = when (state.phase) {
        ServerPhase.CHECKING -> tones.idle to "Looking for ExecuServe…"
        ServerPhase.NOT_INSTALLED -> tones.attention to "ExecuServe is not installed"
        ServerPhase.STOPPED -> tones.idle to "ExecuServe is stopped"
        ServerPhase.RUNNING -> when (state.keyState) {
            KeyState.MISSING -> tones.attention to "Running · needs a key"
            KeyState.REFUSED -> tones.failed to "Running · key refused"
            KeyState.UNCHECKED -> tones.working to "Running · checking the key"
            KeyState.ACCEPTED -> {
                val words = state.status?.words() ?: "Ready"
                val tone = when (words) {
                    "Ready" -> tones.good
                    "Not responding" -> tones.failed
                    else -> if (words.startsWith("Paused")) tones.attention else tones.working
                }
                tone to "Serving · $words"
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(tone.color, CircleShape))
        Spacer(Modifier.size(6.dp))
        Text(words, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("server_state"))
    }
}

@Composable
private fun ModelButton(state: UiState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val model = state.selected
    Surface(
        onClick = onClick,
        enabled = state.phase == ServerPhase.RUNNING && state.keyState == KeyState.ACCEPTED,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth().testTag("model_picker"),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    model?.id ?: if (state.modelsLoaded) "No chat model installed" else "No model chosen",
                    // An id is set in mono, to be read character by character; a sentence is not.
                    style = if (model != null) Mono.copy(fontWeight = FontWeight.Medium, fontSize = MaterialTheme.typography.bodyLarge.fontSize)
                    else MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("selected_model"),
                )
                val detail = when {
                    model != null -> listOfNotNull(model.processor, window(model.contextLength), if (model.loaded) "in memory" else "loads with your next message").joinToString(" · ")
                    state.keyState != KeyState.ACCEPTED -> "Connect to ExecuServe to choose"
                    else -> "Tap to see what ExecuServe has"
                }
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.models.size > 1) {
                Text("${state.models.size} models", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.ArrowDropDown, contentDescription = "Choose a model")
        }
    }
}

/** The first screen: whatever is still missing before a message can be sent, then some openers. */
@Composable
private fun Welcome(state: UiState, vm: ChatViewModel, outside: Outside, onModels: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!state.ready) {
            SetupCard(state, vm, outside, onModels)
        } else {
            Spacer(Modifier.height(24.dp))
            Text("Ask ${state.selected?.id}", style = MaterialTheme.typography.headlineSmall)
            Text(
                "It runs inside ExecuServe on this phone. Local Chat sends the conversation to ExecuServe at 127.0.0.1 and streams the answer back; it addresses nothing else.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Openers(state.selected?.canReason == true) { vm.send(it) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Openers(reasons: Boolean, send: (String) -> Unit) {
    val openers = buildList {
        add("What is the capital of France? Answer in one word.")
        add("Explain what a KV cache is in two sentences.")
        add("Write a haiku about a phone that thinks.")
        if (reasons) add("A bat and a ball cost 1.10 in total. The bat costs 1.00 more than the ball. How much is the ball?")
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        openers.forEach { SuggestionChip(onClick = { send(it) }, label = { Text(it, maxLines = 2) }) }
    }
}

@Composable
private fun SetupCard(state: UiState, vm: ChatViewModel, outside: Outside, onModels: () -> Unit) {
    Panel {
        Text("Connect to ExecuServe", style = MaterialTheme.typography.titleMedium)
        Text(
            "The model runs in ExecuServe, a separate app. Three things, once:",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val installed = state.phase != ServerPhase.NOT_INSTALLED && state.phase != ServerPhase.CHECKING
        val running = state.phase == ServerPhase.RUNNING
        Step(1, "Start ExecuServe", done = running) {
            when {
                state.phase == ServerPhase.NOT_INSTALLED -> {
                    StepNote("Install ExecuServe and a model from its Library.")
                    Button(onClick = outside.install) { Text("Get ExecuServe") }
                }
                running -> StepNote("Running on this phone, port ${state.settings.port}")
                installed -> {
                    StepNote("It asks you before it starts serving.")
                    Button(onClick = outside.start, modifier = Modifier.testTag("start")) { Text("Start ExecuServe") }
                }
                else -> StepNote("Looking…")
            }
        }
        Step(2, "Paste a key", done = state.keyState == KeyState.ACCEPTED) {
            when (state.keyState) {
                KeyState.ACCEPTED -> StepNote("Accepted")
                else -> {
                    StepNote(
                        when (state.keyState) {
                            KeyState.REFUSED -> "ExecuServe refused that key. Create one in ExecuServe → Settings → API keys."
                            KeyState.UNCHECKED -> if (running) "Checking…" else "Saved. It is checked once ExecuServe runs."
                            else -> "Create one in ExecuServe → Settings → API keys, then paste it here."
                        },
                        failed = state.keyState == KeyState.REFUSED,
                    )
                    KeyField(state.settings.apiKey, tag = "api_key", onSave = { key -> vm.updateSettings { it.copy(apiKey = key) } })
                }
            }
        }
        Step(3, "Choose a model", done = state.selected != null) {
            when {
                state.keyState != KeyState.ACCEPTED -> StepNote("Listed once ExecuServe accepts the key.")
                state.modelsLoaded && state.models.none { it.canChat } -> {
                    StepNote("ExecuServe has no chat model. Install one from its Library.")
                    OutlinedButton(onClick = outside.openExecuServe) { Text("Open ExecuServe") }
                }
                else -> OutlinedButton(onClick = onModels) { Text("See models") }
            }
        }
    }
}

@Composable
private fun Step(n: Int, title: String, done: Boolean, content: @Composable () -> Unit) {
    val tones = LocalTones.current
    Row(Modifier.padding(top = 4.dp)) {
        Box(
            Modifier.size(26.dp).background(if (done) tones.good.container else MaterialTheme.colorScheme.surfaceVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(Icons.Filled.Check, contentDescription = "Done", tint = tones.good.color, modifier = Modifier.size(16.dp))
            else Text("$n", style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun StepNote(text: String, failed: Boolean = false) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (failed) LocalTones.current.failed.color else MaterialTheme.colorScheme.onSurfaceVariant)

/** A key field that keeps its draft until the person saves it, so a half-pasted key is never tried. */
@Composable
fun KeyField(saved: String, tag: String, onSave: (String) -> Unit) {
    var draft by remember(saved) { mutableStateOf(saved) }
    var shown by remember { mutableStateOf(false) }
    val problem = ChatViewModel.keyProblem(draft)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it.trim() },
            singleLine = true,
            placeholder = { Text("Paste key", maxLines = 1) },
            textStyle = Mono,
            visualTransformation = if (shown) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            trailingIcon = { TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") } },
            isError = problem != null,
            modifier = Modifier.weight(1f).testTag(tag),
        )
        Spacer(Modifier.size(8.dp))
        Button(onClick = { onSave(draft) }, enabled = draft != saved && draft.isNotBlank() && problem == null, modifier = Modifier.testTag("${tag}_save")) { Text("Use") }
    }
    problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = LocalTones.current.failed.color, modifier = Modifier.testTag("${tag}_problem")) }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/** Mid-conversation, what stops the next message and the one thing that fixes it. */
@Composable
private fun Interrupted(state: UiState, outside: Outside, onSettings: () -> Unit) {
    val (words, action, act) = when {
        state.phase == ServerPhase.STOPPED -> Triple("ExecuServe stopped. The conversation is kept.", "Start", outside.start)
        state.phase == ServerPhase.NOT_INSTALLED -> Triple("ExecuServe is no longer installed.", "Get it", outside.install)
        state.phase != ServerPhase.RUNNING -> return
        state.keyState == KeyState.REFUSED -> Triple("ExecuServe refused the key.", "Change key", onSettings)
        state.keyState == KeyState.MISSING -> Triple("Paste a key from ExecuServe to continue.", "Add key", onSettings)
        state.modelsLoaded && state.selected == null -> Triple("The chosen model is no longer installed.", "Settings", onSettings)
        else -> return
    }
    Surface(color = LocalTones.current.attention.container, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(words, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("interrupted"))
            TextButton(onClick = act, modifier = Modifier.testTag("interrupted_action")) { Text(action) }
        }
    }
}

@Composable
private fun Transcript(state: UiState, vm: ChatViewModel) {
    val list = rememberLazyListState()
    // Newest at the bottom, where the eye already is; a growing reply stays in view.
    LaunchedEffect(state.turns.size) { list.animateScrollToItem(0) }
    val last = state.turns.lastOrNull()?.id
    LazyColumn(
        state = list,
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(state.turns.asReversed(), key = { it.id }) { turn ->
            TurnView(turn, latest = turn.id == last, retry = { vm.retry(turn.id) })
        }
    }
}

@Composable
private fun TurnView(turn: Turn, latest: Boolean, retry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Text(
                    turn.prompt,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp).then(if (latest) Modifier.testTag("last_prompt") else Modifier),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(turn.model, style = Mono.copy(fontSize = MaterialTheme.typography.labelMedium.fontSize), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (turn.reasoning.isNotBlank()) Thinking(turn, latest)
            if (turn.reply.isNotEmpty()) {
                SelectionContainer {
                    Text(turn.reply, style = MaterialTheme.typography.bodyLarge, modifier = if (latest) Modifier.testTag("answer") else Modifier)
                }
            }
            Footer(turn, latest, retry)
        }
    }
}

@Composable
private fun Thinking(turn: Turn, latest: Boolean) {
    var open by remember(turn.id) { mutableStateOf(true) }
    // Open while the model thinks; folded away once an answer starts, a tap away. A model that
    // ends without answering leaves its thinking open: that is all there is to read.
    LaunchedEffect(turn.reply.isNotEmpty()) { if (turn.reply.isNotEmpty()) open = false }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column(Modifier.clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (turn.phase == TurnPhase.THINKING) "Thinking…" else "Thought",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = if (open) "Hide thinking" else "Show thinking")
            }
            if (open) {
                Text(
                    turn.reasoning.trim(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp).then(if (latest) Modifier.testTag("reasoning") else Modifier),
                )
            }
        }
    }
}

@Composable
private fun Footer(turn: Turn, latest: Boolean, retry: () -> Unit) {
    val tones = LocalTones.current
    val tag = if (latest) Modifier.testTag("metrics") else Modifier
    when (turn.phase) {
        TurnPhase.WAITING -> {
            val p = turn.promptProgress
            if (p != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Meta("Reading the conversation · ${(p * 100).toInt()}%", tag)
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(3.dp))
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) { Dots(); Spacer(Modifier.size(8.dp)); Meta("Waiting for the model", tag) }
            }
        }
        TurnPhase.THINKING -> Meta("The answer follows the thinking", tag)
        TurnPhase.ANSWERING -> Meta("Answering…", tag)
        TurnPhase.DONE -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Meta(turn.stats?.words() ?: "Done", tag)
            val cut = turn.stats?.finishReason == "length"
            val warning = when {
                turn.reply.isBlank() && cut -> "Ran out of reply length while thinking, before answering. Raise Longest reply in Settings."
                turn.reply.isBlank() && turn.reasoning.isNotBlank() -> "The model stopped while still thinking and gave no separate answer."
                turn.reply.isBlank() -> "The model returned an empty answer."
                cut -> "Cut off at the reply length limit (Settings)."
                else -> null
            }
            warning?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = tones.attention.color, modifier = if (latest) Modifier.testTag("warning") else Modifier)
            }
        }
        TurnPhase.STOPPED -> Meta("Stopped after ${turn.chunks} chunks", tag)
        TurnPhase.FAILED -> Surface(shape = RoundedCornerShape(12.dp), color = tones.failed.container, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(turn.error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = tag)
                turn.errorCode?.let { Text(it, style = Mono, color = MaterialTheme.colorScheme.onErrorContainer, modifier = if (latest) Modifier.testTag("error_code") else Modifier) }
                if (latest) TextButton(onClick = retry, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("retry")) { Text("Try again") }
            }
        }
    }
}

@Composable
private fun Meta(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)

@Composable
private fun Dots() {
    val pulse = rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) { i ->
            val a by pulse.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(600, delayMillis = i * 150), RepeatMode.Reverse),
                label = "dot$i",
            )
            Box(Modifier.size(6.dp).alpha(a).background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
        }
    }
}

@Composable
private fun Composer(state: UiState, vm: ChatViewModel) {
    var text by rememberSaveable { mutableStateOf("") }
    val model = state.selected
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (model?.canReason == true) {
                Row(Modifier.padding(start = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = state.settings.thinking,
                        onClick = { vm.updateSettings { it.copy(thinking = !it.thinking) } },
                        label = { Text("Think first") },
                        leadingIcon = if (state.settings.thinking) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        modifier = Modifier.testTag("thinking"),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        if (state.settings.thinking) "Slower, often better on puzzles" else "Answers directly",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(if (model != null) "Message ${model.id}" else "Message", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    maxLines = 5,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f).testTag("prompt"),
                )
                Spacer(Modifier.size(8.dp))
                if (state.streaming) {
                    FilledIconButton(
                        onClick = vm::stop,
                        // Material's core icons have no stop square; it is drawn, and named here.
                        modifier = Modifier.size(52.dp).testTag("stop").semantics { contentDescription = "Stop" },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.onSurface),
                    ) {
                        Box(Modifier.size(14.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(3.dp)))
                    }
                } else {
                    FilledIconButton(
                        onClick = { if (vm.send(text)) text = "" },
                        enabled = state.ready && text.isNotBlank(),
                        modifier = Modifier.size(52.dp).testTag("send"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                }
            }
        }
    }
}
