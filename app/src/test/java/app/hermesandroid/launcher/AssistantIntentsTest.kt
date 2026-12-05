package app.hermesandroid.launcher

import android.content.Intent
import android.net.Uri
import app.hermesandroid.HermesApp
import app.hermesandroid.R
import app.hermesandroid.graph
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = HermesApp::class)
class AssistantIntentsTest {
    private fun parse(uri: String, action: String = Intent.ACTION_VIEW) =
        parseAssistantIntent(Intent(action, Uri.parse(uri)))

    @Test fun routesDirectAndInventoryRequestsWithoutChangingLegacyConnectLinks() {
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.NewChat), parse("allfather://assistant/new-chat"))
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.Conversation), parse("allfather://assistant/conversation"))
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.NewChat), parse("allfather://assistant/feature?feature=new_chat"))
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.Conversation), parse("allfather://assistant/feature?feature=talk"))
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.Task("")), parse("allfather://assistant/feature?feature=send_task"))
        assertEquals(AssistantIntentResult.Unrelated, parse("hermes://connect"))
        assertEquals(AssistantIntentResult.Unrelated, parseAssistantIntent(Intent(Intent.ACTION_VIEW)))
    }

    @Test fun taskDecodesTextOnceAndValidatesExplicitRecipient() {
        val text = "Prüfe /tmp/plan.\nKeep %20 and a + b."
        val uri = Uri.Builder().scheme("allfather").authority("assistant").path("/task")
            .appendQueryParameter("text", text).appendQueryParameter("recipient", "hErMeS").build()
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.Task(text)), parse(uri.toString()))
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.Task("")), parse("allfather://assistant/task"))
        assertEquals(AssistantIntentResult.Invalid(R.string.assistant_invalid_recipient),
            parse("allfather://assistant/task?text=hello&recipient=Mom"))
    }

    @Test fun rejectsAmbiguousOrMalformedPublicLinks() {
        listOf(
            "allfather://assistant:123/task?text=hello",
            "allfather://user@assistant/task?text=hello",
            "allfather://assistant/task?text=hello#fragment",
            "allfather://assistant/task?text=first&text=second",
            "allfather://assistant/task?dashboard=other&text=hello",
            "allfather://assistant/task?text=%ZZ",
            "allfather://assistant/task?text=%2",
            "allfather://assistant/task/extra",
            "allfather://assistant/new%2Dchat",
            "allfather://assistant/feature?feature=unknown",
            "allfather://assistant/new-chat?text=hello",
        ).forEach { assertTrue(it, parse(it) is AssistantIntentResult.Invalid) }
        assertTrue(parse("allfather://assistant/task?text=hello", Intent.ACTION_SEND) is AssistantIntentResult.Invalid)
    }

    @Test fun boundsTaskAndUriAndRejectsControlCharacters() {
        assertTrue(parse("allfather://assistant/task?text=" + "x".repeat(8_000)) is AssistantIntentResult.Valid)
        assertEquals(AssistantIntentResult.Invalid(R.string.assistant_invalid_task),
            parse("allfather://assistant/task?text=" + "x".repeat(8_001)))
        assertTrue(parse("allfather://assistant/task?text=" + "x".repeat(80_000)) is AssistantIntentResult.Invalid)
        listOf("%00", "%01", "%7F", "%C2%85").forEach {
            assertEquals(AssistantIntentResult.Invalid(R.string.assistant_invalid_task),
                parse("allfather://assistant/task?text=before${it}after"))
        }
        assertEquals(AssistantIntentResult.Valid(AssistantRequest.Task("a\nb\tc")),
            parse("allfather://assistant/task?text=a%0Ab%09c"))
    }

    @Test fun queuedExternalTaskDoesNotSendAndCannotBeSilentlyOverwritten() {
        val graph = RuntimeEnvironment.getApplication().graph
        graph.scope.cancel()
        graph.locked = true
        acceptAssistantIntent(graph, parse("allfather://assistant/task?text=first"))
        val pending = graph.pendingAssistantRequest
        assertEquals(AssistantRequest.Task("first"), pending?.request)
        assertNull(pending?.dashboard) // no destination selected before sign-in
        assertEquals("", graph.chat.draft)
        assertNull(graph.chat.pendingSend)
        acceptAssistantIntent(graph, parse("allfather://assistant/task?text=second"))
        assertSame(pending, graph.pendingAssistantRequest)
        assertNull(graph.chat.pendingSend)
    }

    @Test fun externalVoiceRequestWaitsForExplicitConfirmation() {
        val graph = RuntimeEnvironment.getApplication().graph
        graph.scope.cancel()
        graph.pendingAssistantRequest = null
        graph.pendingAssistantVoiceDashboard = null
        graph.pendingAssistantVoiceConfirmation = null
        requestAssistantVoiceConfirmation(graph, "dashboard-1")

        assertEquals("dashboard-1", graph.pendingAssistantVoiceConfirmation)
        assertNull(graph.pendingAssistantVoiceDashboard)

        acceptAssistantIntent(graph, parse("allfather://assistant/conversation"))
        assertNull(graph.pendingAssistantRequest)
        assertEquals("dashboard-1", graph.pendingAssistantVoiceConfirmation)

        assertEquals("dashboard-1", confirmAssistantVoiceRequest(graph))
        assertNull(graph.pendingAssistantVoiceConfirmation)
        graph.pendingAssistantVoiceDashboard = null
    }

    @Test fun dismissingVoiceConfirmationDoesNotQueueVoice() {
        val graph = RuntimeEnvironment.getApplication().graph
        graph.scope.cancel()
        graph.pendingAssistantVoiceDashboard = null
        graph.pendingAssistantVoiceConfirmation = null
        requestAssistantVoiceConfirmation(graph, "dashboard-1")
        graph.pendingAssistantVoiceConfirmation = null

        assertNull(confirmAssistantVoiceRequest(graph))
        assertNull(graph.pendingAssistantVoiceDashboard)
    }

    @Test fun assistantPromptNeedsSendAndNeverRunsAsLocalSlashCommand() {
        val graph = RuntimeEnvironment.getApplication().graph
        graph.scope.cancel()
        val chat = graph.chat
        chat.draft = "/help with this task"
        chat.literalDraft = true
        assertNull(chat.pendingSend)
        chat.send()
        assertEquals("/help with this task", chat.pendingSend)
        chat.cancelPendingSend()
        assertEquals("/help with this task", chat.draft)
        chat.send()
        assertEquals("/help with this task", chat.pendingSend)
    }

    @Test fun returningToUnsentTaskPreservesLiteralPromptSemantics() {
        val graph = RuntimeEnvironment.getApplication().graph
        graph.scope.cancel()
        val chat = graph.chat
        chat.open("task-chat", "Task")
        chat.draft = "/help with this task"
        chat.literalDraft = true
        chat.open("other-chat", "Other")
        assertFalse(chat.literalDraft)
        chat.open("task-chat", "Task")
        chat.send()
        assertEquals("/help with this task", chat.pendingSend)
    }

    @Test fun cancelingAnOrdinaryPendingMessageDoesNotMakeTheDraftLiteral() {
        val graph = RuntimeEnvironment.getApplication().graph
        graph.scope.cancel()
        val chat = graph.chat
        chat.close()
        chat.draft = "ordinary message"
        chat.send()
        assertEquals("ordinary message", chat.pendingSend)
        chat.cancelPendingSend()
        assertEquals("ordinary message", chat.draft)
        assertFalse(chat.literalDraft)
    }

    @Test fun cancelingAnAssistantTaskPreservesLiteralSemanticsWhenEdited() {
        val graph = RuntimeEnvironment.getApplication().graph
        graph.scope.cancel()
        val chat = graph.chat
        chat.close()
        chat.draft = "assistant task"
        chat.literalDraft = true
        chat.send()
        chat.cancelPendingSend()
        assertTrue(chat.literalDraft)
        chat.draft = "/help with this task"
        chat.send()
        assertEquals("/help with this task", chat.pendingSend)
    }

    @Test fun compiledAppActionsUseValidInventoryAndDeepLinkParameterNesting() {
        val resources = RuntimeEnvironment.getApplication().resources
        val parents = mutableListOf<String>()
        val capabilities = mutableSetOf<String>()
        var templates = 0
        var targetPackages = 0
        resources.getXml(R.xml.shortcuts).use { xml ->
            while (xml.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    val ns = "http://schemas.android.com/apk/res/android"
                    when (xml.name) {
                        "capability" -> capabilities += xml.getAttributeValue(ns, "name")
                        "intent" -> xml.getAttributeValue(ns, "targetPackage")?.let {
                            val resourceId = xml.getAttributeResourceValue(ns, "targetPackage", 0)
                            val targetPackage = if (resourceId != 0) resources.getString(resourceId) else it
                            assertEquals(RuntimeEnvironment.getApplication().packageName, targetPackage)
                            targetPackages++
                        }
                        "parameter" -> assertEquals("intent", parents.last())
                        "url-template" -> {
                            assertEquals("intent", parents.last())
                            val expanded = xml.getAttributeValue(ns, "value")
                                .replace("{?feature}", "?feature=talk")
                                .replace("{?text,recipient}", "?text=review&recipient=Hermes")
                            assertTrue(parse(expanded) is AssistantIntentResult.Valid)
                            templates++
                        }
                        "parameter-binding" -> {
                            val synonyms = resources.getStringArray(xml.getAttributeResourceValue(ns, "value", 0))
                            assertTrue(synonyms.isNotEmpty() && synonyms.size <= 20)
                        }
                    }
                    parents += xml.name
                } else if (xml.eventType == org.xmlpull.v1.XmlPullParser.END_TAG) parents.removeAt(parents.lastIndex)
                xml.next()
            }
        }
        assertEquals(setOf("actions.intent.OPEN_APP_FEATURE", "actions.intent.CREATE_MESSAGE"), capabilities)
        assertEquals(2, templates)
        assertEquals(4, targetPackages)
    }
}
