package app.hermesandroid.evolution

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.chat.AfMarkdown
import app.hermesandroid.tr
import app.hermesandroid.trPlural
import app.hermesandroid.ui.components.EmptyState
import app.hermesandroid.ui.components.ErrorState
import app.hermesandroid.ui.components.Eyebrow
import app.hermesandroid.ui.components.Pill
import app.hermesandroid.ui.components.Refreshable
import app.hermesandroid.ui.components.ScreenHeader
import app.hermesandroid.ui.components.Skeleton
import app.hermesandroid.ui.icons.AF
import app.hermesandroid.ui.shell.PageBar
import app.hermesandroid.ui.shell.profileTitle
import app.hermesandroid.ui.theme.C
import app.hermesandroid.ui.theme.CType
import app.hermesandroid.ui.theme.Haptic
import app.hermesandroid.ui.theme.Radii
import app.hermesandroid.ui.theme.pressable
import app.hermesandroid.ui.theme.row
import app.hermesandroid.ui.theme.semibold
import app.hermesandroid.ui.theme.settingsCard
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Evolution screen's tabs: the landing, the two decision queues, the record, the fleet, the knobs. */
private enum class EvoTab { Overview, Waiting, Proposals, History, Fleet, Settings }

/** Each tab's label, for the scrollable chip bar. */
private fun EvoTab.label(): Int = when (this) {
    EvoTab.Overview -> R.string.evolutionscreen_tab_overview
    EvoTab.Waiting -> R.string.evolutionscreen_waiting
    EvoTab.Proposals -> R.string.evolutionscreen_proposals
    EvoTab.History -> R.string.evolutionscreen_history
    EvoTab.Fleet -> R.string.evolutionscreen_tab_fleet
    EvoTab.Settings -> R.string.evolutionscreen_settings
}

/**
 * The Evolution panel over the chat: what the plugin learned, what waits for a decision, the open
 * proposals, what ran on its own, the decision log and the plugin's settings. The decisions mirror
 * the upstream web dashboard panel: the same /decide bodies, the same header and profile scope, and
 * the snapshot is read again after each one. Buttons stay inert while can_decide is false — one
 * line says why — and while a request is in flight.
 *
 * The snapshot is presented as tabs — Overview, Waiting, Proposals, History, Fleet, Settings — so the
 * panel reads as a place with sections instead of one long stream. Every tab opens with a
 * plain-language line saying what it is; the run-this command and the read-only reason stay above
 * the tabs, where no single tab can bury them. The Fleet tab (0.14) reads /fleet when it opens, like
 * the web panel, and carries the Auto-for-every-profile switch behind the same can_decide gate.
 */
