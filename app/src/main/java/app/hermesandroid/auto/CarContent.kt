package app.hermesandroid.auto

import app.hermesandroid.net.HermesEvent
import app.hermesandroid.net.bool
import app.hermesandroid.net.num
import app.hermesandroid.net.str
import app.hermesandroid.chat.Subagent
import app.hermesandroid.chat.ChatState
import app.hermesandroid.voice.VoiceJob
import app.hermesandroid.sessions.SessionRow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal const val CAR_HIDDEN_SOURCES = "cron,kanban,tool,oneshot"

internal fun carChatSource(source: String) = source !in CAR_HIDDEN_SOURCES.split(',')

internal data class CarAnswer(val text: String, val truncated: Boolean = false)
internal data class CarReply(val id: String, val text: String, val time: Long, val truncated: Boolean = false)
internal enum class CarRole { User, Assistant, Internal }
internal data class CarHistoryMessage(val id: String, val role: CarRole, val text: String, val time: Long, val truncated: Boolean = false)
internal data class CarExchange(val question: CarHistoryMessage?, val answer: CarHistoryMessage?) {
    val id get() = answer?.id ?: requireNotNull(question).id
}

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

private fun carAnswerOf(content: JsonElement?): CarAnswer =
    CarAnswerBuffer().also { appendCarText(it, content) }.answer()

private val syntheticUserPrefixes = listOf(
    "[System:", "[CONTEXT", "[PRIOR CONTEXT", "[IMPORTANT: Background", "[Your active task list",
    "[Planning state preserved", "[ASYNC DELEGATION", "[OUT-OF-BAND", "Cronjob Response:",
)
private val backgroundBatch = Regex("^\\[IMPORTANT: \\d+ background processes completed\\b")

private fun syntheticCarUser(text: String) =
    syntheticUserPrefixes.any { text.startsWith(it) } || backgroundBatch.containsMatchIn(text)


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

/** Visible chat text only; never show the screen context embedded in a control prompt. */
internal fun carHistory(rows: List<JsonObject>): List<CarHistoryMessage> =
    rows.sortedBy { it.num("id") ?: it.num("timestamp") ?: 0.0 }.mapNotNull { row ->
        if (hiddenCarText(row)) return@mapNotNull null
        val role = when (row.str("role")) {
            "user" -> CarRole.User
            "assistant" -> {
                if (!(row["tool_calls"] as? JsonArray).isNullOrEmpty()) return@mapNotNull null
                CarRole.Assistant
            }
            else -> return@mapNotNull null
        }
        val answer = carAnswerOf(row["content"] ?: row["text"])
        val raw = answer.text
        if (role == CarRole.User && raw.startsWith("<system-reminder>") && !raw.contains("</system-reminder>"))
            return@mapNotNull null
        val text = (if (role == CarRole.User) ChatState.userWords(raw) else raw).trim()
        if (text.isEmpty() || (role == CarRole.User && text.startsWith("[Result:"))) return@mapNotNull null
        val timestamp = row.num("timestamp") ?: row.num("created_at") ?: 0.0
        val internal = role == CarRole.User && syntheticCarUser(text)
        CarHistoryMessage(row.str("id") ?: timestamp.toString(), if (internal) CarRole.Internal else role,
            if (internal) "" else text,
            (if (timestamp > 4e10) timestamp else timestamp * 1000).toLong(), answer.truncated && !internal)
    }

internal fun carExchanges(messages: List<CarHistoryMessage>): List<CarExchange> {
    val result = mutableListOf<CarExchange>()
    var pendingQuestion = false
    messages.forEach { message ->
        when (message.role) {
            CarRole.User -> { result += CarExchange(message, null); pendingQuestion = true }
            CarRole.Internal -> pendingQuestion = false
            CarRole.Assistant -> {
                if (pendingQuestion) result[result.lastIndex] = result.last().copy(answer = message)
                else result += CarExchange(null, message)
                pendingQuestion = false
            }
        }
    }
    return result
}

internal data class CarHistoryPage(val exchanges: List<CarExchange>, val hasMore: Boolean)

