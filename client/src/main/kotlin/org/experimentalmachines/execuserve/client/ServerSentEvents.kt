package org.experimentalmachines.execuserve.client

import java.io.BufferedReader

/**
 * Server-sent events, as far as ExecuServe uses them: `data:` lines, blank-line separated,
 * `:` comments (its keep-alives), and `data: [DONE]` at the end.
 */
internal object ServerSentEvents {
    const val DONE = "[DONE]"

    /**
     * Reads one event's data from [reader], joining multi-line data with newlines as the
     * spec says. Returns null at the end of the stream. Comments and other fields are skipped.
     */
    fun next(reader: BufferedReader): String? {
        val data = StringBuilder()
        var sawData = false
        while (true) {
            val line = reader.readLine() ?: return if (sawData) data.toString() else null
            when {
                line.isEmpty() -> if (sawData) return data.toString()
                line.startsWith(":") -> Unit
                line.startsWith("data:") -> {
                    if (sawData) data.append('\n')
                    data.append(line.removePrefix("data:").removePrefix(" "))
                    sawData = true
                }
                else -> Unit // event:, id:, retry: — ExecuServe's chat stream sends none.
            }
        }
    }
}
