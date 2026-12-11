package app.hermesandroid.wiki

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.net.HttpError
import app.hermesandroid.net.num
import app.hermesandroid.net.obj
import app.hermesandroid.net.str
import app.hermesandroid.tr
import java.io.InterruptedIOException
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Memory Wiki (`/api/plugins/memory-wiki/*`), read-only: the subjects and daily logs the host plugin keeps.

data class WikiSession(
    val id: String,
    val title: String?,
    val source: String?,
    val startedAt: Long?,
    val lastActive: Long?,
    val preview: String,
)

data class WikiSnippet(val messageId: Long?, val sessionId: String?, val role: String, val timestamp: Long?, val text: String)

data class WikiSubject(
    val slug: String,
    val name: String,
    val keywords: List<String>,
    val sessionCount: Int,
    val messageCount: Int,
    val firstSeen: Long?,
    val lastSeen: Long?,
    val sessions: List<WikiSession>,
    val snippets: List<WikiSnippet>,
)

data class WikiDaySubject(val slug: String, val name: String, val count: Int)
data class WikiWorkItem(val sessionId: String?, val kind: String, val text: String, val timestamp: Long?)

data class WikiDay(
    val date: String,
    val sessionCount: Int,
    val messageCount: Int,
    val subjects: List<WikiDaySubject>,
    val workItems: List<WikiWorkItem>,
)

enum class WikiTab { Subjects, Days }

// A cold wiki request makes the host index the whole session history: on a 1.6 GB state.db that measured
// ~40 s (2026-12-09), past the client's default 30 s read timeout — the page sat on its skeleton, then gave
// up. Lists get 120 s; details 60 s (they run right after a list load has warmed the cache). One automatic
// retry covers a scan that outlives the request: the host keeps indexing after the client disconnects, so a
// second attempt usually lands on a warm cache.
private const val LIST_TIMEOUT_SEC = 120L
private const val DETAIL_TIMEOUT_SEC = 60L
private const val LOAD_MAX_ATTEMPTS = 2
private const val LOAD_RETRY_DELAY_MS = 2_500L

class WikiState(private val graph: AppGraph) {
    private val client = graph.client
    var tab by mutableStateOf(WikiTab.Subjects)
    var query by mutableStateOf("")
    val subjects = mutableStateListOf<WikiSubject>()
    val days = mutableStateListOf<WikiDay>()

    /** True until the first answer: a skeleton then, not "no subjects". */
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** The plugin answered 404 on the list: it isn't turned on in this Hermes. */
    var missing by mutableStateOf(false)
        private set
    var detail by mutableStateOf<WikiSubject?>(null)
        private set
    var dayDetail by mutableStateOf<WikiDay?>(null)
        private set
    var detailLoading by mutableStateOf(false)
        private set
    private var searchJob: Job? = null

    /** Debounced search: every keystroke restarts a 400 ms beat, then refetches with ?q=. */
    fun search(q: String) {
        query = q
        searchJob?.cancel()
        searchJob = graph.scope.launch {
            delay(400)
            load()
        }
    }

