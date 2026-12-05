package app.hermesandroid.auto

import android.content.Intent
import android.content.Context
import androidx.car.app.CarAppService
import androidx.car.app.R as CarR
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.CarText
import androidx.car.app.model.ItemList
import androidx.car.app.model.Header
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.Person
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.hermesandroid.R
import app.hermesandroid.voice.jobStatusLabel
import kotlinx.coroutines.launch

class HermesCarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        HostValidator.Builder(this).addAllowedHosts(CarR.array.hosts_allowlist_sample).build()

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen {
            val state = CarState(carContext)
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    state.close()
                }
            })
            return HermesCarScreen(carContext, state)
        }
    }
}

internal enum class CarPage { Home, Conversation, Background, Compose, Confirm, Full }

internal fun carReplyText(context: Context, reply: CarReply): String =
    if (reply.truncated) listOf(reply.text, context.getString(R.string.car_reply_truncated)).filter { it.isNotEmpty() }.joinToString("\n\n")
    else reply.text

internal fun carConversationItem(context: Context, id: String, title: String, replies: List<CarReply>, callback: ConversationCallback): ConversationItem {
    val self = Person.Builder().setName(context.getString(R.string.app_name)).setKey("self").build()
    val hermes = Person.Builder().setName(context.getString(R.string.car_title)).setKey("hermes").build()
    val messages = replies.takeLast(5).map { reply ->
        CarMessage.Builder().setSender(hermes).setBody(CarText.create(carReplyText(context, reply))).setReceivedTimeEpochMillis(reply.time)
            .setRead(false).build()
    }
    return ConversationItem.Builder(id, CarText.create(title), self, messages, callback).build()
}

internal fun carFullAnswer(title: String, answer: String): LongMessageTemplate =
    LongMessageTemplate.Builder(answer).setTitle(title).setHeaderAction(Action.BACK).build()