@Composable
fun EvolutionScreen(graph: AppGraph, bottomInset: Dp, onBack: () -> Unit) {
    val s = graph.evolution
    LaunchedEffect(Unit) { s.load() }
    val snap = s.snapshot
    val settings = snap?.settings
    // The settings editor's working copy — the panel's `form`. It resets when the server's values
    // change (a reload reporting the same values keeps the owner's edits) and lives here, above the
    // tabs, so switching tab or scrolling the panel away never throws an edit away.
    var form by remember(settings?.values?.toString()) {
        mutableStateOf(settings?.values ?: JsonObject(emptyMap()))
    }
    var tab by remember { mutableStateOf(EvoTab.Overview) }
    Column(Modifier.fillMaxSize()) {
        PageBar(onBack)
        if (s.missing) {
            EmptyState(AF.Sparkles, stringResource(R.string.evolutionscreen_no_plugin), Modifier.fillMaxWidth())
        } else {
            ScreenHeader(profileTitle(snap?.profile ?: graph.profile), stringResource(R.string.evolution_title), snap?.version)
            // The header carries profile + version (ScreenHeader) and mode + window + age (this line).
            val meta = listOfNotNull(
                snap?.mode?.takeIf { it.isNotBlank() },
                snap?.days?.let { stringResource(R.string.evolutionscreen_days, it) },
                snap?.generated?.let { stringResource(R.string.evolutionscreen_generated, dateTime(it)) },
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, style = CType.footnote, color = C.colors.secondary, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp))
            }
            // Why the panel is read-only, when it is: the plugin's decide reason, in one line. Above
            // the tabs, so every tab sees it while the decision buttons below it stay hidden.
            if (snap != null && !snap.canDecide) {
                Text(
                    stringResource(
                        when (snap.decideReason) {
                            "shared_token" -> R.string.evolutionscreen_readonly_shared
                            "other_profile" -> R.string.evolutionscreen_readonly_other
                            else -> R.string.evolutionscreen_readonly
                        }
                    ),
                    style = CType.footnote, color = C.colors.secondary,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                )
            }
            // A command the owner has to run: the panel keeps it on screen, with Copy, until dismissed.
            // Above the tabs — it belongs to no single tab, and a decision made on one must not be
            // buried by switching to another.
            s.runCommand?.let { command ->
                Column(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp).settingsCard(Radii.md).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.evolutionscreen_run_after), style = CType.subheadline, color = C.colors.text)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SelectionContainer(Modifier.weight(1f)) { Text(command, style = CType.data, color = C.colors.secondary) }
                        CopyButton(command)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { s.dismissRunCommand() }) { Text(stringResource(R.string.evolutionscreen_close)) }
                    }
                }
            }
            // Six tabs do not fit a weighted Segmented bar on a phone without wrapping, so the chip
            // row scrolls — the same Pill language the settings choices use.
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EvoTab.entries.forEach { t ->
                    Pill(stringResource(t.label()), selected = t == tab, onClick = { tab = t })
                }
            }
            Refreshable({ s.load().join(); if (tab == EvoTab.Fleet) s.loadFleet().join() }) {
                Column(Modifier.fillMaxSize()) {
                    s.error?.let { err -> ErrorState(err) { s.load() } }
                    if (snap == null) {
                        if (s.loading) Skeleton()
                    } else {
                        when (tab) {
                            EvoTab.Overview -> OverviewList(snap, bottomInset) { tab = it }
                            EvoTab.Waiting -> WaitingList(s, snap, bottomInset)
                            EvoTab.Proposals -> ProposalsList(s, snap, bottomInset)
                            EvoTab.History -> HistoryList(s, snap, bottomInset)
                            EvoTab.Fleet -> FleetList(s, snap, bottomInset)
                            EvoTab.Settings -> SettingsList(graph, s, snap, bottomInset, form) { key, value ->
                                form = JsonObject(form.toMutableMap().apply { put(key, value) })
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The landing tab: what the panel is, the key numbers, and the plugin's own reports. */
@Composable
private fun OverviewList(snap: EvoSnapshot, bottomInset: Dp, onJump: (EvoTab) -> Unit) {
    val c = C.colors
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row("intro") {
            Text(stringResource(R.string.evolutionscreen_intro), style = CType.callout, color = c.text, modifier = Modifier.fillMaxWidth())
        }
        row("stats") { StatsCard(snap, onJump) }
        // 0.14: what the last Hermes update left behind — the panel shows the same notice on Overview.
        snap.fleetAlertMd?.takeIf { it.isNotBlank() }?.let { md ->
            row("fleet-alert") {
                Column(
                    Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.evolutionscreen_fleet_alert), style = CType.subheadline.semibold(), color = c.attention)
                    SelectionContainer { AfMarkdown(md, 0.9f) }
                }
            }
        }
        // The plugin's own markdown, rendered and selectable, each under what it says.
        snap.reportMd?.takeIf { it.isNotBlank() }?.let { md ->
            row("h-report") { SectionHead(stringResource(R.string.evolutionscreen_report), stringResource(R.string.evolutionscreen_report_hint)) }
            row("report") { SelectionContainer { AfMarkdown(md, 0.9f) } }
        }
        snap.statusMd?.takeIf { it.isNotBlank() }?.let { md ->
            row("h-status") { SectionHead(stringResource(R.string.evolutionscreen_status), stringResource(R.string.evolutionscreen_status_hint)) }
            row("status") { SelectionContainer { AfMarkdown(md, 0.9f) } }
        }
        snap.healthMd?.takeIf { it.isNotBlank() }?.let { md ->
            row("h-health") { SectionHead(stringResource(R.string.evolutionscreen_health), stringResource(R.string.evolutionscreen_health_hint)) }
            row("health") { SelectionContainer { AfMarkdown(md, 0.9f) } }
        }
    }
}

/** (1) Waiting: lessons that want a decision, newest first as the plugin sent them. */
@Composable
private fun WaitingList(s: EvolutionState, snap: EvoSnapshot, bottomInset: Dp) {
    val c = C.colors
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row("waiting-hint") { Hint(stringResource(R.string.evolutionscreen_waiting_hint)) }
        val bulk = snap.pending.filter { it.bulk }
        if (snap.canDecide && bulk.isNotEmpty()) {
            row("approve-all") {
                TextButton(onClick = { s.approveAllPending() }, enabled = !s.working) {
                    Text(trPlural(R.plurals.evolutionscreen_approve_all, bulk.size, bulk.size), color = c.accent)
                }
            }
        }
        if (snap.pending.isEmpty()) {
            row("waiting-none") { Text(stringResource(R.string.evolutionscreen_no_pending), style = CType.footnote, color = c.secondary) }
        }
        snap.pending.forEachIndexed { i, p -> row("pending-$i") { PendingCard(s, snap, p) } }
    }
}

/** (2) Proposals: the plugin's open queue, changes first as the panel orders them. */
@Composable
private fun ProposalsList(s: EvolutionState, snap: EvoSnapshot, bottomInset: Dp) {
    val c = C.colors
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row("proposals-hint") { Hint(stringResource(R.string.evolutionscreen_proposals_hint)) }
        val proposals = snap.proposals.sortedBy { PROPOSAL_ORDER.indexOf(it.category) }
        val changes = proposals.filter { it.bulk }
        if (snap.canDecide && changes.isNotEmpty()) {
            row("apply-all") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { s.applyAllProposals() }, enabled = !s.working) {
                        Text(trPlural(R.plurals.evolutionscreen_apply_all, changes.size, changes.size), color = c.accent)
                    }
                    Text(stringResource(R.string.evolutionscreen_apply_all_hint), style = CType.footnote, color = c.secondary, modifier = Modifier.weight(1f))
                }
            }
        }
        if (proposals.isEmpty()) {
            row("proposals-none") { Text(stringResource(R.string.evolutionscreen_no_proposals), style = CType.footnote, color = c.secondary) }
        }
        proposals.forEachIndexed { i, p -> row("proposal-$i") { ProposalCard(s, snap, p) } }
    }
}

