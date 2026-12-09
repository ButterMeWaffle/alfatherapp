package app.hermesandroid.evolution

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.chat.AfMarkdown
import app.hermesandroid.ui.components.EmptyState
import app.hermesandroid.ui.components.ErrorState
import app.hermesandroid.ui.components.Refreshable
import app.hermesandroid.ui.components.ScreenHeader
import app.hermesandroid.ui.components.Skeleton
import app.hermesandroid.ui.icons.AF
import app.hermesandroid.ui.shell.PageBar
import app.hermesandroid.ui.shell.profileTitle
import app.hermesandroid.ui.theme.C
import app.hermesandroid.ui.theme.CType
import app.hermesandroid.ui.theme.Radii
import app.hermesandroid.ui.theme.row
import app.hermesandroid.ui.theme.semibold
import app.hermesandroid.ui.theme.settingsCard
import java.text.DateFormat
import java.util.Date

/**
 * The Evolution panel over the chat: what the plugin learned, what waits for a decision and what
 * ran on its own. Read-only — the plugin's decide/approve/reject routes exist upstream and are
 * deliberately never called from here.
 */
@Composable
fun EvolutionScreen(graph: AppGraph, bottomInset: Dp, onBack: () -> Unit) {
    val s = graph.evolution
    LaunchedEffect(Unit) { s.load() }
    Column(Modifier.fillMaxSize()) {
        PageBar(onBack)
        if (s.missing) {
            EmptyState(AF.Sparkles, stringResource(R.string.evolutionscreen_no_plugin), Modifier.fillMaxWidth())
        } else {
            val snap = s.snapshot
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
            Refreshable({ s.load().join() }) {
                EvolutionList(s, snap, bottomInset)
            }
        }
    }
}

@Composable
private fun EvolutionList(s: EvolutionState, snap: EvoSnapshot?, bottomInset: Dp) {
    val c = C.colors
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        s.error?.let { err -> row("error") { ErrorState(err) { s.load() } } }
        if (snap == null) {
            if (s.loading) row("loading") { Skeleton() }
        } else {
            // (1) Waiting: lessons that want a decision, newest first as the plugin sent them.
            row("h-waiting") { SectionLabel(stringResource(R.string.evolutionscreen_waiting)) }
            if (snap.pending.isEmpty()) {
                row("waiting-none") { Text(stringResource(R.string.evolutionscreen_no_pending), style = CType.footnote, color = c.secondary) }
            }
            snap.pending.forEachIndexed { i, p -> row("pending-$i") { PendingCard(p) } }

            // (2) Automatic: what ran without anyone asking.
            row("h-automatic") { SectionLabel(stringResource(R.string.evolutionscreen_automatic)) }
            if (snap.automatic.isEmpty()) {
                row("automatic-none") { Text(stringResource(R.string.evolutionscreen_none), style = CType.footnote, color = c.secondary) }
            }
            snap.automatic.forEachIndexed { i, a -> row("automatic-$i") { AutomaticCard(a) } }

            // (3) History: the decision log.
            row("h-history") { SectionLabel(stringResource(R.string.evolutionscreen_history)) }
            if (snap.history.isEmpty()) {
                row("history-none") { Text(stringResource(R.string.evolutionscreen_none), style = CType.footnote, color = c.secondary) }
            }
            snap.history.forEachIndexed { i, h -> row("history-$i") { HistoryCard(h) } }

            // (4) Report and the two side reports: the plugin's own markdown, rendered and selectable.
            snap.reportMd?.takeIf { it.isNotBlank() }?.let { md ->
                row("h-report") { SectionLabel(stringResource(R.string.evolutionscreen_report)) }
                row("report") { SelectionContainer { AfMarkdown(md, 0.9f) } }
            }
            snap.statusMd?.takeIf { it.isNotBlank() }?.let { md ->
                row("h-status") { SectionLabel(stringResource(R.string.evolutionscreen_status)) }
                row("status") { SelectionContainer { AfMarkdown(md, 0.9f) } }
            }
            snap.healthMd?.takeIf { it.isNotBlank() }?.let { md ->
                row("h-health") { SectionLabel(stringResource(R.string.evolutionscreen_health)) }
                row("health") { SelectionContainer { AfMarkdown(md, 0.9f) } }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = CType.footnote.semibold(), color = C.colors.secondary, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
}

@Composable
private fun PendingCard(p: EvoPending) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("#${p.id}", style = CType.data, color = c.secondary)
        Text(p.lesson, style = CType.subheadline, color = c.text)
        val meta = listOfNotNull(p.tool, p.klass, p.origin, p.status).joinToString(" · ")
        if (meta.isNotEmpty()) Text(meta, style = CType.footnote, color = c.secondary)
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
private fun HistoryCard(h: EvoHistoryRow) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val what = listOfNotNull(h.kind, h.action).joinToString(" · ")
        if (what.isNotEmpty()) Text(what, style = CType.subheadline, color = c.text)
        h.at?.let { Text(dateTime(it), style = CType.caption, color = c.secondary) }
    }
}

private fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