internal fun carHistoryPage(exchanges: List<CarExchange>, beforeId: String?, limit: Int, hasOlder: Boolean): CarHistoryPage {
    val end = beforeId?.let { id -> exchanges.indexOfFirst { it.id == id }.takeIf { it >= 0 } } ?: exchanges.size
    val hasMore = end > limit || hasOlder
    val start = maxOf(0, end - (limit - if (hasMore) 1 else 0))
    return CarHistoryPage(exchanges.subList(start, end).asReversed(), start > 0 || hasOlder)
}

internal enum class CarHistorySeek { Found, AfterAnchor, Next, Previous, Invalid }

internal fun carHistorySeek(ids: List<Long>, anchor: Long, count: Int, offset: Int): CarHistorySeek = when {
    anchor in ids && (ids.any { it < anchor } || count < 120) -> CarHistorySeek.Found
    anchor in ids -> CarHistorySeek.AfterAnchor
    ids.isNotEmpty() && ids.all { it > anchor } && count == 120 -> CarHistorySeek.Next
    ids.isNotEmpty() && ids.all { it < anchor } && offset > 0 -> CarHistorySeek.Previous
    else -> CarHistorySeek.Invalid
}

internal class CarHistoryBuffer {
    private data class Pending(val message: CarHistoryMessage, val anchor: String?, val revision: Int)
    private var persisted = emptyList<CarHistoryMessage>()
    private val pending = mutableListOf<Pending>()
    var revision = 0
        private set
    val messages get() = persisted + pending.map { it.message }

    fun clear() { persisted = emptyList(); pending.clear(); revision = 0 }
    fun append(message: CarHistoryMessage) { pending += Pending(message, persisted.lastOrNull()?.id, ++revision) }

    fun update(server: List<CarHistoryMessage>, older: Boolean = false, snapshotRevision: Int = revision) {
        val updates = server.associateBy { it.role to it.id }
        persisted = if (older) (server + persisted).distinctBy { it.role to it.id }
            else (persisted.map { updates[it.role to it.id] ?: it } + server).distinctBy { it.role to it.id }
        var cursor = 0
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (item.revision > snapshotRevision) continue
            val anchorIndex = item.anchor?.let { id -> persisted.indexOfLast { it.id == id } } ?: -1
            if (item.anchor != null && anchorIndex < 0) continue
            val start = maxOf(cursor, anchorIndex + 1)
            val found = (start until persisted.size).firstOrNull {
                persisted[it].role == item.message.role && persisted[it].text == item.message.text
            } ?: continue
            cursor = found + 1
            iterator.remove()
        }
    }
}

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
                    else text.answer().let { streamed ->
                        val complete = carAnswerOf(p["text"] ?: p["content"] ?: p["rendered"])
                        when {
                            streamed.truncated -> streamed
                            streamed.text.isNotBlank() -> if (complete.text.startsWith(streamed.text) &&
                                complete.text.length > streamed.text.length) complete else streamed
                            p.bool("response_previewed") == true || p.bool("response_reused") == true -> null
                            complete.text.isNotBlank() || complete.truncated -> complete
                            else -> null
                        }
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

internal fun carActiveSessions(
    sessions: List<SessionRow>, running: Map<String, String>, selected: SessionRow?, selectedRunning: Boolean,
    homeChatId: String?,
): List<Pair<SessionRow, String>> =
    (listOfNotNull(selected) + sessions).distinctBy { it.id }
        .filter { carChatSource(it.source) && !it.archived && it.id != homeChatId }
        .mapNotNull { row ->
            val status = if (selectedRunning && row.id == selected?.id) "running" else running[row.id]
            status?.takeIf(::activeCarAction)?.let { row to it }
        }

internal fun carActiveActions(
    agents: List<Subagent>, phoneAgents: List<Subagent>, jobs: List<VoiceJob>,
    sessions: List<Pair<SessionRow, String>> = emptyList(),
): List<Pair<String, String>> {
    val sessionIds = sessions.map { it.first.id }.toSet()
    return sessions.map { (row, status) -> row.title to status } +
        (agents + phoneAgents).filter { activeCarAction(it.status) }.distinctBy { it.id }.map { it.goal to it.status } +
        jobs.filter { activeCarAction(it.status) && it.sessionId !in sessionIds && it.storedId !in sessionIds }
            .map { it.request to it.status }
}

internal fun carPreviewMatches(preview: String, reply: String): Boolean {
    val prefix = preview.trim().removeSuffix("…").removeSuffix("...").trimEnd()
    return prefix.isNotEmpty() && reply.startsWith(prefix)
}