/** (3)+(4) History: what ran on its own, then the decision log with the undo the plugin still honours. */
@Composable
private fun HistoryList(s: EvolutionState, snap: EvoSnapshot, bottomInset: Dp) {
    val c = C.colors
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row("history-hint") { Hint(stringResource(R.string.evolutionscreen_history_hint)) }
        row("h-automatic") { SectionLabel(stringResource(R.string.evolutionscreen_automatic)) }
        if (snap.automatic.isEmpty()) {
            row("automatic-none") { Text(stringResource(R.string.evolutionscreen_none), style = CType.footnote, color = c.secondary) }
        }
        snap.automatic.forEachIndexed { i, a -> row("automatic-$i") { AutomaticCard(a) } }
        row("h-log") { SectionLabel(stringResource(R.string.evolutionscreen_decision_log)) }
        if (snap.history.isEmpty()) {
            row("history-none") { Text(stringResource(R.string.evolutionscreen_none), style = CType.footnote, color = c.secondary) }
        }
        snap.history.forEachIndexed { i, h -> row("history-$i") { HistoryCard(s, snap, h) } }
    }
}

/** (5) Fleet (0.14): every profile of this Hermes at once — versions, modes, the gateway, the drift —
 * and the Auto-for-every-profile switch. Read when the tab opens, like the panel; the switch posts one
 * fleet_auto decision behind a confirm, then reads the view again. */
