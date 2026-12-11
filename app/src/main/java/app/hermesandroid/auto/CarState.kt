package app.hermesandroid.auto

import androidx.car.app.CarContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import app.hermesandroid.R
import app.hermesandroid.graph
import app.hermesandroid.net.HermesEvent
import app.hermesandroid.net.bool
import app.hermesandroid.net.obj
import app.hermesandroid.net.num
import app.hermesandroid.net.str
import app.hermesandroid.sessions.SessionRow
import app.hermesandroid.sessions.ChatsState
import app.hermesandroid.chat.Subagent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder

internal class CarState(private val context: CarContext) {
    val graph = context.graph
    val scope = MainScope()
    private val snapshotNotifications = CarSnapshotNotifications(scope)
    val replies = mutableStateListOf<CarReply>()
    val history = mutableStateListOf<CarHistoryMessage>()
    val agents = mutableStateListOf<Subagent>()
    val chats = mutableStateListOf<SessionRow>()
    var chatsLoading by mutableStateOf(false)
        private set
    var chatsError by mutableStateOf<String?>(null)
        private set
    var selected by mutableStateOf<SessionRow?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var running by mutableStateOf(false)
        private set
    var loadingOlder by mutableStateOf(false)
        private set
    var hasOlder by mutableStateOf(false)
        private set
    var contextVersion by mutableStateOf(0)
        private set
    var startingDialog by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    private var runtime: String? = null
    private var epoch = -1
    private var generation = 0
    private val turn = CarTurn()
    private val historyBuffer = CarHistoryBuffer()
    private val historyMutex = Mutex()
    private var historyJob: Job? = null
    private var historyOffset = 0
    private var oldestRawId: Long? = null
    private var conversationVisible = false
    private var ownsDialog = false
    private var dialogToken = 0
    private var dashboard = graph.activeDashboard
    private var profile = graph.profile
    private val unsubscribe = graph.listen(::onEvent)
    val allowed get() = graph.signedIn && !graph.locked && dashboard == graph.activeDashboard && profile == graph.profile

    init {
        scope.launch {
            snapshotFlow { Triple(graph.activeDashboard, graph.profile, graph.signedIn && !graph.locked) }.collect {
                dashboard = it.first; profile = it.second
                generation++
                contextVersion++
                selected = null; runtime = null; epoch = -1
                replies.clear(); history.clear(); historyBuffer.clear(); agents.clear(); chats.clear(); turn.clear()
                historyJob?.cancel(); historyOffset = 0; oldestRawId = null; hasOlder = false; loadingOlder = false
                chatsLoading = false; chatsError = null
                loading = false; sending = false; running = false; error = null
                stopDialog()
                if (allowed) { graph.client.start(); refreshChats() }
            }
        }
        scope.launch {
            snapshotFlow { graph.connectedEpoch }.collect {
                if (it > 0 && allowed) selected?.let(::open)
            }
        }
    }

    /** Independent of the phone's Archived/Scheduled filters; still shares its client and row parser. */
    fun refreshChats() {
        if (!allowed || chatsLoading) return
        val version = contextVersion
        chatsLoading = true
        scope.launch {
            try {
                val result = graph.client.rest("GET", graph.client.withProfile(
                    "/api/profiles/sessions?limit=10&offset=0&min_messages=1&order=recent&archived=exclude&exclude_sources=$CAR_HIDDEN_SOURCES")).obj()
                if (version != contextVersion || !allowed) return@launch
                chats.clear()
                chats.addAll((result?.get("sessions") as? JsonArray).orEmpty().mapNotNull { it.obj()?.let { row -> ChatsState.rowOf(row) } }
                    .filter { carChatSource(it.source) && !it.archived && it.id != graph.pulse.homeChatId })
                chatsError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (version == contextVersion) chatsError = context.getString(R.string.car_load_failed, e.message.orEmpty())
            } finally {
                if (version == contextVersion) chatsLoading = false
            }
        }
    }

