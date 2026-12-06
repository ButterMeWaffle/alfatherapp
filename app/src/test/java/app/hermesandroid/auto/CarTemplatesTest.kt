package app.hermesandroid.auto

import android.os.Looper
import androidx.car.app.OnDoneCallback
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.Header
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridSection
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.RowSection
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.serialization.Bundleable
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import app.hermesandroid.HermesApp
import app.hermesandroid.R
import app.hermesandroid.ui.theme.AllFatherColors
import app.hermesandroid.ui.theme.Appearance
import app.hermesandroid.ui.theme.Tint
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = HermesApp::class)
class CarTemplatesTest {
    private fun gridItems(section: GridSection): List<GridItem> {
        var result: List<GridItem>? = null
        section.itemsDelegate.requestItemRange(0, section.itemsDelegate.size - 1, object : OnDoneCallback {
            override fun onSuccess(response: Bundleable?) {
                result = (response?.get() as? List<*>)?.filterIsInstance<GridItem>()
            }
            override fun onFailure(response: Bundleable) {
                throw AssertionError("Could not read grid items")
            }
        })
        shadowOf(Looper.getMainLooper()).idle()
        return requireNotNull(result)
    }

    @Test fun eachConversationItemContainsOnlyItsOwnFullAnswer() {
        val replies = (1..2).map { CarHistoryMessage("$it", CarRole.Assistant, "Full answer $it", it.toLong()) }
        val callback =
            object : ConversationCallback {
                override fun onMarkAsRead() {}
                override fun onTextReply(replyText: String) {}
            }
        var selected: CarHistoryMessage? = null
        val first = carConversationItem(RuntimeEnvironment.getApplication(), "session:1", "Question 1", replies[0], callback) { selected = it }
        val second = carConversationItem(RuntimeEnvironment.getApplication(), "session:2", "Question 2", replies[1], callback) { selected = it }
        assertEquals(listOf("Full answer 1"), first.messages.map { it.body!!.toString() })
        assertEquals(listOf("Full answer 2"), second.messages.map { it.body!!.toString() })
        assertNotEquals(first.id, second.id)
        assertEquals("Question 1", first.title.toString())
        val done = object : OnDoneCallback {
            override fun onSuccess(response: Bundleable?) {}
            override fun onFailure(response: Bundleable) { throw AssertionError("Action failed") }
        }
        assertTrue(first.actions.single().onClickDelegate!!.isParkedOnly)
        assertNotNull(first.actions.single().icon)
        first.actions.single().onClickDelegate!!.sendClick(done)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(replies[0], selected)
        second.actions.single().onClickDelegate!!.sendClick(done)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(replies[1], selected)
        val list = ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle("Hermes").setStartHeaderAction(Action.BACK).build())
            .setSingleList(ItemList.Builder()
                .addItem(Row.Builder().setTitle("Older messages").setOnClickListener {}.build())
                .addItem(first)
                .addItem(second).build()).build()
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
        val reply = CarHistoryMessage("1", CarRole.Assistant, "Excerpt", 1, truncated = true)
        val notice = context.getString(R.string.car_reply_truncated)
        val item = carConversationItem(context, "session", "Conversation", reply,
            object : ConversationCallback {
                override fun onMarkAsRead() {}
                override fun onTextReply(replyText: String) {}
            }) {}
        assertEquals("Excerpt\n\n$notice", item.messages.single().body.toString())
        assertEquals("Excerpt\n\n$notice", carFullAnswer("Hermes", carReplyText(context, reply)).message.toString())
    }

    @Test fun homeSeparatesActionsAndSessionsOnBothCarApiLevels() {
        val context = RuntimeEnvironment.getApplication()
        val sessions = listOf(Row.Builder().setTitle("Recent conversation").setOnClickListener {}.build())
        val modern = carHomeTemplate(context, 8, sessions, 2, false, false, {}, {}, {}) as SectionedItemTemplate
        val tiles = modern.sections[0] as GridSection
        assertEquals(3, tiles.itemsDelegate.size)
        assertEquals("2 active", gridItems(tiles)[2].text.toString())
        assertEquals(1, (modern.sections[1] as RowSection).itemsDelegate.size)
        val active = carHomeTemplate(context, 8, sessions, 0, true, false, {}, {}, {}) as SectionedItemTemplate
        val activeTiles = gridItems(active.sections[0] as GridSection)
        assertNull(activeTiles[2].text)
        assertEquals(context.getString(app.hermesandroid.R.string.car_end_dialog), activeTiles[1].title.toString())
        assertEquals(context.getString(app.hermesandroid.R.string.car_dialog_active), activeTiles[1].text.toString())
        assertTrue(active.header!!.title.toString().contains(context.getString(app.hermesandroid.R.string.car_dialog_active)))
        val starting = carHomeTemplate(context, 8, sessions, 0, true, true, {}, {}, {}) as SectionedItemTemplate
        assertTrue(starting.header!!.title.toString().contains(context.getString(app.hermesandroid.R.string.car_dialog_starting)))

        val legacy = carHomeTemplate(context, 7, sessions, 1, false, false, {}, {}, {}) as ListTemplate
        assertEquals(2, legacy.header!!.endHeaderActions.size)
        assertEquals(2, legacy.sectionedLists.size)
        val background = legacy.sectionedLists[0].itemList.items.single() as Row
        assertEquals("1 active", background.texts.single().toString())
        assertEquals("Recent conversation", (legacy.sectionedLists[1].itemList.items.single() as Row).title.toString())
        val legacyActive = carHomeTemplate(context, 7, sessions, 0, true, false, {}, {}, {}) as ListTemplate
        assertTrue(legacyActive.header!!.title.toString().contains(context.getString(app.hermesandroid.R.string.car_dialog_active)))
        assertEquals(context.getString(app.hermesandroid.R.string.car_end_dialog),
            legacyActive.header!!.endHeaderActions[1].title.toString())
    }

    @Test fun conversationActionsAreSeparateFromMessagingControls() {
        val context = RuntimeEnvironment.getApplication()
        val header = carConversationHeader(context, "Conversation", {})
        assertEquals(Action.BACK, header.startHeaderAction)
        assertEquals(1, header.endHeaderActions.size)
        val olderHeader = carConversationHeader(context, "Conversation", {}, {})
        assertEquals(context.getString(app.hermesandroid.R.string.car_new_answer),
            olderHeader.endHeaderActions[1].title.toString())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun actionTilesAndButtonsFollowEveryAppThemeWithReadableGlyphs() {
        val context = RuntimeEnvironment.getApplication()
        val original = Appearance.tint
        try {
            for (tint in Tint.entries) {
                Appearance.tint = tint
                val home = carHomeTemplate(context, 8, emptyList(), 0, false, false, {}, {}, {}) as SectionedItemTemplate
                val tiles = gridItems(home.sections[0] as GridSection)
                for (tile in tiles) {
                    val bitmap = requireNotNull(requireNotNull(tile.image?.icon).bitmap)
                    val background = bitmap.getPixel(bitmap.width * 4 / 24, bitmap.height / 2)
                    assertEquals(tint.surface.toArgb(), background)
                    assertEquals(0, bitmap.getPixel(0, 0))
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    val foreground = pixels.first { it == AllFatherColors.accent.toArgb() }
                    assertTrue(ColorUtils.calculateContrast(foreground, background) >= 4.5)
                }
                assertSame(carTileIcon(context, R.drawable.ic_car_send), carTileIcon(context, R.drawable.ic_car_send))
                val item = carConversationItem(context, "session", "Question",
                    CarHistoryMessage("answer", CarRole.Assistant, "Answer", 0),
                    object : ConversationCallback {
                        override fun onMarkAsRead() {}
                        override fun onTextReply(replyText: String) {}
                    }) {}
                val surface = tint.surface.toArgb()
                assertEquals(CarColor.createCustom(surface, surface), item.actions.single().backgroundColor)
                assertTrue(item.actions.single().onClickDelegate!!.isParkedOnly)
            }
        } finally {
            Appearance.tint = original
        }
    }
}
