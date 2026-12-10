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
import app.hermesandroid.trPlural
import java.net.URLEncoder
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The Evolution panel (`/api/plugins/hermes-atlas-evolution`): the snapshot the plugin serves, and the
// decisions the upstream web dashboard panel sends to /decide. Every action here mirrors a web-panel
// call site: the X-Atlas-Evolution header, the profile scope, one POST, then the snapshot is read again.

data class EvoPending(
    val id: Long,
    val tool: String?,
    val klass: String?,
    val origin: String?,
    val status: String?,
    val lesson: String,
    val bulk: Boolean,
    val fingerprint: String?,
)

data class EvoAutoAction(val id: Long, val at: Long?, val kind: String?, val target: String?, val action: String?)

data class EvoHistoryRow(
    val id: Long?,
    val at: Long?,
    val kind: String?,
    val target: String?,
    val action: String?,
    val actor: String?,
    /** A decision the owner took back: the panel marks the row instead of offering Undo again. */
    val undone: Boolean,
    /** Whether the plugin would still accept an undo — missing counts as yes, like the panel's `!== false`. */
    val undoable: Boolean,
)

data class EvoProposal(
    val id: Long,
    val kind: String?,
    val risk: String?,
    val subject: String?,
    val command: String?,
    val title: String?,
    /** The panel's kindOf, defaulted: a change the plugin cannot apply here is the owner's to run. */
    val category: String,
    val what: String?,
    val advice: String?,
    val does: String?,
    val undo: String?,
    val canApply: Boolean,
    val bulk: Boolean,
    val lesson: String?,
    val textHidden: Boolean,
)

data class EvoSettings(
    val values: JsonObject,
    val reload: List<String>,
    val recommended: JsonObject?,
    val reloadKeys: List<String>,
    val problems: List<String>,
)

