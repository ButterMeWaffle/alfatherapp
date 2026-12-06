package app.hermesandroid.auto

import android.content.Intent
import android.content.Context
import android.content.ComponentName
import androidx.car.app.CarAppService
import androidx.car.app.R as CarR
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridSection
import androidx.car.app.model.ItemList
import androidx.car.app.model.Header
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.RowSection
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.hermesandroid.R
import app.hermesandroid.ui.theme.Appearance
import app.hermesandroid.voice.jobStatusLabel
import app.hermesandroid.launcher.AssistantRequest
import app.hermesandroid.launcher.AssistantIntentResult
import app.hermesandroid.launcher.parseAssistantIntent
import app.hermesandroid.launcher.acceptAssistantIntent
import kotlinx.coroutines.launch

class HermesCarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        HostValidator.Builder(this).addAllowedHosts(CarR.array.hosts_allowlist_sample).build()

    override fun onCreateSession(): Session = object : Session() {
        private var state: CarState? = null
        override fun onCreateScreen(intent: Intent): Screen {
            val state = CarState(carContext)
            this.state = state
            val launch: () -> Unit = {
                carContext.startCarApp(Intent(Intent.ACTION_VIEW).setComponent(ComponentName(carContext, HermesCarService::class.java)))
            }
            state.graph.carAssistantLauncher = launch
            val result = parseAssistantIntent(intent)
            acceptAssistantIntent(state.graph, result)
            if (result is AssistantIntentResult.Invalid) state.error = carContext.getString(result.message)
            intent.data = null
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    if (state.graph.carAssistantLauncher === launch) state.graph.carAssistantLauncher = null
                    state.close()
                }
            })
            return HermesCarScreen(carContext, state)
        }
        override fun onNewIntent(intent: Intent) {
            state?.let {
                val result = parseAssistantIntent(intent)
                acceptAssistantIntent(it.graph, result)
                if (result is AssistantIntentResult.Invalid) it.error = carContext.getString(result.message)
                if (result != AssistantIntentResult.Unrelated || it.graph.pendingAssistantRequest != null)
                    carContext.getCarService(ScreenManager::class.java).popTo("home")
            }
            intent.data = null
        }
    }
}

internal fun carReplyText(context: Context, reply: CarReply): String =
    if (reply.truncated) listOf(reply.text, context.getString(R.string.car_reply_truncated)).filter { it.isNotEmpty() }.joinToString("\n\n")
    else reply.text
internal fun carReplyText(context: Context, reply: CarHistoryMessage): String =
    carReplyText(context, CarReply(reply.id, reply.text, reply.time, reply.truncated))
internal enum class CarPage { Home, Conversation, Background, Compose, Confirm, ConfirmVoice, Full }

internal fun carConversationItem(
    context: Context, id: String, title: String, reply: CarHistoryMessage, callback: ConversationCallback,
    full: (CarHistoryMessage) -> Unit,
): ConversationItem {
    val self = Person.Builder().setName(context.getString(R.string.app_name)).setKey("self").build()
    val hermes = Person.Builder().setName(context.getString(R.string.car_title)).setKey("hermes").build()
    val messages = listOf(CarMessage.Builder().setSender(hermes).setBody(CarText.create(carReplyText(context, reply)))
        .setReceivedTimeEpochMillis(reply.time).setRead(false).build())
    val fullAction = Action.Builder().setTitle(context.getString(R.string.car_full_reply))
        .setBackgroundColor(carButtonColor())
        .setIcon(carIcon(context, R.drawable.ic_car_full_answer))
        .setOnClickListener(ParkedOnlyOnClickListener.create { full(reply) }).build()
    return ConversationItem.Builder(id, CarText.create(title), self, messages, callback).addAction(fullAction).build()
}

internal fun carFullAnswer(title: String, answer: String): LongMessageTemplate =
    LongMessageTemplate.Builder(answer).setTitle(title).setHeaderAction(Action.BACK).build()

private fun carIcon(context: Context, id: Int) = CarIcon.Builder(IconCompat.createWithResource(context, id)).build()