@Composable
private fun FleetList(s: EvolutionState, snap: EvoSnapshot, bottomInset: Dp) {
    val c = C.colors
    // null = no dialog; otherwise the Auto state the owner confirmed.
    var confirmAuto by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { s.loadFleet() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row("fleet-hint") { Hint(stringResource(R.string.evolutionscreen_fleet_hint)) }
        when {
            s.fleetMissing -> row("fleet-missing") {
                EmptyState(AF.Server, stringResource(R.string.evolutionscreen_fleet_missing), Modifier.fillMaxWidth())
            }
            s.fleetError != null -> row("fleet-error") { ErrorState(s.fleetError!!) { s.loadFleet() } }
            s.fleetLoading && s.fleet == null -> row("fleet-loading") { Skeleton() }
            else -> {
                val fleet = s.fleet
                if (fleet != null) {
                    row("fleet-auto") {
                        Column(
                            Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.evolutionscreen_fleet_auto_title), style = CType.subheadline.semibold(), color = c.text)
                            if (snap.canDecide) {
                                TextButton(
                                    onClick = { confirmAuto = !fleet.autoOn },
                                    enabled = !s.working,
                                ) {
                                    Text(
                                        stringResource(if (fleet.autoOn) R.string.evolutionscreen_fleet_turn_off else R.string.evolutionscreen_fleet_turn_on),
                                        color = c.accent,
                                    )
                                }
                            } else {
                                Text(stringResource(R.string.evolutionscreen_fleet_readonly), style = CType.footnote, color = c.secondary)
                            }
                        }
                    }
                    // The plugin's own markdown, each under what it says: the Auto state and limits,
                    // then the whole fleet — profiles, gateway, drift, warnings.
                    fleet.autoMd?.takeIf { it.isNotBlank() }?.let { md ->
                        row("fleet-auto-md") { SelectionContainer { AfMarkdown(md, 0.9f) } }
                    }
                    fleet.fleetMd?.takeIf { it.isNotBlank() }?.let { md ->
                        row("fleet-md") { SelectionContainer { AfMarkdown(md, 0.9f) } }
                    }
                }
            }
        }
    }
    confirmAuto?.let { wanted ->
        AlertDialog(
            onDismissRequest = { confirmAuto = null },
            title = { Text(stringResource(R.string.evolutionscreen_fleet_auto_title)) },
            text = { Text(stringResource(if (wanted) R.string.evolutionscreen_fleet_confirm_on else R.string.evolutionscreen_fleet_confirm_off)) },
            confirmButton = {
                TextButton(onClick = { confirmAuto = null; s.decideFleetAuto(wanted) }) {
                    Text(stringResource(R.string.evolutionscreen_fleet_go), color = c.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAuto = null }) { Text(stringResource(R.string.evolutionscreen_fleet_cancel)) }
            },
        )
    }
}

/** (6) Settings: the plugin's own knobs, editable where the panel allows it. */
@Composable
private fun SettingsList(graph: AppGraph, s: EvolutionState, snap: EvoSnapshot, bottomInset: Dp, form: JsonObject, onEdit: (String, JsonElement) -> Unit) {
    val c = C.colors
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row("settings-hint") { Hint(stringResource(R.string.evolutionscreen_settings_hint)) }
        if (snap.settings == null) {
            row("settings-none") { Text(stringResource(R.string.evolutionscreen_none), style = CType.footnote, color = c.secondary) }
        } else {
            row("settings") { SettingsCard(graph, s, snap, form, onEdit) }
        }
    }
}

/** A tab's or report's letterspaced title over its one-line plain-language explanation. */
@Composable
private fun SectionHead(title: String, hint: String) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Eyebrow(title)
        Text(hint, style = CType.footnote, color = C.colors.secondary)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Eyebrow(text, Modifier.fillMaxWidth().padding(top = 10.dp))
}

/** The one plain-language line a tab or section opens with. */
@Composable
private fun Hint(text: String) {
    Text(text, style = CType.footnote, color = C.colors.secondary, modifier = Modifier.fillMaxWidth())
}

