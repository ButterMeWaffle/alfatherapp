package app.hermesandroid.auto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import app.hermesandroid.net.HermesEvent
import app.hermesandroid.chat.Subagent
import app.hermesandroid.voice.VoiceJob
import app.hermesandroid.sessions.SessionRow
import org.junit.Assert.*
import org.junit.Test

class CarContentTest {
    private fun row(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test fun filtersSystemThoughtToolAndHiddenRowsButKeepsCompleteAssistantText() {
        val rows = listOf(
            row("""{"id":1,"role":"system","content":"System notice"}"""),
            row("""{"id":2,"role":"assistant","reasoning":"Thinking","content":""}"""),
            row("""{"id":3,"role":"assistant","content":"Running a command","tool_calls":[{"id":"tool"}]}"""),
            row("""{"id":4,"role":"tool","content":"Command output"}"""),
            row("""{"id":5,"role":"assistant","display_kind":"hidden","content":"Internal result"}"""),
            row("""{"id":6,"role":"user","content":"My request"}"""),
            row("""{"id":7,"role":"assistant","content":[{"type":"thinking","text":"Private thought"},{"type":"text","text":"The full "},{"type":"text","text":"answer."}],"timestamp":100}"""),
        )
        assertEquals(listOf(CarReply("7", "The full answer.", 100_000)), carReplies(rows))
    }

    @Test fun streamsOnlyTheFinalSegmentAfterToolsAndNeverHiddenOrFailedTurns() {
        val turn = CarTurn()
        fun event(type: String, payload: String = "{}") = turn.accept(HermesEvent(type, "session", row(payload)))
        assertNull(event("message.start"))
        assertNull(event("message.delta", """{"text":"I will run a command"}"""))
        assertNull(event("tool.start"))
        assertNull(event("reasoning.delta", """{"text":"Thought"}"""))
        assertNull(event("message.delta", """{"text":"The actual answer"}"""))
        assertEquals(CarAnswer("The actual answer"), event("message.complete"))
        event("message.start", """{"display_kind":"hidden"}""")
        event("message.delta", """{"text":"Private system result"}""")
        assertNull(event("message.complete"))
        event("message.start")
        event("message.delta", """{"text":"Partial answer"}""")
        assertNull(event("message.complete", """{"status":"error"}"""))
        event("message.start")
        event("message.interim", """{"text":"Progress"}""")
        assertNull(event("message.complete", """{"response_previewed":true,"text":"Progress"}"""))
        assertEquals(CarAnswer("Complete answer"), event("message.complete", """{"content":[{"type":"text","text":"Complete answer"}]}"""))
        event("message.start")
        event("message.delta", """{"text":"Complete"}""")
        assertEquals(CarAnswer("Complete answer"), event("message.complete", """{"text":"Complete answer"}"""))
    }

    @Test fun historyKeepsIndividualExchangesAndExcludesPrivateControlContext() {
        val rows = listOf(
            row("""{"id":1,"role":"user","content":"<system-reminder>private screen</system-reminder>First question"}"""),
            row("""{"id":2,"role":"assistant","content":"First answer"}"""),
            row("""{"id":3,"role":"user","content":"[Result: private tool result]"}"""),
            row("""{"id":4,"role":"user","content":"<system-reminder>unclosed private screen"}"""),
            row("""{"id":5,"role":"user","display_kind":"hidden","content":"Hidden"}"""),
            row("""{"id":6,"role":"assistant","content":"Tool commentary","tool_calls":[{"id":"tool"}]}"""),
            row("""{"id":7,"role":"user","content":"Second question"}"""),
            row("""{"id":8,"role":"assistant","content":"Second answer"}"""),
            row("""{"id":9,"role":"user","content":"Pending question"}"""),
        )
        val pairs = carExchanges(carHistory(rows))
        assertEquals(listOf("First question", "Second question", "Pending question"), pairs.map { it.question?.text })
        assertEquals(listOf("First answer", "Second answer", null), pairs.map { it.answer?.text })
    }

    @Test fun hidesSyntheticUserLogsWithoutMislabelingTheirAnswers() {
        val rows = listOf(
            row("""{"id":1,"role":"user","content":"Real question"}"""),
            row("""{"id":2,"role":"user","content":"[IMPORTANT: Background process proc_example completed normally.\nOutput:\nprivate log]"}"""),
            row("""{"id":3,"role":"assistant","content":"The task finished."}"""),
            row("""{"id":4,"role":"user","content":"[IMPORTANT: 2 background processes completed for this session.\nprivate logs]"}"""),
            row("""{"id":5,"role":"user","content":"[ASYNC DELEGATION COMPLETE: private details]"}"""),
            row("""{"id":6,"role":"user","content":"[IMPORTANT: Please explain this warning]"}"""),
            row("""{"id":7,"role":"assistant","content":"A genuine response."}"""),
        )
        val messages = carHistory(rows)
        assertTrue(messages.filter { it.role == CarRole.Internal }.all { it.text.isEmpty() })
        val exchanges = carExchanges(messages)
        assertEquals(3, exchanges.size)
        assertEquals("Real question", exchanges[0].question?.text)
        assertNull(exchanges[0].answer)
        assertNull(exchanges[1].question)
        assertEquals("The task finished.", exchanges[1].answer?.text)
        assertEquals("[IMPORTANT: Please explain this warning]", exchanges[2].question?.text)
        assertEquals("A genuine response.", exchanges[2].answer?.text)
    }

    @Test fun historyReconcilesLiveMessagesWithSnapshotsWithoutLosingOrDuplicatingThem() {
        fun message(id: String, role: CarRole, text: String) = CarHistoryMessage(id, role, text, 0)
        val buffer = CarHistoryBuffer()
        val initial = message("1", CarRole.Assistant, "Old")
        val user = message("local", CarRole.User, "Question")
        val answer = message("live", CarRole.Assistant, "Answer")
        buffer.update(listOf(initial))
        buffer.append(user)
        buffer.append(answer)
        buffer.update(listOf(initial))
        assertEquals(listOf("Old", "Question", "Answer"), buffer.messages.map { it.text })
        buffer.update(listOf(initial, message("2", CarRole.User, "Question")))
        assertEquals(listOf("Old", "Question", "Answer"), buffer.messages.map { it.text })
        buffer.update(listOf(initial, message("2", CarRole.User, "Question"), message("3", CarRole.Assistant, "Answer"),
            message("4", CarRole.User, "External"), message("5", CarRole.Assistant, "External answer")))
        assertEquals(listOf("Old", "Question", "Answer", "External", "External answer"), buffer.messages.map { it.text })
        buffer.update(listOf(message("0", CarRole.User, "Older")), older = true)
        assertEquals("Older", buffer.messages.first().text)
        buffer.clear()
        assertTrue(buffer.messages.isEmpty())
    }

    @Test fun staleSnapshotCannotConsumeAMessageThatArrivedDuringTheRequest() {
        val buffer = CarHistoryBuffer()
        val old = CarHistoryMessage("1", CarRole.Assistant, "Repeated answer", 0)
        buffer.update(listOf(old))
        val snapshot = buffer.revision
        buffer.append(CarHistoryMessage("live", CarRole.Assistant, old.text, 1))
        buffer.update(listOf(old), snapshotRevision = snapshot)
        assertEquals(2, buffer.messages.size)
        buffer.update(listOf(old, old.copy(id = "2", time = 1)))
        assertEquals(listOf("1", "2"), buffer.messages.map { it.id })
    }

    @Test fun exchangeAnchorSurvivesLoadingItsOlderQuestion() {
        val answer = CarHistoryMessage("2", CarRole.Assistant, "Answer", 0)
        val question = CarHistoryMessage("1", CarRole.User, "Question", 0)
        assertEquals(carExchanges(listOf(answer)).single().id, carExchanges(listOf(question, answer)).single().id)
    }

    @Test fun historyPagesRespectHostLimitsAndPreserveOlderExchanges() {
        val exchanges = (1..12).map {
            CarExchange(null, CarHistoryMessage("$it", CarRole.Assistant, "Answer $it", it.toLong()))
        }
        val latest = carHistoryPage(exchanges, null, 6, false)
        assertEquals(listOf("12", "11", "10", "9", "8"), latest.exchanges.map { it.id })
        assertTrue(latest.hasMore)
        val middle = carHistoryPage(exchanges, latest.exchanges.last().id, 6, false)
        assertEquals(listOf("7", "6", "5", "4", "3"), middle.exchanges.map { it.id })
        val oldest = carHistoryPage(exchanges, middle.exchanges.last().id, 6, false)
        assertEquals(listOf("2", "1"), oldest.exchanges.map { it.id })
        assertFalse(oldest.hasMore)
        assertTrue(carHistoryPage(emptyList(), null, 6, true).hasMore)
        val incoming = CarExchange(null, CarHistoryMessage("13", CarRole.Assistant, "New", 13))
        assertEquals("13", carHistoryPage(exchanges + incoming, null, 6, false).exchanges.first().id)
    }

    @Test fun historySeeksItsPreviousBoundaryWhenNewRowsShiftOffsets() {
        assertEquals(CarHistorySeek.Next, carHistorySeek((101L..220L).toList(), 100, 120, 0))
        assertEquals(CarHistorySeek.Found, carHistorySeek((1L..100L).toList(), 100, 100, 120))
        assertEquals(CarHistorySeek.Previous, carHistorySeek((1L..99L).toList(), 100, 99, 120))
        assertEquals(CarHistorySeek.AfterAnchor, carHistorySeek((100L..219L).toList(), 100, 120, 0))
        assertEquals(CarHistorySeek.Invalid, carHistorySeek(listOf(99, 101), 100, 2, 0))
    }

    @Test fun sortsLatestHistoryAndPreservesLongAnswersWithoutTruncation() {
        val full = "Complete paragraph. ".repeat(1000)
        val rows = listOf(
            row("""{"id":2,"role":"assistant","content":"$full","timestamp":1790000000000}"""),
            row("""{"id":1,"role":"assistant","content":"First","timestamp":99}"""),
        )
        val replies = carReplies(rows)
        assertEquals("First", replies.first().text)
        assertEquals(full.trim(), replies.last().text)
        assertEquals(1790000000000, replies.last().time)
    }

    @Test fun hidesWorkerSourcesAndOnlyListsActiveActions() {
        listOf("cron", "kanban", "tool", "oneshot").forEach { assertFalse(carChatSource(it)) }
        assertTrue(carChatSource("desktop"))
        listOf("running", "working", "queued", "waiting", "awaiting approval").forEach { assertTrue(activeCarAction(it)) }
        listOf("done", "error", "interrupted", "idle").forEach { assertFalse(activeCarAction(it)) }
    }

    @Test fun countsTheSameActiveActionsShownInTheBackgroundList() {
        val selected = listOf(Subagent("a", "Selected", "running", ""), Subagent("b", "Finished", "done", ""))
        val phone = listOf(Subagent("a", "Duplicate", "running", ""), Subagent("b", "Resumed", "running", ""),
            Subagent("c", "Queued", "queued", ""))
        val jobs = listOf(VoiceJob(1, "Voice", "", null), VoiceJob(2, "Finished", "", null, "done"))
        assertEquals(listOf("Selected" to "running", "Resumed" to "running", "Queued" to "queued", "Voice" to "working"),
            carActiveActions(selected, phone, jobs))
        assertTrue(carActiveActions(emptyList(), emptyList(), emptyList()).isEmpty())
    }

    @Test fun listsRunningSessionsWithoutIdleHiddenArchivedOrDuplicateRows() {
        fun session(id: String, source: String = "chat", archived: Boolean = false) =
            SessionRow(id, id, null, 0.0, source, false, archived)
        val selected = session("selected")
        val rows = listOf(selected, session("waiting"), session("idle"), session("worker", "tool"),
            session("archived", archived = true), session("pulse"))
        val states = rows.associate { it.id to "running" } + ("waiting" to "waiting") + ("idle" to "idle")
        val active = carActiveSessions(rows + rows, states, selected, true, "pulse")
        assertEquals(listOf(selected to "running", session("waiting") to "waiting"), active)
        assertEquals(listOf(selected to "running"), carActiveSessions(emptyList(), emptyMap(), selected, true, null))
    }

    @Test fun countsAnActiveVoiceSessionOnlyOnceWhileKeepingOtherBackgroundWork() {
        val row = SessionRow("stored", "Active session", null, 0.0, "chat", false)
        val sessions = listOf(row to "running")
        val jobs = listOf(VoiceJob(1, "Same work", "runtime", "stored"), VoiceJob(2, "Other work", "other", null))
        val agents = listOf(Subagent("worker", "Subagent", "running", ""))
        assertEquals(listOf("Active session" to "running", "Subagent" to "running", "Other work" to "working"),
            carActiveActions(agents, emptyList(), jobs, sessions))
    }

    @Test fun doesNotEnrichGenericPushPreviewsWithPrivateMessageText() {
        assertTrue(carPreviewMatches("The answer…", "The answer is ready."))
        assertTrue(carPreviewMatches("The answer...", "The answer is ready."))
        assertFalse(carPreviewMatches("Hermes has replied", "My private answer"))
        assertFalse(carPreviewMatches("", "My private answer"))
        assertFalse(carPreviewMatches("Ran a command", "The actual answer"))
    }

    @Test fun keepsOnlyTheFiveLatestVisibleHistoryReplies() {
        val rows = (1..10).reversed().map { id ->
            row("""{"id":$id,"role":"assistant","content":"Answer $id"}""")
        } + row("""{"id":11,"role":"assistant","display_kind":"hidden","content":"Hidden"}""")
        assertEquals((6..10).map { "Answer $it" }, carReplies(rows).map { it.text })
    }

    @Test fun boundsHistoryAndFallbackAnswersWithoutBreakingSurrogates() {
        val exact = "a".repeat(32_768)
        val long = "b".repeat(32_767) + "\uD83D\uDE00"
        val rows = listOf(
            JsonObject(mapOf("id" to JsonPrimitive("1"), "role" to JsonPrimitive("assistant"), "content" to JsonPrimitive(exact))),
            JsonObject(mapOf("id" to JsonPrimitive("2"), "role" to JsonPrimitive("assistant"), "content" to JsonPrimitive(long))),
        )
        val replies = carReplies(rows)
        assertEquals(exact, replies[0].text)
        assertFalse(replies[0].truncated)
        assertEquals("b".repeat(32_767), replies[1].text)
        assertTrue(replies[1].truncated)
        val history = carHistory(rows)
        assertEquals(exact, history[0].text)
        assertFalse(history[0].truncated)
        assertEquals("b".repeat(32_767), history[1].text)
        assertTrue(history[1].truncated)
        val fallback = CarTurn().accept(HermesEvent("message.complete", "session", JsonObject(mapOf("text" to JsonPrimitive(long)))))
        assertEquals(CarAnswer("b".repeat(32_767), true), fallback)
    }

    @Test fun boundsStreamingAcrossDeltasAndResetsAfterToolEvents() {
        val turn = CarTurn()
        fun event(type: String, text: String = "") = turn.accept(
            HermesEvent(type, "session", JsonObject(mapOf("text" to JsonPrimitive(text))))
        )
        event("message.start")
        event("message.delta", "x".repeat(32_768))
        assertEquals(CarAnswer("x".repeat(32_768)), event("message.complete"))
        event("message.start")
        event("message.delta", "x".repeat(32_767) + "\uD83D")
        event("message.delta", "\uDE00")
        assertEquals(CarAnswer("x".repeat(32_767), true), event("message.complete"))
        event("message.start")
        event("message.delta", "z".repeat(32_769))
        event("tool.start")
        event("message.delta", "final")
        assertEquals(CarAnswer("final"), event("message.complete"))
    }
}
