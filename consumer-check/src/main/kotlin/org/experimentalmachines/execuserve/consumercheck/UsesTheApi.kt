package org.experimentalmachines.execuserve.consumercheck

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import kotlinx.coroutines.flow.Flow
import org.experimentalmachines.execuserve.client.ChatEvent
import org.experimentalmachines.execuserve.client.ChatMessage
import org.experimentalmachines.execuserve.client.ChatRequest
import org.experimentalmachines.execuserve.client.ExecuServe
import org.experimentalmachines.execuserve.client.ExecuServeClient
import org.experimentalmachines.execuserve.client.ExecuServeException
import org.experimentalmachines.execuserve.client.StartExecuServe
import org.experimentalmachines.execuserve.client.StartResult

/** Every public type an app touches, with only :client on the classpath. */
class UsesTheApi : ComponentActivity() {
    val start: ActivityResultLauncher<String?> = registerForActivityResult(StartExecuServe()) { result: StartResult ->
        when (result) {
            is StartResult.Running -> result.openAiBaseUrl
            is StartResult.NotStarted -> result.reason
        }
    }

    suspend fun everything(key: String): String {
        val client: ExecuServeClient = ExecuServe.localClient(key)
        val status = client.status()
        val stream: Flow<ChatEvent> = client.chatStream(ChatRequest("m", listOf(ChatMessage.user("hi"))))
        val text = StringBuilder()
        try {
            stream.collect { event ->
                when (event) {
                    is ChatEvent.Content -> text.append(event.text)
                    is ChatEvent.Reasoning, is ChatEvent.PromptProgress, is ChatEvent.Finished, is ChatEvent.Completed -> Unit
                }
            }
        } catch (failure: ExecuServeException) {
            if (failure.isRetryable) text.append(failure.retryAfterSeconds)
        }
        return status.rawJson + text
    }
}
