package app.hermesandroid.evolution

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.net.HttpError
import app.hermesandroid.net.bool
import app.hermesandroid.net.num
import app.hermesandroid.net.obj
import app.hermesandroid.net.str
import app.hermesandroid.tr
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

// Evolution panel (`/api/plugins/hermes-atlas-evolution/snapshot`), read-only: the upstream decide/approve/
// reject routes are deliberately never called from here — this screen only reads what the plugin recorded.

data class EvoPending(
    val id: Long,
    val tool: String?,
    val klass: String?,
    val origin: String?,
    val status: String?,
    val lesson: String,
    val bulk: Boolean,
)

data class EvoAutoAction(val id: Long, val at: Long?, val kind: String?, val target: String?, val action: String?)

data class EvoHistoryRow(val id: Long?, val at: Long?, val kind: String?, val target: String?, val action: String?, val actor: String?)

data class EvoSnapshot(
    val profile: String?,
    val version: String?,
    val mode: String?,
    val days: Int?,
    val generated: Long?,
    val pending: List<EvoPending>,
    val automaticMode: String?,
    val automatic: List<EvoAutoAction>,
    val history: List<EvoHistoryRow>,
    val reportMd: String?,
    val statusMd: String?,
    val healthMd: String?,
)

class EvolutionState(private val graph: AppGraph) {
    private val client = graph.client

    var snapshot by mutableStateOf<EvoSnapshot?>(null)
        private set

    /** True until the first answer: a skeleton then, not an error. */
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** The plugin answered 404: it isn't turned on in this Hermes. */
    var missing by mutableStateOf(false)
        private set

    fun load() = graph.scope.launch {
        loading = true
        try {
            val r = client.rest("GET", client.withProfile("/api/plugins/hermes-atlas-evolution/snapshot?days=7")).obj()
            val snap = r?.let(::snapshotOf)
            // A reply that isn't the snapshot object is a contract break: say so rather than show an empty panel.
            if (snap == null) error = tr(R.string.evolutionstate_load_failed)
            else {
                snapshot = snap
                error = null
                missing = false
            }
        } catch (e: Exception) {
            if (e is HttpError && e.code == 404) {
                missing = true
                snapshot = null
            } else {
                error = e.message ?: tr(R.string.evolutionstate_load_failed)
            }
        } finally {
            loading = false
        }
    }
}

/** The snapshot's timestamps are epoch seconds as floats; everything here keeps epoch millis. */
private fun epochMs(v: Double?): Long? = v?.let { (it * 1000).toLong() }

/** Every field is optional: a half-empty snapshot renders what it has and skips the rest. */
private fun snapshotOf(o: JsonObject): EvoSnapshot {
    val automatic = o["automatic"].obj()
    return EvoSnapshot(
        o.str("profile"),
        o.str("version"),
        o.str("mode"),
        o.num("days")?.toInt(),
        epochMs(o.num("generated")),
        (o["pending"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { p ->
            EvoPending(
                p.num("id")?.toLong() ?: 0L,
                p.str("tool"),
                p.str("class"),
                p.str("origin"),
                p.str("status"),
                p.str("lesson").orEmpty(),
                p.bool("bulk") == true,
            )
        },
        automatic?.str("mode"),
        (automatic?.get("recent") as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { a ->
            EvoAutoAction(a.num("id")?.toLong() ?: 0L, epochMs(a.num("at")), a.str("kind"), a.str("target"), a.str("action"))
        },
        (o["history"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { h ->
            EvoHistoryRow(h.num("id")?.toLong(), epochMs(h.num("at")), h.str("kind"), h.str("target"), h.str("action"), h.str("actor"))
        },
        o.str("report_md"),
        o.str("status_md"),
        o.str("health_md"),
    )
}