/** 0.14's fleet view: every profile of this Hermes, the gateway and the Auto-for-every-profile state. */
data class EvoFleet(
    val profile: String?,
    val generated: Long?,
    val autoOn: Boolean,
    val autoAt: Long?,
    val fleetMd: String?,
    val autoMd: String?,
)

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
    val canDecide: Boolean,
    val decideReason: String?,
    val proposals: List<EvoProposal>,
    val settings: EvoSettings?,
    /** 0.14: what the last Hermes update left behind, in a few lines — the panel shows it on Overview. */
    val fleetAlertMd: String?,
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

    /** The panel's `working`: one decision at a time, every action button disabled while it is set. */
    var working by mutableStateOf(false)
        private set

    /** 0.14's fleet view: every profile of this Hermes, the gateway, and the Auto-for-every-profile state. */
    var fleet by mutableStateOf<EvoFleet?>(null)
        private set
    /** True until the fleet answer: a skeleton in the Fleet tab, not an error. */
    var fleetLoading by mutableStateOf(false)
        private set
    var fleetError by mutableStateOf<String?>(null)
        private set
    /** /fleet answered 404: the dashboard still runs the older plugin — the panel says "restart it". */
    var fleetMissing by mutableStateOf(false)
        private set

    /** A command the owner has to run in the terminal (a decision's `run_this`): the panel keeps it on
     * screen with Copy until dismissed; here one at a time — the newest replaces an older one. */
    var runCommand by mutableStateOf<String?>(null)
        private set

    /** The panel's `data.target`: set when the snapshot was re-fetched through the dashboard's own
     * process for a profile it does not run itself, so decide carries profile=current&target=<profile>. */
    private var decideTarget: String? = null

    // The route refuses a decision without this header (403 missing_header); the body is JSON either way.
    private val decideHeaders = mapOf("X-Atlas-Evolution" to "1", "Content-Type" to "application/json")

    /** The panel's decide URL: `?lang=` plus scope() — a profile the dashboard does not run is decided
     * through the dashboard's own process, which is the only one that can see the login. */
    private fun decideUrl(): String {
        val path = "/api/plugins/hermes-atlas-evolution/decide?lang="
        val target = decideTarget
        return if (target != null) path + "&profile=current&target=" + URLEncoder.encode(target, "UTF-8")
        else client.withProfile(path)
    }

    /** The fleet view's URL: the same scope() the panel applies — read through the dashboard's own
     * process when the profile on screen is not the one the dashboard runs. */
    private fun fleetUrl(): String {
        val path = "/api/plugins/hermes-atlas-evolution/fleet?lang="
        val target = decideTarget
        return if (target != null) path + "&profile=current&target=" + URLEncoder.encode(target, "UTF-8")
        else client.withProfile(path)
    }

    /** The fleet view, read when its tab opens (the panel reads it on open, not with the snapshot).
     * A 404 means the dashboard still runs the older plugin: say "restart it", like the panel does. */
    fun loadFleet() = graph.scope.launch {
        fleetLoading = true
        try {
            val r = client.rest("GET", fleetUrl()).obj()
            if (r == null) {
                fleetError = tr(R.string.evolutionstate_load_failed)
            } else {
                val auto = r["auto"].obj()
                fleet = EvoFleet(
                    r.str("profile"),
                    epochMs(r.num("generated")),
                    auto?.bool("on") == true,
                    epochMs(auto?.num("at")),
                    r.str("fleet_md"),
                    r.str("auto_md"),
                )
                fleetError = null
                fleetMissing = false
            }
        } catch (e: Exception) {
            if (e is HttpError && e.code == 404) {
                fleetMissing = true
                fleet = null
            } else {
                fleetError = e.message ?: tr(R.string.evolutionstate_load_failed)
            }
        } finally {
            fleetLoading = false
        }
    }

    /** 0.14's Auto-for-every-profile switch: one fleet_auto decision — the same send() the panel uses,
     * then the fleet view is read again so the switch reflects what happened. */
    fun decideFleetAuto(on: Boolean) {
        decide(buildJsonObject {
            put("kind", "fleet_auto")
            put("on", on)
        }) {
            graph.notify(tr(if (on) R.string.evolutionstate_fleet_done_on else R.string.evolutionstate_fleet_done_off))
            loadFleet()
        }
    }

    fun load() = graph.scope.launch {
        loading = true
        try {
            val path = "/api/plugins/hermes-atlas-evolution/snapshot?days=7"
            var r = client.rest("GET", client.withProfile(path)).obj()
            var target: String? = null
            // The panel's re-fetch branch: a profile the dashboard does not run is served by its own
            // plugin host, which cannot see the login and never decides. Ask the dashboard's own process
            // instead, and adopt its answer only when it is for the same profile — its verdict counts.
            if (r != null && r.bool("can_decide") != true && r.str("decide_reason") == "other_profile") {
                val profile = r.str("profile")
                if (profile != null) {
                    val own = runCatching {
                        client.rest("GET", "$path&profile=current&target=" + URLEncoder.encode(profile, "UTF-8")).obj()
                    }.getOrNull()
                    if (own != null && own.str("profile") == profile) {
                        r = own
                        target = profile
                    }
                }
            }
            decideTarget = target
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

    /** One decision, the way the web panel sends it: the header, the scope, one POST — then the
     * snapshot is read again. [onDone] sees the reply and words it; a failed request notifies its own
     * message and does not reload, like the panel's send(). Buttons stay inert unless can_decide. */
    fun decide(body: JsonObject, onDone: (JsonObject?) -> Unit) {
        val snap = snapshot
        if (snap == null || !snap.canDecide || working) return
        working = true
        graph.scope.launch {
            try {
                val reply = client.rest("POST", decideUrl(), body, headers = decideHeaders).obj()
                onDone(reply)
                load()
            } catch (e: Exception) {
                graph.notify(e.message ?: tr(R.string.evolutionstate_decide_failed))
            } finally {
                working = false
            }
        }
    }

    /** A waiting lesson: approve or reject, with the fingerprint the owner saw — a lesson whose text
     * changed meanwhile is refused instead of decided blind. */
    fun decideLesson(row: EvoPending, action: String) {
        decide(buildJsonObject {
            put("kind", "lesson")
            put("id", row.id)
            put("action", action)
            row.fingerprint?.let { put("shown", it) }
        }) { reply ->
            when {
                reply == null || reply.bool("decided") != false ->
                    graph.notify(tr(if (action == "reject") R.string.evolutionstate_done_reject else R.string.evolutionstate_done_approve))
                reply.str("reason") == "changed" ->
                    graph.notify(trPlural(R.plurals.evolutionstate_skipped_changed, 1, 1))
                else -> graph.notify(reasonWord(reply.str("reason")))
            }
        }
    }

    /** The panel's Approve all: every bulk-flagged waiting lesson at once, each with the fingerprint
     * shown. A lesson the agent proposed is not bulk — it waits for its own decision. */
    fun approveAllPending() {
        val bulk = snapshot?.pending.orEmpty().filter { it.bulk }
        if (bulk.isEmpty()) return
        decide(buildJsonObject {
            put("kind", "all")
            put("items", buildJsonObject {
                bulk.forEach { row -> row.fingerprint?.let { put(row.id.toString(), it) } }
            })
        }) { reply ->
            val approved = (reply?.get("approved") as? JsonArray)?.size ?: 0
            val skipped = (reply?.get("skipped") as? JsonArray).orEmpty().count { it.obj()?.str("reason") == "changed" }
            graph.notify(
                trPlural(R.plurals.evolutionstate_done_all, approved, approved) +
                    if (skipped > 0) " " + trPlural(R.plurals.evolutionstate_skipped_changed, skipped, skipped) else ""
            )
        }
    }

    /** A proposal decision: approve or reject. Approving a change the plugin cannot apply answers with
     * the command to run — it stays on screen until dismissed. */
    fun decideProposal(row: EvoProposal, action: String) {
        decide(buildJsonObject {
            put("kind", "proposal")
            put("id", row.id)
            put("action", action)
        }) { reply ->
            val run = reply?.str("run_this")
            if (run != null) runCommand = run else graph.notify(tr(R.string.evolutionstate_done_proposal))
        }
    }

    /** The panel's Dismiss (an advice proposal): a reject that says why it is gone for 30 days. */
    fun dismissProposal(row: EvoProposal) {
        decide(buildJsonObject {
            put("kind", "proposal")
            put("id", row.id)
            put("action", "reject")
        }) { graph.notify(tr(R.string.evolutionstate_done_dismissed)) }
    }

    /** Apply one change the plugin can apply itself. */
    fun applyProposal(row: EvoProposal) {
        decide(buildJsonObject {
            put("kind", "apply")
            put("id", row.id)
        }) { reply ->
            val applied = reply?.get("applied")
            when {
                reply?.bool("applied") == true -> graph.notify(tr(R.string.evolutionstate_done_applied))
                applied is JsonArray -> graph.notify(trPlural(R.plurals.evolutionstate_done_applied_n, applied.size, applied.size))
                reply?.str("reason") == "already" -> graph.notify(tr(R.string.evolutionstate_done_already))
                else -> graph.notify(tr(R.string.evolutionstate_done_changed))
            }
        }
    }

    /** The panel's Apply all: the bulk-flagged proposals ten ids at a time, one request after another,
     * with one notice for all of them — and a reload after the batch, a failure included. */
    fun applyAllProposals() {
        val changes = snapshot?.proposals.orEmpty().filter { it.bulk }
        if (changes.isEmpty()) return
        val bodies = changes.map { it.id }.chunked(10).map { ids ->
            buildJsonObject {
                put("kind", "apply_all")
                put("ids", buildJsonArray { ids.forEach { id -> add(JsonPrimitive(id)) } })
            }
        }
        if (working || snapshot?.canDecide != true) return
        working = true
        graph.scope.launch {
            val results = mutableListOf<JsonObject>()
            val failure = runCatching {
                bodies.forEach { body ->
                    client.rest("POST", decideUrl(), body, headers = decideHeaders).obj()?.let { results.add(it) }
                }
            }.exceptionOrNull()
            working = false
            if (failure != null) {
                graph.notify(failure.message ?: tr(R.string.evolutionstate_decide_failed))
            } else {
                var applied = 0
                val skipped = mutableListOf<String>()
                results.forEach { reply ->
                    applied += (reply.get("applied") as? JsonArray)?.size ?: 0
                    (reply.get("skipped") as? JsonArray).orEmpty().forEach { item ->
                        skipped.add("#" + (item.obj()?.num("id")?.toLong() ?: 0) + " " + reasonWord(item.obj()?.str("reason")))
                    }
                }
                graph.notify(
                    trPlural(R.plurals.evolutionstate_done_applied_n, applied, applied) +
                        if (skipped.isNotEmpty()) " " + tr(R.string.evolutionstate_not_applied, skipped.size) + " " + skipped.joinToString("; ") else ""
                )
            }
            load()
        }
    }

    /** Undo one decision from the history, while what it changed is still as it left it. */
    fun undoDecision(row: EvoHistoryRow) {
        val id = row.id ?: return
        decide(buildJsonObject {
            put("kind", "undo")
            put("id", id)
        }) { reply ->
            if (reply?.bool("undone") == true) graph.notify(tr(R.string.evolutionstate_done_undo))
            else graph.notify(reasonWord(reply?.str("reason")))
        }
    }

    /** The sticky command's Close button: it stays until the owner says they are done with it. */
    fun dismissRunCommand() {
        runCommand = null
    }

    /** The panel's reason(): a code in words, a sentence as it came, anything else named by its code. */
    private fun reasonWord(code: String?): String = when {
        code.isNullOrBlank() -> tr(R.string.evolutionstate_reason_other)
        code.any { it.isWhitespace() } -> code
        code == "changed" || code == "not_open" -> tr(R.string.evolutionstate_done_changed)
        code.startsWith("changed_since") -> tr(R.string.evolutionstate_reason_changed_since)
        code == "already_undone" -> tr(R.string.evolutionstate_reason_already_undone)
        code == "nothing_to_undo" -> tr(R.string.evolutionstate_reason_nothing)
        code == "unknown_current" -> tr(R.string.evolutionstate_reason_unknown_current)
        code == "already" -> tr(R.string.evolutionstate_done_already)
        code == "invalid" || code == "invalid_id" -> tr(R.string.evolutionstate_reason_invalid)
        code == "unknown" -> tr(R.string.evolutionstate_reason_unknown)
        code == "agent_needs_single" -> tr(R.string.evolutionscreen_agent_single)
        code == "one_by_one" -> tr(R.string.evolutionstate_reason_one_by_one)
        code == "busy" -> tr(R.string.evolutionstate_reason_busy)
        code == "no_room" -> tr(R.string.evolutionstate_reason_no_room)
        code == "no_copy" -> tr(R.string.evolutionstate_reason_no_copy)
        code.startsWith("not_") -> tr(R.string.evolutionstate_reason_not_state)
        else -> tr(R.string.evolutionstate_reason_other_code, code)
    }
}

/** The snapshot's timestamps are epoch seconds as floats; everything here keeps epoch millis. */
private fun epochMs(v: Double?): Long? = v?.let { (it * 1000).toLong() }

/** A JSON string item, or null for anything else — JSON null and numbers included. */
private fun JsonElement.asText(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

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
                p.str("fingerprint"),
            )
        },
        automatic?.str("mode"),
        (automatic?.get("recent") as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { a ->
            EvoAutoAction(a.num("id")?.toLong() ?: 0L, epochMs(a.num("at")), a.str("kind"), a.str("target"), a.str("action"))
        },
        (o["history"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { h ->
            EvoHistoryRow(
                h.num("id")?.toLong(),
                epochMs(h.num("at")),
                h.str("kind"),
                h.str("target"),
                h.str("action"),
                h.str("actor"),
                // undone is a timestamp when the decision was taken back, null (absent) otherwise.
                h.num("undone") != null,
                h.bool("undoable") != false,
            )
        },
        o.str("report_md"),
        o.str("status_md"),
        o.str("health_md"),
        o.bool("can_decide") == true,
        o.str("decide_reason"),
        (o["proposals"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { p ->
            val explain = p["explain"].obj()
            val category = explain?.str("category")
            // The panel's kindOf: a change the plugin has no way to apply here is the owner's to run.
            val kind = if (category == "change" && explain?.bool("can_apply") == false) "manual" else category ?: "manual"
            EvoProposal(
                p.num("id")?.toLong() ?: 0L,
                p.str("kind"),
                p.str("risk"),
                p.str("subject"),
                p.str("command"),
                explain?.str("title") ?: p.str("kind"),
                kind,
                explain?.str("what"),
                explain?.str("advice"),
                explain?.str("does"),
                explain?.str("undo"),
                explain?.bool("can_apply") == true,
                explain?.bool("bulk") == true,
                p["evidence"].obj()?.str("lesson"),
                p.bool("text_hidden") == true,
            )
        },
        o["settings"].obj()?.let { st ->
            EvoSettings(
                st["values"].obj() ?: JsonObject(emptyMap()),
                (st["reload"] as? JsonArray).orEmpty().mapNotNull { it.asText() },
                st["recommended"].obj(),
                (st["reload_keys"] as? JsonArray).orEmpty().mapNotNull { it.asText() },
                (st["problems"] as? JsonArray).orEmpty().mapNotNull { it.asText() },
            )
        },
        // Absent on the older plugin: the Overview card simply does not show.
        o.str("fleet_alert_md"),
    )
}