    /** One list fetch for the current tab. Split out of [load] so the retry loop stays readable. */
    private suspend fun fetchList() {
        when (tab) {
            WikiTab.Subjects -> {
                val q = query.trim()
                val params = buildList {
                    add("limit=100")
                    if (q.isNotEmpty()) add("q=" + URLEncoder.encode(q, "UTF-8"))
                }.joinToString("&")
                val r = client.rest("GET", client.withProfile("/api/plugins/memory-wiki/subjects?$params"), timeoutSec = LIST_TIMEOUT_SEC).obj()
                val list = (r?.get("subjects") as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull { o -> subjectOf(o) }
                // A newer search may have superseded this one mid-flight: only apply it while it is still current.
                if (q == query.trim()) {
                    subjects.clear()
                    subjects.addAll(list)
                }
            }
            WikiTab.Days -> {
                val r = client.rest("GET", client.withProfile("/api/plugins/memory-wiki/days?limit=60"), timeoutSec = LIST_TIMEOUT_SEC).obj()
                val list = (r?.get("daily_logs") as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull { o -> dayOf(o) }
                days.clear()
                days.addAll(list)
            }
        }
    }

    /**
     * Fetch the current tab, retrying once after a short beat: a cold host scan can outlive the first request
     * (the host keeps indexing after the client gives up), and the retry then lands on a warm cache. The skeleton
     * stays up throughout — [loading] is only cleared in the finally — so a slow first scan never looks empty.
     */
    fun load(): Job = graph.scope.launch {
        loading = true
        error = null
        missing = false
        try {
            var attempt = 0
            while (attempt < LOAD_MAX_ATTEMPTS) {
                attempt++
                try {
                    fetchList()
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is HttpError && e.code == 404) {
                        // The plugin answered 404 on the list: it isn't turned on in this Hermes. Retrying can't change that.
                        missing = true
                        subjects.clear()
                        days.clear()
                        return@launch
                    }
                    if (attempt >= LOAD_MAX_ATTEMPTS) {
                        error = when {
                            // A read timeout means the host is still indexing; say so instead of showing "timeout".
                            e is InterruptedIOException -> tr(R.string.wikistate_load_slow)
                            else -> e.message ?: tr(R.string.wikistate_load_failed)
                        }
                    } else {
                        delay(LOAD_RETRY_DELAY_MS)
                    }
                }
            }
        } finally {
            loading = false
        }
    }

    fun openSubject(slug: String) {
        detailLoading = true
        graph.scope.launch {
            try {
                val r = client.rest("GET", client.withProfile("/api/plugins/memory-wiki/subjects/${enc(slug)}"), timeoutSec = DETAIL_TIMEOUT_SEC).obj()
                detail = r?.get("subject")?.obj()?.let(::subjectOf)
            } catch (e: Exception) {
                graph.notify(tr(R.string.wikistate_open_failed, e.message.orEmpty()))
            } finally {
                detailLoading = false
            }
        }
    }

    fun openDay(date: String) {
        detailLoading = true
        graph.scope.launch {
            try {
                val r = client.rest("GET", client.withProfile("/api/plugins/memory-wiki/days/${enc(date)}"), timeoutSec = DETAIL_TIMEOUT_SEC).obj()
                dayDetail = r?.get("daily_log")?.obj()?.let(::dayOf)
            } catch (e: Exception) {
                graph.notify(tr(R.string.wikistate_open_failed, e.message.orEmpty()))
            } finally {
                detailLoading = false
            }
        }
    }

    fun closeDetail() {
        detail = null
        dayDetail = null
    }

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}

/** The wiki's timestamps are epoch seconds as floats; everything here keeps epoch millis. */
private fun epochMs(v: Double?): Long? = v?.let { (it * 1000).toLong() }

private fun sessionOf(o: JsonObject) = WikiSession(
    o.str("id").orEmpty(), o.str("title"), o.str("source"), epochMs(o.num("started_at")), epochMs(o.num("last_active")), o.str("preview").orEmpty(),
)

private fun snippetOf(o: JsonObject) = WikiSnippet(
    o.num("message_id")?.toLong(), o.str("session_id"), o.str("role").orEmpty(), epochMs(o.num("timestamp")), o.str("text").orEmpty(),
)

private fun subjectOf(o: JsonObject): WikiSubject? {
    val slug = o.str("slug")?.takeIf { it.isNotEmpty() } ?: return null
    return WikiSubject(
        slug,
        o.str("name")?.ifBlank { null } ?: slug,
        (o["keywords"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        o.num("session_count")?.toInt() ?: 0,
        o.num("message_count")?.toInt() ?: 0,
        epochMs(o.num("first_seen")),
        epochMs(o.num("last_seen")),
        (o["sessions"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map(::sessionOf),
        (o["snippets"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map(::snippetOf),
    )
}

private fun dayOf(o: JsonObject): WikiDay? {
    val date = o.str("date")?.takeIf { it.isNotEmpty() } ?: return null
    return WikiDay(
        date,
        o.num("session_count")?.toInt() ?: 0,
        o.num("message_count")?.toInt() ?: 0,
        (o["subjects"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull { s ->
            s.str("slug")?.takeIf { it.isNotEmpty() }?.let { slug -> WikiDaySubject(slug, s.str("name")?.ifBlank { null } ?: slug, s.num("count")?.toInt() ?: 0) }
        },
        (o["work_items"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { w ->
            WikiWorkItem(w.str("session_id"), w.str("kind").orEmpty(), w.str("text").orEmpty(), epochMs(w.num("timestamp")))
        },
    )
}