/** The key numbers, each row a tap away from the tab where its decisions live. */
@Composable
private fun StatsCard(snap: EvoSnapshot, onJump: (EvoTab) -> Unit) {
    val lastAuto = snap.automatic.mapNotNull { it.at }.maxOrNull()
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(vertical = 4.dp),
    ) {
        StatRow(stringResource(R.string.evolutionscreen_stat_waiting), snap.pending.size.toString()) { onJump(EvoTab.Waiting) }
        StatRow(stringResource(R.string.evolutionscreen_stat_proposals), snap.proposals.size.toString()) { onJump(EvoTab.Proposals) }
        StatRow(stringResource(R.string.evolutionscreen_stat_auto), lastAuto?.let { dateTime(it) } ?: stringResource(R.string.evolutionscreen_none)) { onJump(EvoTab.History) }
    }
}

@Composable
private fun StatRow(label: String, value: String, onJump: () -> Unit) {
    val c = C.colors
    Row(
        Modifier.fillMaxWidth().pressable(haptic = Haptic.Selection, onClick = onJump).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = CType.subheadline, color = c.text, modifier = Modifier.weight(1f))
        Text(value, style = CType.data, color = c.secondary)
        Icon(AF.Forward, null, tint = c.tertiary, modifier = Modifier.padding(start = 8.dp).size(14.dp))
    }
}

@Composable
private fun PendingCard(s: EvolutionState, snap: EvoSnapshot, p: EvoPending) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("#${p.id}", style = CType.data, color = c.secondary)
        Text(p.lesson, style = CType.subheadline, color = c.text)
        val meta = listOfNotNull(p.tool, p.klass, p.origin, p.status).joinToString(" · ")
        if (meta.isNotEmpty()) Text(meta, style = CType.footnote, color = c.secondary)
        // The panel marks a lesson the agent proposed: it is not bulk, it waits for its own decision.
        if (!p.bulk) Text(stringResource(R.string.evolutionscreen_agent_single), style = CType.footnote, color = c.secondary)
        if (snap.canDecide) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { s.decideLesson(p, "approve") }, enabled = !s.working) {
                    Text(stringResource(R.string.evolutionscreen_approve), color = c.accent)
                }
                TextButton(onClick = { s.decideLesson(p, "reject") }, enabled = !s.working) {
                    Text(stringResource(R.string.evolutionscreen_reject), color = c.secondary)
                }
            }
        }
    }
}

