package app.hermesandroid.auto

import app.hermesandroid.net.HermesEvent
import app.hermesandroid.net.bool
import app.hermesandroid.net.num
import app.hermesandroid.net.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal const val CAR_HIDDEN_SOURCES = "cron,kanban,tool,oneshot"

internal fun carChatSource(source: String) = source !in CAR_HIDDEN_SOURCES.split(',')

internal data class CarAnswer(val text: String, val truncated: Boolean = false)
internal data class CarReply(val id: String, val text: String, val time: Long, val truncated: Boolean = false)

private fun hiddenCarText(row: JsonObject) =
    row.str("display_kind") in setOf("hidden", "thought", "reasoning", "tool")

private const val MAX_CAR_REPLY_LENGTH = 32_768

private class CarAnswerBuffer {
    private val text = StringBuilder()
    var truncated = false
        private set

    fun clear() { text.clear(); truncated = false }
    fun append(value: String) {
        val count = minOf(value.length, MAX_CAR_REPLY_LENGTH - text.length)
        text.append(value, 0, count)
        if (count < value.length) truncated = true
    }

    fun answer(): CarAnswer {
        if (truncated && text.isNotEmpty() && text.last().isHighSurrogate()) text.deleteCharAt(text.lastIndex)
        return CarAnswer(text.toString().trim(), truncated)
    }
}

private fun appendCarText(buffer: CarAnswerBuffer, content: JsonElement?) {
    if (buffer.truncated) return
    when (content) {
        is JsonPrimitive -> if (content.isString) buffer.append(content.contentOrNull.orEmpty())
        is JsonArray -> content.forEach { appendCarText(buffer, it) }
        is JsonObject -> if (content.str("type") in setOf(null, "text", "output_text"))
            buffer.append(content.str("text").orEmpty())
        else -> Unit
    }
}

/** Only assistant text, never thought blocks, tool calls/results or system notes. */
internal fun carReplies(rows: List<JsonObject>): List<CarReply> =
    rows.sortedBy { it.num("id") ?: it.num("timestamp") ?: 0.0 }.asReversed().asSequence().mapNotNull { row ->
        if (row.str("role") != "assistant" || hiddenCarText(row) ||
            !(row["tool_calls"] as? JsonArray).isNullOrEmpty()) return@mapNotNull null
        val buffer = CarAnswerBuffer()
        appendCarText(buffer, row["content"] ?: row["text"])
        val answer = buffer.answer()
        if (answer.text.isEmpty() && !answer.truncated) return@mapNotNull null
        val timestamp = row.num("timestamp") ?: row.num("created_at") ?: 0.0
        CarReply(row.str("id") ?: timestamp.toString(), answer.text,
            (if (timestamp > 4e10) timestamp else timestamp * 1000).toLong(), answer.truncated)
    }.take(5).toList().asReversed()

/** Buffer only the final assistant segment; never expose streaming tool commentary or reasoning. */
internal class CarTurn {
    private val text = CarAnswerBuffer()
    private var hidden = false
    fun clear() { text.clear(); hidden = false }
    fun accept(event: HermesEvent): CarAnswer? {
        val p = event.payload
        when (event.type) {
            "message.start" -> { clear(); hidden = hiddenCarText(p) || p.str("role")?.let { it != "assistant" } == true }
            "message.delta" -> if (!hidden && !hiddenCarText(p)) p.str("text")?.let { text.append(it) }
            "tool.start", "tool_call", "message.interim" -> text.clear()
            "message.complete" -> {
                val reply = if (hidden || hiddenCarText(p) || p.str("status") in setOf("error", "interrupted")) null
                    else text.answer().let { answer ->
                        if (answer.text.isNotBlank() || answer.truncated) answer
                        else if (p.bool("response_previewed") == true || p.bool("response_reused") == true) null
                        else CarAnswerBuffer().also { appendCarText(it, p["text"] ?: p["content"] ?: p["rendered"]) }
                            .answer().takeIf { it.text.isNotBlank() || it.truncated }
                    }
                clear()
                return reply
            }
            "error" -> clear()
        }
        return null
    }
}

internal fun activeCarAction(status: String) =
    status in setOf("running", "working", "queued", "waiting", "awaiting approval")
