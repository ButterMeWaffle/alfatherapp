package app.hermesandroid.auto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import app.hermesandroid.net.HermesEvent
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
