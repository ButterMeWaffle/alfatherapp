package app.hermesandroid.auto

import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import app.hermesandroid.HermesApp
import app.hermesandroid.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = HermesApp::class)
class CarTemplatesTest {
    @Test fun conversationUsesOnlyFiveRecentFullAnswersAndAcceptsMessageControls() {
        val replies = (1..8).map { CarReply("$it", "Full answer $it", it.toLong()) }
        val item = carConversationItem(RuntimeEnvironment.getApplication(), "session", "Conversation", replies,
            object : ConversationCallback {
                override fun onMarkAsRead() {}
                override fun onTextReply(replyText: String) {}
            })
        assertEquals(replies.takeLast(5).map { it.text }, item.messages.map { it.body!!.toString() })
        val list = ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle("Hermes").setStartHeaderAction(Action.BACK).build())
            .setSingleList(ItemList.Builder()
                .addItem(Row.Builder().setTitle("Send").setOnClickListener {}.build())
                .addItem(Row.Builder().setTitle("Show full answer").setOnClickListener {}.build())
                .addItem(item).build()).build()
        assertEquals(3, list.singleList!!.items.size)
    }

    @Test fun fullAnswerUsesParkedOnlyTemplateAndKeepsEveryParagraph() {
        val answer = "A complete paragraph.\n\n".repeat(500)
        val template = carFullAnswer("Hermes", answer)
        assertEquals(answer, template.message.toString())
        assertEquals(Action.BACK, template.headerAction)
    }

    @Test fun truncatedAnswerIncludesPhoneNoticeInBothTemplates() {
        val context = RuntimeEnvironment.getApplication()
        val reply = CarReply("1", "Excerpt", 1, truncated = true)
        val notice = context.getString(R.string.car_reply_truncated)
        val item = carConversationItem(context, "session", "Conversation", listOf(reply),
            object : ConversationCallback {
                override fun onMarkAsRead() {}
                override fun onTextReply(replyText: String) {}
            })
        assertEquals("Excerpt\n\n$notice", item.messages.single().body.toString())
        assertEquals("Excerpt\n\n$notice", carFullAnswer("Hermes", carReplyText(context, reply)).message.toString())
    }
}