/** Host-rendered controls preserve the car's touch targets, day/night theme and driving restrictions. */
internal class HermesCarScreen(
    context: CarContext, private val state: CarState, private val page: CarPage = CarPage.Home,
    private var newChat: Boolean = false, private var draft: String = "",
) : Screen(context) {
    private val contextVersion = state.contextVersion

    init {
        if (page == CarPage.Home) marker = "home"
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                snapshotFlow {
                    listOf(state.allowed, state.contextVersion, state.loading, state.sending, state.running, state.error,
                        state.selected, state.replies.toList(), state.agents.toList(),
                        state.chats.toList(), state.chatsError, state.chatsLoading,
                        state.graph.chat.subagents.toList(), state.graph.liveCall.jobs.toList(),
                        state.dialogRequested, state.graph.liveCall.state, state.graph.liveCall.error)
                }.collect {
                    if (page != CarPage.Home && state.contextVersion != contextVersion) {
                        draft = ""
                        screenManager.popTo("home")
                    } else {
                        invalidate()
                    }
                }
            }
        }
    }

    private fun text(id: Int) = carContext.getString(id)
    private fun header(title: String, root: Boolean = false) = Header.Builder().setTitle(title)
        .setStartHeaderAction(if (root) Action.APP_ICON else Action.BACK).build()
    private fun go(next: CarPage) {
        if (next == CarPage.Home) screenManager.popTo("home")
        else screenManager.push(HermesCarScreen(carContext, state, next, newChat, draft))
    }
    private fun button(id: Int, onClick: () -> Unit) = Action.Builder().setTitle(text(id)).setOnClickListener(onClick).build()
    private fun row(id: Int, onClick: () -> Unit) = Row.Builder().setTitle(text(id)).setOnClickListener(onClick).build()
    private fun compose(new: Boolean) { draft = ""; newChat = new; go(CarPage.Compose) }

    override fun onGetTemplate(): Template {
        if (!state.allowed) return MessageTemplate.Builder(text(R.string.car_phone_required))
            .setHeader(header(text(R.string.car_title), root = true)).build()
        val failure = state.error ?: state.graph.liveCall.error
        if (failure != null) return MessageTemplate.Builder(failure).setHeader(header(text(R.string.car_title), root = true))
            .addAction(button(R.string.car_retry) {
                state.error = null; state.graph.liveCall.error = null
                state.selected?.let(state::open) ?: state.refreshChats()
                go(CarPage.Home)
            }).build()
        return when (page) {
            CarPage.Home -> home()
            CarPage.Conversation -> conversation()
            CarPage.Background -> background()
            CarPage.Compose -> composeTemplate()
            CarPage.Confirm -> MessageTemplate.Builder(if (state.sending) text(R.string.car_sending) else draft)
                .setHeader(header(text(R.string.car_send)))
                .setLoading(state.sending).apply {
                    if (!state.sending) addAction(button(R.string.car_send) {
                        state.send(draft, newChat) {
                            screenManager.popTo("home")
                            go(CarPage.Conversation)
                        }
                    })
                }.build()
            CarPage.Full -> carFullAnswer(state.selected?.title ?: text(R.string.car_title),
                state.replies.lastOrNull()?.let { carReplyText(carContext, it) } ?: text(R.string.car_no_reply))
        }
    }

    private fun list(items: ItemList, title: String, root: Boolean = false): ListTemplate =
        ListTemplate.Builder().setHeader(header(title, root))
            .setSingleList(items).build()

    private fun home(): Template {
        val items = ItemList.Builder()
        items.addItem(row(R.string.car_send) { compose(true) })
        items.addItem(row(if (state.dialogRequested) R.string.car_end_dialog else R.string.car_dialog) {
            if (state.dialogRequested) state.stopDialog() else state.startDialog()
        })
        items.addItem(row(R.string.car_background) {
            if (state.graph.chat.isOpen) state.graph.chat.refreshSubagents()
            go(CarPage.Background)
        })
        val limit = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        state.chats.take(minOf(10, maxOf(0, limit - 3)))
            .forEach { chat ->
                items.addItem(Row.Builder().setTitle(chat.title).setOnClickListener {
                    state.open(chat); go(CarPage.Conversation)
                }.build())
            }
        if (state.chats.isEmpty() && limit > 3)
            items.addItem(Row.Builder().setTitle(text(if (state.chatsLoading) R.string.car_loading else R.string.car_no_chats)).build())
        state.chatsError?.let {
            return MessageTemplate.Builder(it).setHeader(header(text(R.string.car_title), root = true))
                .addAction(button(R.string.car_retry) { state.refreshChats() }).build()
        }
        return list(items.build(), text(R.string.car_title), root = true)
    }

    private fun conversation(): Template {
        val title = state.selected?.title ?: text(R.string.car_title)
        if (state.loading) return ListTemplate.Builder().setHeader(header(title)).setLoading(true).build()
        val items = ItemList.Builder()
        items.addItem(row(R.string.car_send) { compose(false) })
        items.addItem(Row.Builder().setTitle(text(R.string.car_full_reply)).addText(text(R.string.car_full_reply_hint))
            .setOnClickListener { go(CarPage.Full) }.build())
        if (state.replies.isNotEmpty()) {
            val selected = state.selected ?: return list(items.build(), title)
            items.addItem(carConversationItem(carContext, selected.id, title, state.replies,
                object : ConversationCallback {
                    override fun onMarkAsRead() { if (state.allowed) state.graph.chats.markSeen(selected.id) }
                    override fun onTextReply(replyText: String) {
                        if (state.selected?.id == selected.id) state.send(replyText)
                    }
                }))
        } else {
            items.addItem(Row.Builder().setTitle(text(if (state.running) R.string.car_working else R.string.car_no_reply)).build())
        }
        return list(items.build(), title)
    }

    private fun background(): Template {
        val items = ItemList.Builder().setNoItemsMessage(text(R.string.car_no_actions))
        val limit = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val actions = (state.agents + state.graph.chat.subagents).distinctBy { it.id }
            .filter { activeCarAction(it.status) }.map { it.goal to text(jobStatusLabel(it.status)) } +
            state.graph.liveCall.jobs.filter { activeCarAction(it.status) }.map { it.request to text(jobStatusLabel(it.status)) }
        actions.take(limit).forEach { (goal, status) ->
            items.addItem(Row.Builder().setTitle(goal.ifBlank { text(R.string.car_working) }).addText(status).build())
        }
        return list(items.build(), text(R.string.car_background))
    }

    private fun composeTemplate(): Template {
        val items = ItemList.Builder().setNoItemsMessage(text(R.string.car_message_hint))
        if (draft.isNotBlank()) items.addItem(row(R.string.car_send) { go(CarPage.Confirm) })
        return SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) { draft = searchText; invalidate() }
            override fun onSearchSubmitted(searchText: String) {
                draft = searchText
                if (draft.isNotBlank()) go(CarPage.Confirm)
            }
        }).setHeaderAction(Action.BACK).setSearchHint(text(R.string.car_message_hint))
            .setInitialSearchText(draft).setItemList(items.build()).build()
    }
}