@Composable
private fun ProposalCard(s: EvolutionState, snap: EvoSnapshot, p: EvoProposal) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(p.title ?: "#${p.id}", style = CType.subheadline.semibold(), color = c.text)
        val meta = listOfNotNull(
            p.risk?.let { stringResource(R.string.evolutionscreen_risk, it) },
            categoryLabel(p.category),
            p.subject,
            "#${p.id}",
        ).joinToString(" · ")
        if (meta.isNotEmpty()) Text(meta, style = CType.footnote, color = c.secondary)
        if (p.what != null && p.category != "lesson") {
            Text(stringResource(R.string.evolutionscreen_seen, p.what), style = CType.footnote, color = c.text)
        }
        if (p.lesson != null) {
            Text(p.lesson, style = CType.subheadline, color = c.text)
        } else if (p.textHidden) {
            Text(stringResource(R.string.evolutionscreen_text_hidden), style = CType.footnote, color = c.secondary)
        }
        p.advice?.let { Text(stringResource(R.string.evolutionscreen_whattodo, it), style = CType.footnote, color = c.text) }
        p.does?.let { Text(it, style = CType.footnote, color = c.secondary) }
        p.undo?.let { Text(stringResource(R.string.evolutionscreen_undo_how, it), style = CType.footnote, color = c.secondary) }
        // A command the owner runs themselves: selectable, with Copy, like the panel's CopyCommand.
        if ((p.category == "advice" || p.category == "manual") && p.command != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SelectionContainer(Modifier.weight(1f)) { Text(p.command, style = CType.data, color = c.secondary) }
                CopyButton(p.command)
            }
        }
        // The panel's category branches: changes are applied, advice is dismissed, the rest decided.
        if (snap.canDecide) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (p.category) {
                    "change" -> {
                        TextButton(onClick = { s.applyProposal(p) }, enabled = !s.working) {
                            Text(stringResource(R.string.evolutionscreen_apply_now), color = c.accent)
                        }
                        TextButton(onClick = { s.decideProposal(p, "reject") }, enabled = !s.working) {
                            Text(stringResource(R.string.evolutionscreen_reject), color = c.secondary)
                        }
                    }
                    "advice" -> {
                        TextButton(onClick = { s.dismissProposal(p) }, enabled = !s.working) {
                            Text(stringResource(R.string.evolutionscreen_dismiss), color = c.secondary)
                        }
                    }
                    else -> {
                        TextButton(onClick = { s.decideProposal(p, "approve") }, enabled = !s.working) {
                            Text(stringResource(R.string.evolutionscreen_approve), color = c.accent)
                        }
                        TextButton(onClick = { s.decideProposal(p, "reject") }, enabled = !s.working) {
                            Text(stringResource(R.string.evolutionscreen_reject), color = c.secondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutomaticCard(a: EvoAutoAction) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val what = listOfNotNull(a.kind, a.action, a.target).joinToString(" · ")
        if (what.isNotEmpty()) Text(what, style = CType.subheadline, color = c.text)
        a.at?.let { Text(dateTime(it), style = CType.caption, color = c.secondary) }
    }
}

@Composable
private fun HistoryCard(s: EvolutionState, snap: EvoSnapshot, h: EvoHistoryRow) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val what = listOfNotNull(h.kind, h.action).joinToString(" · ")
        if (what.isNotEmpty()) Text(what, style = CType.subheadline, color = c.text)
        h.at?.let { Text(dateTime(it), style = CType.caption, color = c.secondary) }
        // The panel: a taken-back decision is marked; otherwise Undo shows while the plugin honours it.
        when {
            h.undone -> Text(stringResource(R.string.evolutionscreen_undone), style = CType.footnote, color = c.secondary)
            snap.canDecide && h.undoable -> TextButton(onClick = { s.undoDecision(h) }, enabled = !s.working) {
                Text(stringResource(R.string.evolutionscreen_undo), color = c.accent)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SettingsCard(graph: AppGraph, s: EvolutionState, snap: EvoSnapshot, form: JsonObject, onEdit: (String, JsonElement) -> Unit) {
    val settings = snap.settings ?: return
    val c = C.colors
    val enabled = snap.canDecide && !s.working
    val wrong = NUMBER_RANGES.keys.filter { it in form && numberValue(it, form[it]) == null }
    val diff = settingsDiff(form, settings.values)
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        settings.problems.forEach { problem ->
            Text(stringResource(R.string.evolutionscreen_settings_problem, problem), style = CType.caption, color = c.attention)
        }
        if (settings.reload.isNotEmpty()) {
            val labels = settings.reload.map { settingLabel(it) }
            Text(stringResource(R.string.evolutionscreen_reload_pending, labels.joinToString(", ")), style = CType.caption, color = c.attention)
        }
        settings.values.forEach { (key, serverValue) ->
            SettingField(key, serverValue, form[key] ?: serverValue, settings, enabled, onEdit)
        }
        // The panel hides Save entirely without a login; with one, it waits for a real change.
        if (snap.canDecide) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = {
                        if (wrong.isNotEmpty()) graph.notify(tr(R.string.evolutionscreen_fix_numbers))
                        else if (diff.isNotEmpty()) {
                            s.decide(buildJsonObject {
                                put("kind", "settings")
                                put("values", JsonObject(diff))
                            }) { graph.notify(tr(R.string.evolutionscreen_done_settings)) }
                        }
                    },
                    enabled = enabled && wrong.isEmpty() && diff.isNotEmpty(),
                ) {
                    Text(stringResource(if (s.working) R.string.evolutionscreen_saving else R.string.evolutionscreen_save))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SettingField(key: String, serverValue: JsonElement, value: JsonElement, settings: EvoSettings, enabled: Boolean, onEdit: (String, JsonElement) -> Unit) {
    val c = C.colors
    val prim = serverValue as? JsonPrimitive
    val isBool = prim != null && !prim.isString && (prim.content == "true" || prim.content == "false")
    val isNumber = prim != null && !prim.isString && !isBool && prim.content.toDoubleOrNull() != null
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(settingLabel(key), style = CType.subheadline, color = c.text, modifier = Modifier.weight(1f))
            if (key in (settings.recommended ?: JsonObject(emptyMap()))) {
                Text(stringResource(R.string.evolutionscreen_recommended), style = CType.caption, color = c.attention)
            }
            if (isBool) {
                Switch(
                    (value as? JsonPrimitive)?.content == "true",
                    onCheckedChange = { onEdit(key, JsonPrimitive(it)) },
                    enabled = enabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = c.accent),
                )
            }
        }
        if (key in settings.reloadKeys) {
            Text(stringResource(R.string.evolutionscreen_reload_note), style = CType.caption, color = c.secondary)
        }
        when {
            isBool -> Unit
            serverValue is JsonArray -> ListField(key, serverValue, value, enabled, onEdit)
            prim != null && prim.isString -> {
                val options = SETTING_CHOICES[key]
                if (options != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        options.forEach { (option, label) ->
                            Pill(stringResource(label), selected = (value as? JsonPrimitive)?.content == option, onClick = { if (enabled) onEdit(key, JsonPrimitive(option)) })
                        }
                    }
                } else {
                    OutlinedTextField((value as? JsonPrimitive)?.content ?: "", { onEdit(key, JsonPrimitive(it)) }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true)
                }
            }
            isNumber -> {
                OutlinedTextField((value as? JsonPrimitive)?.content ?: "", { onEdit(key, JsonPrimitive(it)) }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (key in NUMBER_RANGES && numberValue(key, value) == null) {
                    val range = NUMBER_RANGES.getValue(key)
                    Text(
                        if (range.size > 2) stringResource(R.string.evolutionscreen_range_autopilot)
                        else stringResource(R.string.evolutionscreen_range, range[0], range[1]),
                        style = CType.caption, color = c.red,
                    )
                }
            }
            else -> Text((value as? JsonPrimitive)?.content ?: value.toString(), style = CType.footnote, color = c.secondary)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListField(key: String, serverValue: JsonArray, value: JsonElement, enabled: Boolean, onEdit: (String, JsonElement) -> Unit) {
    var adding by remember(key) { mutableStateOf("") }
    val items = value as? JsonArray ?: serverValue
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The panel's toggleList: an item present is one tap from gone; an absent one comes from the field.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEachIndexed { i, item ->
                Pill((item as? JsonPrimitive)?.content ?: item.toString(), selected = true, onClick = {
                    if (enabled) {
                        val next = items.toMutableList().apply { removeAt(i) }
                        onEdit(key, buildJsonArray { next.forEach { add(it) } })
                    }
                })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(adding, { adding = it }, Modifier.weight(1f), enabled = enabled, singleLine = true, placeholder = { Text(stringResource(R.string.evolutionscreen_add_value)) })
            TextButton(
                onClick = {
                    val entry = adding.trim()
                    if (enabled && entry.isNotEmpty() && items.none { (it as? JsonPrimitive)?.content == entry }) {
                        onEdit(key, buildJsonArray { items.forEach { add(it) }; add(JsonPrimitive(entry)) })
                        adding = ""
                    }
                },
                enabled = enabled && adding.isNotBlank(),
            ) { Text(stringResource(R.string.evolutionscreen_add)) }
        }
    }
}

/** Copy, then a "Copied" for a moment — the panel's CopyCommand, in the app's idiom. */
@Composable
private fun CopyButton(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1400); copied = false } }
    TextButton(onClick = { clipboard.setText(AnnotatedString(text)); copied = true }) {
        Text(stringResource(if (copied) R.string.evolutionscreen_copied else R.string.evolutionscreen_copy))
    }
}

