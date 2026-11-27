package org.experimentalmachines.execuserve.demo

import org.experimentalmachines.execuserve.client.ModelInfo
import org.experimentalmachines.execuserve.client.ServerStatus
import java.util.Locale

/** The processor a model's file runs on, in ExecuServe's own words. */
val ModelInfo.processor: String get() = when (backend) {
    "executorch-xnnpack" -> "CPU"
    "executorch-vulkan" -> "GPU"
    "executorch-qnn" -> "NPU (Qualcomm)"
    "executorch-neuropilot" -> "NPU (MediaTek)"
    else -> backend.removePrefix("executorch-")
}

val ModelInfo.canChat: Boolean get() = ChatViewModel.CHAT in capabilities
val ModelInfo.canReason: Boolean get() = ChatViewModel.REASONING in capabilities

fun bytes(n: Long): String = when {
    n >= 1_000_000_000 -> String.format(Locale.US, "%.1f GB", n / 1e9)
    n >= 1_000_000 -> String.format(Locale.US, "%.0f MB", n / 1e6)
    else -> String.format(Locale.US, "%.0f KB", n / 1e3)
}

fun window(tokens: Int?): String? = tokens?.let { if (it % 1024 == 0) "${it / 1024}K window" else "$it-token window" }

/** One line under a model's name: who made it, where it runs, how big, how much it can read. */
fun ModelInfo.summary(): String = listOfNotNull(ownedBy.takeIf { it.isNotBlank() }, processor, bytes(sizeBytes), window(contextLength)).joinToString(" · ")

/** ExecuServe's lane and admission, in words; null words mean the server is simply ready. */
fun ServerStatus.words(): String = when {
    admission == "paused_thermal" -> "Paused: the phone is hot"
    admission == "paused_battery" -> "Paused: battery is low"
    lane == "wedged" || admission == "wedged" -> "Not responding"
    lane == "loading" -> "Loading a model"
    lane == "prefilling" -> "Reading a prompt"
    lane == "generating" -> "Answering"
    lane == "stopped" || admission == "stopped" -> "Stopping"
    queued > 0 -> "$queued waiting"
    else -> "Ready"
}

fun ms(n: Long): String = if (n >= 10_000) String.format(Locale.US, "%.1f s", n / 1000.0) else "$n ms"

fun TurnStats.words(): String = buildList {
    firstTokenMs?.let { add("First token ${ms(it)}") }
    add("$completionTokens tokens")
    tokensPerSecond?.takeIf { it > 0 }?.let { add(String.format(Locale.US, "%.1f tok/s", it)) }
    add("Cached $cachedTokens of $promptTokens")
}.joinToString(" · ")
