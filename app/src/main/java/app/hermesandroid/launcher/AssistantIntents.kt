package app.hermesandroid.launcher

import android.content.Intent
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.tr

sealed interface AssistantRequest {
    data object NewChat : AssistantRequest
    data object Conversation : AssistantRequest
    data class Task(val text: String) : AssistantRequest
}

data class PendingAssistantRequest(val request: AssistantRequest, val dashboard: String?)

internal sealed interface AssistantIntentResult {
    data object Unrelated : AssistantIntentResult
    data class Invalid(val message: Int) : AssistantIntentResult
    data class Valid(val request: AssistantRequest) : AssistantIntentResult
}

/** Deep links are public input, not authorization to submit a prompt or select a dashboard. */
internal fun parseAssistantIntent(intent: Intent?): AssistantIntentResult {
    val uri = intent?.data ?: return AssistantIntentResult.Unrelated
    if (uri.scheme != "allfather" || uri.host != "assistant") return AssistantIntentResult.Unrelated
    fun invalid(message: Int = R.string.assistant_invalid_link) = AssistantIntentResult.Invalid(message)
    if (intent.action != Intent.ACTION_VIEW || uri.encodedAuthority != "assistant" || uri.fragment != null ||
        uri.encodedPath != uri.path ||
        uri.toString().length > 80_000) return invalid()
    val query = uri.encodedQuery.orEmpty()
    if (query.indices.any { query[it] == '%' && (it + 2 >= query.length ||
            query[it + 1].digitToIntOrNull(16) == null || query[it + 2].digitToIntOrNull(16) == null) }) return invalid()
    val keys = when (uri.path) {
        "/new-chat", "/conversation" -> emptySet()
        "/task" -> setOf("text", "recipient")
        "/feature" -> setOf("feature")
        else -> return invalid()
    }
    if (uri.queryParameterNames.any { it !in keys || uri.getQueryParameters(it).size != 1 }) return invalid()
    val request = when (uri.path) {
        "/new-chat" -> AssistantRequest.NewChat
        "/conversation" -> AssistantRequest.Conversation
        "/feature" -> when (uri.getQueryParameter("feature")) {
            "new_chat" -> AssistantRequest.NewChat
            "talk" -> AssistantRequest.Conversation
            "send_task" -> AssistantRequest.Task("")
            else -> return invalid()
        }
        else -> {
            val recipient = uri.getQueryParameter("recipient")?.trim()
            if (!recipient.isNullOrEmpty() && !recipient.equals("hermes", true) && !recipient.equals("allfather", true))
                return invalid(R.string.assistant_invalid_recipient)
            val text = uri.getQueryParameter("text").orEmpty().trim()
            if (text.length > 8_000 || text.any { it.isISOControl() && it !in "\n\r\t" }) return invalid(R.string.assistant_invalid_task)
            AssistantRequest.Task(text)
        }
    }
    return AssistantIntentResult.Valid(request)
}

internal fun acceptAssistantIntent(graph: AppGraph, result: AssistantIntentResult) {
    when (result) {
        AssistantIntentResult.Unrelated -> return
        is AssistantIntentResult.Invalid -> graph.notify(tr(result.message))
        is AssistantIntentResult.Valid -> {
            if (graph.pendingAssistantRequest != null || graph.pendingAssistantVoiceDashboard != null ||
                graph.pendingAssistantVoiceConfirmation != null) {
                graph.notify(tr(R.string.assistant_request_busy))
                return
            }
            graph.pendingAssistantRequest = PendingAssistantRequest(result.request, graph.activeDashboard.takeIf { graph.signedIn })
        }
    }
}

internal fun requestAssistantVoiceConfirmation(graph: AppGraph, dashboard: String) {
    graph.pendingAssistantVoiceConfirmation = dashboard
}

internal fun confirmAssistantVoiceRequest(graph: AppGraph): String? {
    val dashboard = graph.pendingAssistantVoiceConfirmation ?: return null
    graph.pendingAssistantVoiceConfirmation = null
    return dashboard
}