@Composable
private fun categoryLabel(category: String): String = when (category) {
    "change" -> stringResource(R.string.evolutionscreen_category_change)
    "lesson" -> stringResource(R.string.evolutionscreen_category_lesson)
    "manual" -> stringResource(R.string.evolutionscreen_category_manual)
    "advice" -> stringResource(R.string.evolutionscreen_category_advice)
    else -> category
}

@Composable
private fun settingLabel(key: String): String = when (key) {
    "lessons" -> stringResource(R.string.evolutionscreen_set_lessons)
    "mode" -> stringResource(R.string.evolutionscreen_set_mode)
    "reflector" -> stringResource(R.string.evolutionscreen_set_reflector)
    "reflector_daily_limit" -> stringResource(R.string.evolutionscreen_set_reflector_limit)
    "autopilot_minutes" -> stringResource(R.string.evolutionscreen_set_autopilot)
    "language" -> stringResource(R.string.evolutionscreen_set_language)
    "feedback_signals" -> stringResource(R.string.evolutionscreen_set_feedback)
    "slow_turn_seconds" -> stringResource(R.string.evolutionscreen_set_slow_turn)
    "agent_tools" -> stringResource(R.string.evolutionscreen_set_agent_tools)
    "tool_hints" -> stringResource(R.string.evolutionscreen_set_tool_hints)
    "runtime_guard" -> stringResource(R.string.evolutionscreen_set_runtime_guard)
    "fleet_managed" -> stringResource(R.string.evolutionscreen_set_fleet)
    "owner_sender_ids" -> stringResource(R.string.evolutionscreen_set_senders)
    "owner_platforms" -> stringResource(R.string.evolutionscreen_set_platforms)
    else -> key
}