    fun open(row: SessionRow) {
        if (!allowed || !carChatSource(row.source)) return
        val version = ++generation
        historyJob?.cancel()
        selected = row; runtime = null; replies.clear(); history.clear(); historyBuffer.clear(); agents.clear(); turn.clear()
        historyOffset = 0; oldestRawId = null; hasOlder = false; loadingOlder = false
        loading = true; running = false; error = null
        scope.launch {
            try {
                attach(row, version)
                historyMutex.withLock { fetchHistory(row, version, older = false) }
                if (version != generation || !allowed) return@launch
                val active = graph.client.call("subagent.list", params(row) { put("session_id", runtime) }, scoped = false).obj()
                if (version != generation || !allowed) return@launch
                agents.clear()
                agents.addAll((active?.get("subagents") as? JsonArray).orEmpty().mapNotNull {
                    val a = it.obj() ?: return@mapNotNull null
                    Subagent(a.str("subagent_id") ?: return@mapNotNull null, a.str("goal").orEmpty(), a.str("status") ?: "running", "")
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (version == generation) error = context.getString(R.string.car_load_failed, e.message.orEmpty())
            } finally {
                if (version == generation) loading = false
            }
        }
    }

    private fun publishHistory() {
        history.clear()
        history.addAll(historyBuffer.messages)
        replies.clear()
        replies.addAll(history.filter { it.role == CarRole.Assistant }.map { CarReply(it.id, it.text, it.time, it.truncated) })
    }

    private suspend fun fetchHistory(row: SessionRow, version: Int, older: Boolean) {
        val revision = historyBuffer.revision
        val encoded = URLEncoder.encode(row.id, "UTF-8")
        val anchor = if (older) oldestRawId else null
        var offset = if (older && anchor != null) maxOf(0, historyOffset - 120) else if (older) historyOffset else 0
        var passedAnchor = false
        val checkedOffsets = mutableSetOf<Int>()
        var rows: List<JsonObject>
        while (true) {
            if (!checkedOffsets.add(offset)) throw IllegalStateException("History changed; reopen the conversation")
            val result = graph.client.rest("GET", graph.client.withProfile(
                "/api/sessions/$encoded/messages?limit=120&offset=$offset&order=latest&include_compacted=true&inline_images=false",
                row.profile ?: graph.profile)).obj() ?: throw IllegalStateException("Invalid history response")
            if (version != generation || !allowed) return
            rows = (result["messages"] as? JsonArray ?: throw IllegalStateException("Missing history messages"))
                .mapNotNull { it.obj() }
            if (anchor == null || passedAnchor || rows.isEmpty()) break
            val ids = rows.mapNotNull { it.num("id")?.toLong() }
            when (carHistorySeek(ids, anchor, rows.size, offset)) {
                CarHistorySeek.Found -> break
                CarHistorySeek.AfterAnchor -> { passedAnchor = true; offset += rows.size }
                CarHistorySeek.Next -> offset += rows.size
                CarHistorySeek.Previous -> offset = maxOf(0, offset - 120)
                CarHistorySeek.Invalid -> throw IllegalStateException("History changed; reopen the conversation")
            }
        }
        if (older || historyOffset == 0) {
            historyOffset = offset + rows.size
            hasOlder = rows.size == 120
            val oldest = rows.mapNotNull { it.num("id")?.toLong() }.minOrNull()
            if (oldest != null) oldestRawId = oldest
        }
        val visibleRows = if (anchor == null) rows else rows.filter { (it.num("id")?.toLong() ?: anchor) <= anchor }
        val messages = withContext(Dispatchers.Default) { carHistory(visibleRows.take(120)) }
        if (version != generation || !allowed) return
        historyBuffer.update(messages, older, revision)
        publishHistory()
    }

    fun conversationVisible(visible: Boolean) {
        conversationVisible = visible
        if (visible && !loading) refreshHistory()
    }

    private fun refreshHistory() {
        val row = selected ?: return
        if (!allowed || !conversationVisible) return
        val version = generation
        historyJob?.cancel()
        historyJob = scope.launch {
            delay(300)
            try {
                historyMutex.withLock { fetchHistory(row, version, older = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (version == generation && allowed) error = context.getString(R.string.car_load_failed, e.message.orEmpty())
            }
        }
    }

    fun loadOlder(onLoaded: () -> Unit) {
        val row = selected ?: return
        if (!allowed || loadingOlder || !hasOlder) return
        val version = generation
        loadingOlder = true
        scope.launch {
            try {
                historyMutex.withLock { fetchHistory(row, version, older = true) }
                if (version == generation && allowed) onLoaded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (version == generation && allowed) error = context.getString(R.string.car_load_failed, e.message.orEmpty())
            } finally {
                if (version == generation) loadingOlder = false
            }
        }
    }

    private fun params(row: SessionRow?, block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject { put("profile", row?.profile ?: graph.profile); block() }

    private suspend fun attach(row: SessionRow, version: Int): String {
        if (epoch == graph.connectedEpoch) runtime?.let { return it }
        withTimeoutOrNull(20_000) { graph.client.connected.first { it } }
            ?: throw IllegalStateException(context.getString(R.string.quickchat_unreachable))
        val connected = graph.connectedEpoch
        check(version == generation && allowed)
        val result = graph.client.call("session.resume", params(row) {
            put("session_id", row.id); put("cols", 60); put("source", "desktop"); put("omit_messages", true)
        }, scoped = false).obj()
        check(version == generation && allowed && connected == graph.connectedEpoch)
        running = result?.bool("running") == true
        return (result?.str("session_id") ?: throw IllegalStateException(context.getString(R.string.quickchat_no_chat)))
            .also { runtime = it; epoch = connected }
    }

    fun send(text: String, newChat: Boolean = false, onSent: () -> Unit = {}) {
        if (!allowed || sending || text.isBlank()) return
        sending = true; error = null
        val row = if (newChat) null else selected
        val version = generation
        val dashboard = graph.activeDashboard
        val profile = graph.profile
        scope.launch {
            try {
                graph.client.start()
                withTimeoutOrNull(20_000) { graph.client.connected.first { it } }
                    ?: throw IllegalStateException(context.getString(R.string.quickchat_unreachable))
                check(version == generation && allowed && dashboard == graph.activeDashboard && profile == graph.profile)
                val connected = graph.connectedEpoch
                val sid = if (row != null) attach(row, version) else {
                    val created = graph.client.call("session.create", params(null) {
                        put("cols", 60); put("source", "desktop"); put("title", context.getString(R.string.car_new_chat))
                    }, scoped = false).obj() ?: error(context.getString(R.string.quickchat_no_chat))
                    check(version == generation && allowed && connected == graph.connectedEpoch)
                    val id = created.str("session_id") ?: error(context.getString(R.string.quickchat_no_chat))
                    val stored = created.str("stored_session_id") ?: error(context.getString(R.string.quickchat_no_chat))
                    selected = SessionRow(stored, context.getString(R.string.car_new_chat), null, 0.0, "desktop", false, profile = profile)
                    replies.clear(); history.clear(); historyBuffer.clear(); agents.clear()
                    historyOffset = 0; oldestRawId = null; hasOlder = false
                    runtime = id; epoch = connected
                    id
                }
                check(version == generation && allowed && connected == graph.connectedEpoch)
                historyBuffer.append(CarHistoryMessage("local-${System.nanoTime()}", CarRole.User, text.trim(), System.currentTimeMillis()))
                publishHistory()
                // Submit once: a timeout may mean Hermes already accepted the message.
                graph.client.call("prompt.submit", params(row) { put("session_id", sid); put("text", text.trim()) },
                    timeoutMs = 60_000, scoped = false)
                if (version == generation && allowed) { refreshChats(); refreshHistory(); onSent() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (version == generation) error = context.getString(R.string.car_send_failed, e.message.orEmpty())
            } finally {
                if (version == generation) sending = false
            }
        }
    }

    fun startDialog() {
        if (!allowed || startingDialog || dialogActive) return
        ownsDialog = false
        if (graph.liveCall.active) { error = context.getString(R.string.car_dialog_busy); return }
        val version = generation
        val ticket = ++dialogToken
        startingDialog = true
        context.requestPermissions(listOf(android.Manifest.permission.RECORD_AUDIO)) { granted, _ ->
            if (version != generation || ticket != dialogToken || !allowed) return@requestPermissions
            if (android.Manifest.permission.RECORD_AUDIO !in granted) {
                startingDialog = false
                error = context.getString(R.string.dictation_no_mic_permission)
                return@requestPermissions
            }
            scope.launch {
                try {
                    if (!allowed) return@launch
                    graph.client.start()
                    withTimeoutOrNull(20_000) { graph.client.connected.first { it } }
                        ?: throw IllegalStateException(context.getString(R.string.quickchat_unreachable))
                    if (!graph.live.available) graph.live.refresh()
                    check(version == generation && ticket == dialogToken && allowed)
                    if (!graph.live.available || !graph.live.enabled) {
                        error = if (!graph.live.enabled) context.getString(R.string.hermesapp_live_off) else graph.live.statusText()
                        return@launch
                    }
                    if (graph.liveCall.active) { error = context.getString(R.string.car_dialog_busy); return@launch }
                    ownsDialog = true
                    graph.liveCall.start(remote = CarAudio(context, scope,
                        onProblem = { problem ->
                            if (ticket == dialogToken && ownsDialog) {
                                error = problem
                                stopDialog()
                            }
                        },
                        onEnded = {
                            if (ticket == dialogToken && ownsDialog) stopDialog()
                        }))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (ticket == dialogToken) {
                        error = context.getString(R.string.livecall_start_failed, e.message.orEmpty())
                        stopDialog()
                    }
                } finally {
                    if (ticket == dialogToken) startingDialog = false
                }
            }
        }
    }

    fun stopDialog() {
        dialogToken++
        startingDialog = false
        if (ownsDialog && graph.liveCall.active) graph.liveCall.hangUp()
        ownsDialog = false
    }

    val dialogActive get() = ownsDialog && graph.liveCall.active
    val dialogRequested get() = startingDialog || dialogActive
    val activeSessions get() = carActiveSessions(chats + graph.chats.sessions, graph.chats.running,
        selected, running, graph.pulse.homeChatId)

    private fun onEvent(event: HermesEvent) {
        if (allowed && event.type == "sessions.changed") { refreshChats(); refreshHistory(); return }
        if (!allowed || event.sessionId != runtime || epoch != graph.connectedEpoch) return
        val p = event.payload
        val reply = turn.accept(event)
        when (event.type) {
            "message.start" -> running = true
            "message.complete" -> {
                running = false
                if (p.str("status") in setOf("error", "interrupted")) {
                    error = if (p.str("status") == "error") p.str("error") ?: context.getString(R.string.chatstate_hermes_error)
                        else context.getString(R.string.chatstate_stopped)
                } else if (reply != null) {
                    historyBuffer.append(CarHistoryMessage("live-${System.nanoTime()}", CarRole.Assistant,
                        reply.text, System.currentTimeMillis(), reply.truncated))
                    publishHistory()
                }
                refreshHistory()
            }
            "error" -> { running = false; error = p.str("message") ?: context.getString(R.string.chatstate_hermes_error) }
        }
        if (event.type.startsWith("subagent.")) {
            val id = p.str("subagent_id") ?: return
            val index = agents.indexOfFirst { it.id == id }
            val old = agents.getOrNull(index)
            val next = Subagent(id, p.str("goal") ?: old?.goal.orEmpty(), p.str("status") ?: old?.status ?: "running", "")
            if (index < 0) agents += next else agents[index] = next
        }
    }

    fun close() {
        stopDialog()
        unsubscribe()
        generation++
        snapshotNotifications.close()
        scope.cancel()
    }
}

/** Car templates have no Compose recomposer to publish global state writes to snapshotFlow. */
internal class CarSnapshotNotifications(scope: CoroutineScope) {
    private val writes = Channel<Unit>(Channel.CONFLATED)
    private val observer = Snapshot.registerGlobalWriteObserver { writes.trySend(Unit) }
    private val job = scope.launch {
        for (write in writes) Snapshot.sendApplyNotifications()
    }

    fun close() {
        observer.dispose()
        writes.close()
        job.cancel()
    }
}
