package org.experimentalmachines.execuserve.demo

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.experimentalmachines.execuserve.client.ModelInfo
import java.util.Locale
import kotlin.math.roundToInt

/** Every model ExecuServe has installed, with what it holds in memory: choose the one this app asks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(state: UiState, vm: ChatViewModel, outside: Outside, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.tagsAsIds().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Models", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Installed in ExecuServe on this phone",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = vm::refreshNow, modifier = Modifier.testTag("refresh_models")) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                }
            }
            state.serverError?.let { error ->
                Surface(shape = RoundedCornerShape(12.dp), color = LocalTones.current.failed.container) {
                    Text(error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp).testTag("model_error"))
                }
            }
            if (state.models.isEmpty()) {
                Text(
                    if (state.modelsLoaded) "No models are installed yet." else "Connect to ExecuServe to see its models.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.models.forEach { model ->
                ModelRow(model = model, selected = model.id == state.selectedId, onSelect = { vm.select(model.id); onDismiss() })
            }
            state.status?.broken?.takeIf { it.isNotEmpty() }?.let { broken ->
                Text("Failed to load", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                broken.forEach { (id, reason) ->
                    Text("$id: $reason", style = MaterialTheme.typography.bodySmall, color = LocalTones.current.failed.color)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
            Text(
                "Choosing a model only changes what this app asks for. Other apps on this phone use the same models, " +
                    "so Local Chat never loads or unloads them: ExecuServe loads a model when a message asks for it, and " +
                    "decides what stays in memory. With room for one model, your first message to another one takes the " +
                    "place of the model in memory, and its next user waits while it loads again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("sharing_note"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Install or manage models in ExecuServe",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = outside.openExecuServe) { Text("Open ExecuServe") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRow(model: ModelInfo, selected: Boolean, onSelect: () -> Unit) {
    val tones = LocalTones.current
    Surface(
        onClick = onSelect,
        enabled = model.canChat,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surface,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("model:${model.id}"),
    ) {
        Column(Modifier.padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 12.dp).alpha(if (model.canChat) 1f else 0.6f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected, onClick = onSelect, enabled = model.canChat)
                Column(Modifier.weight(1f)) {
                    Text(model.id, style = Mono.copy(fontWeight = FontWeight.Medium, fontSize = MaterialTheme.typography.bodyLarge.fontSize))
                    Text(model.summary(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // What ExecuServe holds, read only: memory is ExecuServe's to manage, for every app.
            FlowRow(
                Modifier.padding(start = 12.dp, top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Label(if (model.loaded) "In memory" else "Not in memory", if (model.loaded) tones.good else tones.idle, dot = true, tag = "memory:${model.id}")
                if (model.canReason) Label("Reasoning", tones.idle)
                if ("tools" in model.capabilities) Label("Tools", tones.idle)
                if (!model.canChat) Label("Completions only", tones.attention)
            }
        }
    }
}

@Composable
private fun Label(text: String, tone: Tone, dot: Boolean = false, tag: String? = null) {
    Surface(shape = RoundedCornerShape(8.dp), color = tone.container) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            if (dot) {
                Box(Modifier.size(6.dp).background(tone.color, CircleShape))
                Spacer(Modifier.size(5.dp))
            }
            Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, modifier = tag?.let { Modifier.testTag(it) } ?: Modifier)
        }
    }
}

/** Where ExecuServe is, the key, and how replies are made. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(state: UiState, vm: ChatViewModel, outside: Outside, onDismiss: () -> Unit) {
    val s = state.settings
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.tagsAsIds().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.titleLarge)

            Section("Connection")
            var port by remember(s.port) { mutableStateOf(s.port.toString()) }
            val portValue = port.toIntOrNull()?.takeIf { it in 1..65535 }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5) },
                    label = { Text("ExecuServe port") },
                    prefix = { Text("127.0.0.1:", style = Mono) },
                    singleLine = true,
                    textStyle = Mono,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("settings_port"),
                )
                Spacer(Modifier.size(8.dp))
                Button(onClick = { portValue?.let { p -> vm.updateSettings { it.copy(port = p) } } }, enabled = portValue != null && portValue != s.port) { Text("Use") }
            }
            Note("Local Chat addresses only ExecuServe on this phone, at 127.0.0.1. ExecuServe reports its port when it starts; change this only if you moved it.")
            Text("API key", style = MaterialTheme.typography.labelLarge)
            KeyField(s.apiKey, tag = "settings_api_key", onSave = { key -> vm.updateSettings { it.copy(apiKey = key) } })
            Note(
                when (state.keyState) {
                    KeyState.ACCEPTED -> "Accepted. Kept in this app's private storage, never backed up. Use a key made for this app alone, so its requests stay its own and it can be revoked by itself."
                    KeyState.REFUSED -> "ExecuServe refused this key."
                    KeyState.UNCHECKED -> "Not checked yet."
                    KeyState.MISSING -> "Create one in ExecuServe → Settings → API keys."
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.phase == ServerPhase.STOPPED) OutlinedButton(onClick = outside.start) { Text("Start ExecuServe") }
                if (s.apiKey.isNotBlank()) OutlinedButton(onClick = vm::forgetKey, modifier = Modifier.testTag("forget_key")) { Text("Forget key") }
            }

            Section("Replies")
            OutlinedTextField(
                value = s.systemPrompt,
                onValueChange = { text -> vm.updateSettings { it.copy(systemPrompt = text) } },
                label = { Text("System prompt") },
                placeholder = { Text("For example: Answer briefly.") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth().testTag("system_prompt"),
            )

            // Values snap as the thumb moves (0.1 and 64 tokens); the track shows no tick marks.
            var temperature by remember(s.temperature) { mutableFloatStateOf(s.temperature) }
            Setting("Temperature", String.format(Locale.US, "%.1f", temperature))
            Slider(
                value = temperature,
                onValueChange = { temperature = (it * 10).roundToInt() / 10f },
                onValueChangeFinished = { vm.updateSettings { it.copy(temperature = temperature) } },
                valueRange = 0f..1.5f,
                modifier = Modifier.testTag("temperature"),
            )
            Note("0 gives the same answer every time; higher varies more. ExecuServe ignores other sampling settings.")

            val limit = state.selected?.contextLength ?: 2048
            var maxTokens by remember(s.maxTokens) { mutableFloatStateOf(s.maxTokens.toFloat()) }
            Setting("Longest reply", "${maxTokens.roundToInt()} tokens")
            Slider(
                value = maxTokens.coerceIn(64f, 4096f),
                onValueChange = { maxTokens = ((it / 64).roundToInt() * 64).toFloat() },
                onValueChangeFinished = { vm.updateSettings { it.copy(maxTokens = maxTokens.roundToInt()) } },
                valueRange = 64f..4096f,
                modifier = Modifier.testTag("max_tokens"),
            )
            Note("Prompt and reply share the model's window (${window(limit) ?: "$limit tokens"} for ${state.selected?.id ?: "this model"}); a longer limit is cut to fit.")

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Think before answering", style = MaterialTheme.typography.bodyLarge)
                    Note(
                        if (state.selected?.canReason == true) "Qwen3 and SmolLM3 can reason first. The thinking shows above the answer."
                        else "${state.selected?.id ?: "This model"} does not reason; the setting applies to models that do.",
                    )
                }
                Switch(checked = s.thinking, onCheckedChange = { on -> vm.updateSettings { it.copy(thinking = on) } }, modifier = Modifier.testTag("settings_thinking"))
            }

            Section("About")
            Note(
                listOfNotNull(
                    state.status?.version?.let { "ExecuServe $it" },
                    "execuserve-client 0.1.1 (Maven Central)",
                    "IBM Plex, SIL Open Font License",
                ).joinToString(" · "),
            )
        }
    }
}

/** A sheet is a window of its own: the screen's tags-as-ids setting does not reach it. */
@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.tagsAsIds() = semantics { testTagsAsResourceId = true }

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(4.dp))
    Text(title.uppercase(Locale.ROOT), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Setting(name: String, value: String) = Row(Modifier.fillMaxWidth()) {
    Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