/** The panel's proposal order: changes, lessons, manual, advice — anything else sorts first. */
private val PROPOSAL_ORDER = listOf("change", "lesson", "manual", "advice")

// The panel's NUMBERS: the range each numeric setting accepts; a third element is the value 0 may
// take outside the range (the learning pass: 0 = only by hand).
private val NUMBER_RANGES = mapOf(
    "reflector_daily_limit" to intArrayOf(1, 50),
    "autopilot_minutes" to intArrayOf(15, 1440, 0),
    "slow_turn_seconds" to intArrayOf(5, 3600),
)

// The panel's selects: the settings whose value is one of a fixed few.
private val SETTING_CHOICES = mapOf(
    "lessons" to listOf(
        "auto" to R.string.evolutionscreen_opt_automatic,
        "suggest" to R.string.evolutionscreen_opt_suggest,
        "off" to R.string.evolutionscreen_opt_off,
    ),
    "mode" to listOf(
        "auto" to R.string.evolutionscreen_opt_auto,
        "assist" to R.string.evolutionscreen_opt_assist,
        "manual" to R.string.evolutionscreen_opt_manual,
    ),
    "language" to listOf(
        "auto" to R.string.evolutionscreen_opt_automatic,
        "en" to R.string.evolutionscreen_opt_en,
        "pt" to R.string.evolutionscreen_opt_pt,
    ),
)

/** The panel's numberValue(): the whole number the field holds, or null when it holds none in range. */
private fun numberValue(key: String, value: JsonElement?): Int? {
    val range = NUMBER_RANGES[key] ?: return null
    val prim = value as? JsonPrimitive ?: return null
    val text = if (prim.isString) prim.content.trim() else prim.content
    if (text.isEmpty() || !text.all { it.isDigit() }) return null
    val n = text.toIntOrNull() ?: return null
    if (range.size > 2 && n == range[2]) return n
    return if (n in range[0]..range[1]) n else null
}

/** The panel's clean() + changed(): the form with valid numbers as numbers, then only the keys whose
 * value differs from what the server reported — the diff Save sends, and nothing else. */
private fun settingsDiff(form: JsonObject, current: JsonObject): Map<String, JsonElement> {
    val cleaned = form.toMutableMap()
    NUMBER_RANGES.keys.forEach { key ->
        if (key in cleaned) numberValue(key, cleaned[key])?.let { cleaned[key] = JsonPrimitive(it) }
    }
    val diff = mutableMapOf<String, JsonElement>()
    cleaned.forEach { (key, wanted) ->
        if (wanted.toString() != current[key]?.toString()) diff[key] = wanted
    }
    return diff
}

private fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))