internal fun carConversationHeader(
    context: Context, title: String, send: () -> Unit, newAnswer: (() -> Unit)? = null,
): Header =
    Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK)
        .addEndHeaderAction(Action.Builder().setIcon(CarIcon.COMPOSE_MESSAGE).setOnClickListener(send).build())
        .apply {
            if (newAnswer != null) addEndHeaderAction(Action.Builder().setTitle(context.getString(R.string.car_new_answer))
                .setOnClickListener(newAnswer).build())
        }
        .build()

internal fun carHomeTemplate(
    context: Context, apiLevel: Int, sessions: List<Row>, activeCount: Int, dialogActive: Boolean, dialogStarting: Boolean,
    send: () -> Unit, dialog: () -> Unit, background: () -> Unit,
): Template {
    val sendTitle = context.getString(R.string.car_send)
    val dialogTitle = context.getString(if (dialogActive) R.string.car_end_dialog else R.string.car_dialog)
    val backgroundTitle = context.getString(R.string.car_background)
    val count = if (activeCount > 0) context.resources.getQuantityString(R.plurals.car_active_count, activeCount, activeCount) else null
    val talkIcon = carIcon(context, R.drawable.ic_car_dialog)
    val backgroundIcon = carIcon(context, R.drawable.ic_car_background)
    val dialogStatus = when {
        dialogStarting -> context.getString(R.string.car_dialog_starting)
        dialogActive -> context.getString(R.string.car_dialog_active)
        else -> null
    }
    val title = if (dialogStatus == null) context.getString(R.string.car_title)
        else context.getString(R.string.car_title_with_status, context.getString(R.string.car_title), dialogStatus)
    val header = Header.Builder().setTitle(title).setStartHeaderAction(Action.APP_ICON)
    if (apiLevel >= 8) {
        fun tile(title: String, icon: CarIcon, onClick: () -> Unit, detail: String? = null): GridItem =
            GridItem.Builder().setTitle(title).setImage(icon).setOnClickListener(onClick)
                .apply { if (detail != null) setText(detail) }.build()
        val actions = GridSection.Builder()
            .addItem(tile(sendTitle, carTileIcon(context, R.drawable.ic_car_send), send))
            .addItem(tile(dialogTitle, carTileIcon(context, R.drawable.ic_car_dialog), dialog, dialogStatus))
            .addItem(tile(backgroundTitle, carTileIcon(context, R.drawable.ic_car_background), background, count)).build()
        val rows = RowSection.Builder().setTitle(context.getString(R.string.car_sessions))
            .setItems(sessions).build()
        return SectionedItemTemplate.Builder().setHeader(header.build()).addSection(actions).addSection(rows).build()
    }
    if (dialogActive) {
        header.addEndHeaderAction(Action.Builder().setIcon(CarIcon.COMPOSE_MESSAGE).setOnClickListener(send).build())
            .addEndHeaderAction(Action.Builder().setTitle(dialogTitle).setOnClickListener(dialog).build())
    } else {
        header.addEndHeaderAction(Action.Builder().setTitle(sendTitle).setOnClickListener(send).build())
            .addEndHeaderAction(Action.Builder().setIcon(talkIcon).setOnClickListener(dialog).build())
    }
    val actions = ItemList.Builder().addItem(Row.Builder().setTitle(backgroundTitle).setImage(backgroundIcon)
        .setOnClickListener(background).apply { if (count != null) addText(count) }.build()).build()
    val rows = ItemList.Builder().apply { sessions.forEach { addItem(it) } }.build()
    return ListTemplate.Builder().setHeader(header.build())
        .addSectionedList(SectionedItemList.create(actions, context.getString(R.string.car_actions)))
        .addSectionedList(SectionedItemList.create(rows, context.getString(R.string.car_sessions))).build()
}

/** Host-rendered controls preserve the car's touch targets, day/night theme and driving restrictions. */
internal class HermesCarScreen(
    context: CarContext, private val state: CarState, private val page: CarPage = CarPage.Home,
    private var newChat: Boolean = false, private var draft: String = "",
    private val beforeId: String? = null,
    private val fullAnswer: CarHistoryMessage? = null,
) : Screen(context) {
    private val contextVersion = state.contextVersion
    private val initialAnswers = state.history.count { it.role == CarRole.Assistant }
    private val initialLastAnswer = state.history.lastOrNull { it.role == CarRole.Assistant }?.id

    init {
        if (page == CarPage.Home) marker = "home"
        if (page == CarPage.Conversation && beforeId == null) marker = "conversation"
        if (page == CarPage.Conversation) lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { state.conversationVisible(true) }
            override fun onStop(owner: LifecycleOwner) { state.conversationVisible(false) }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var dialogWasRequested = state.dialogRequested
                snapshotFlow {
                    listOf(state.allowed, state.contextVersion, state.loading, state.sending, state.running, state.error,
                        state.selected, state.history.toList(), state.hasOlder, state.loadingOlder, state.agents.toList(),
                        state.chats.toList(), state.chatsError, state.chatsLoading,
                        state.graph.chats.sessions.toList(), state.graph.chats.running.toMap(),
                        state.graph.chat.subagents.toList(), state.graph.liveCall.jobs.toList(),
                        state.dialogRequested, state.startingDialog, state.graph.liveCall.state, state.graph.liveCall.error,
                        state.graph.pendingAssistantRequest, Appearance.tint)
                }.collect {
                    val dialogEnded = dialogWasRequested && !state.dialogRequested
                    dialogWasRequested = state.dialogRequested
                    if (page != CarPage.Home && state.contextVersion != contextVersion) {
                        draft = ""
                        screenManager.popTo("home")
                    } else {
                        if (dialogEnded && state.error == null && state.graph.liveCall.error == null) {
                            screenManager.popTo("home")
                        }
                        if (page == CarPage.Home) handleAssistantRequest()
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
    private fun button(id: Int, onClick: () -> Unit) = Action.Builder().setTitle(text(id))
        .setBackgroundColor(carButtonColor()).setOnClickListener(onClick).build()
    private fun row(id: Int, onClick: () -> Unit) = Row.Builder().setTitle(text(id)).setOnClickListener(onClick).build()
    private fun compose(new: Boolean) { draft = ""; newChat = new; go(CarPage.Compose) }

    private fun handleAssistantRequest() {
        val pending = state.graph.pendingAssistantRequest ?: return
        if (!state.allowed) return
        if (pending.dashboard != null && pending.dashboard != state.graph.activeDashboard) {
            state.graph.pendingAssistantRequest = null
            state.error = text(R.string.assistant_dashboard_changed)
            return
        }
        if (state.graph.liveCall.active && (pending.request == AssistantRequest.Conversation || state.graph.profile != "default")) {
            state.graph.pendingAssistantRequest = null
            state.error = text(R.string.car_dialog_busy)
            return
        }
        if (state.graph.profile != "default") { state.graph.switchProfile("default"); return }
        if (state.error != null || state.graph.liveCall.error != null) return
        state.graph.pendingAssistantRequest = null
        newChat = true
        when (val request = pending.request) {
            AssistantRequest.NewChat -> compose(true)
            AssistantRequest.Conversation -> go(CarPage.ConfirmVoice)
            is AssistantRequest.Task -> {
                draft = request.text
                go(if (draft.isBlank()) CarPage.Compose else CarPage.Confirm)
            }
        }
    }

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
            CarPage.ConfirmVoice -> MessageTemplate.Builder(text(R.string.assistant_confirm_voice_message))
                .setHeader(header(text(R.string.assistant_confirm_voice_title)))
                .addAction(button(R.string.assistant_confirm_voice_action) { state.startDialog() })
                .build()
            CarPage.Full -> carFullAnswer(state.selected?.title ?: text(R.string.car_title),
                fullAnswer?.let { carReplyText(carContext, it) } ?: text(R.string.car_no_reply))
        }
    }

    private fun list(items: ItemList, title: String, root: Boolean = false): ListTemplate =
        ListTemplate.Builder().setHeader(header(title, root))
            .setSingleList(items).build()

    private fun home(): Template {
        val limit = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val sessions = state.chats.take(minOf(10, maxOf(0, limit - if (carContext.carAppApiLevel >= 8) 3 else 1)))
            .map { chat ->
                Row.Builder().setTitle(chat.title).setOnClickListener {
                    state.open(chat); go(CarPage.Conversation)
                }.build()
            }
            .ifEmpty { listOf(Row.Builder().setTitle(text(if (state.chatsLoading) R.string.car_loading else R.string.car_no_chats)).build()) }
        state.chatsError?.let {
            return MessageTemplate.Builder(it).setHeader(header(text(R.string.car_title), root = true))
                .addAction(button(R.string.car_retry) { state.refreshChats() }).build()
        }
        val count = carActiveActions(state.agents, state.graph.chat.subagents, state.graph.liveCall.jobs, state.activeSessions).size
        return carHomeTemplate(carContext, carContext.carAppApiLevel, sessions, count, state.dialogRequested, state.startingDialog,
            send = { compose(true) },
            dialog = { if (state.dialogRequested) state.stopDialog() else state.startDialog() },
            background = {
                if (state.graph.chat.isOpen) state.graph.chat.refreshSubagents()
                go(CarPage.Background)
            })
    }

    private fun conversation(): Template {
        val title = state.selected?.title ?: text(R.string.car_title)
        val answers = state.history.filter { it.role == CarRole.Assistant }
        val newAnswer = beforeId != null && answers.size > initialAnswers && answers.lastOrNull()?.id != initialLastAnswer
        val header = carConversationHeader(carContext, title, { compose(false) },
            if (newAnswer) ({ screenManager.popTo("conversation") }) else null)
        if (state.loading) return ListTemplate.Builder().setHeader(header).setLoading(true).build()
        val items = ItemList.Builder()
        val exchanges = carExchanges(state.history)
        if (exchanges.isNotEmpty() || state.hasOlder) {
            val selected = state.selected ?: return ListTemplate.Builder().setHeader(header).setSingleList(items.build()).build()
            val limit = carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST).coerceAtLeast(2)
            val historyPage = carHistoryPage(exchanges, beforeId, limit, state.hasOlder)
            historyPage.exchanges.forEach { exchange ->
                val answer = exchange.answer
                if (answer == null) {
                    items.addItem(Row.Builder().setTitle(exchange.question!!.text)
                        .apply { if (state.running && exchange == exchanges.last()) addText(text(R.string.car_working)) }.build())
                } else {
                    val question = exchange.question?.text ?: title
                    items.addItem(carConversationItem(carContext, "${selected.id}:${exchange.id}", question, answer,
                        object : ConversationCallback {
                            override fun onMarkAsRead() {
                                if (state.allowed && state.selected?.id == selected.id &&
                                    state.history.lastOrNull { it.role == CarRole.Assistant }?.id == answer.id)
                                    state.graph.chats.markSeen(selected.id)
                            }
                            override fun onTextReply(replyText: String) {
                                if (state.allowed && state.selected?.id == selected.id) state.send(replyText)
                            }
                        }) { selectedAnswer ->
                            if (state.allowed && state.selected?.id == selected.id)
                                screenManager.push(HermesCarScreen(carContext, state, CarPage.Full, fullAnswer = selectedAnswer))
                        })
                }
            }
            if (historyPage.hasMore) {
                items.addItem(Row.Builder().setTitle(text(if (state.loadingOlder) R.string.car_loading else R.string.car_older_messages))
                    .setOnClickListener {
                        val next = historyPage.exchanges.lastOrNull()?.id ?: beforeId
                        if (exchanges.indexOfFirst { it.id == next } > 0)
                            screenManager.push(HermesCarScreen(carContext, state, CarPage.Conversation, beforeId = next))
                        else state.loadOlder {
                            val updated = carExchanges(state.history)
                            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                (state.hasOlder || updated.indexOfFirst { it.id == next } > 0))
                                screenManager.push(HermesCarScreen(carContext, state, CarPage.Conversation, beforeId = next))
                        }
                    }.build())
            }
        } else {
            items.addItem(Row.Builder().setTitle(text(if (state.running) R.string.car_working else R.string.car_no_reply)).build())
        }
        return ListTemplate.Builder().setHeader(header).setSingleList(items.build()).build()
    }

    private fun background(): Template {
        val items = ItemList.Builder().setNoItemsMessage(text(R.string.car_no_actions))
        val limit = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val actions = carActiveActions(state.agents, state.graph.chat.subagents, state.graph.liveCall.jobs, state.activeSessions)
        actions.take(limit).forEach { (goal, status) ->
            items.addItem(Row.Builder().setTitle(goal.ifBlank { text(R.string.car_working) }).addText(text(jobStatusLabel(status))).build())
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
