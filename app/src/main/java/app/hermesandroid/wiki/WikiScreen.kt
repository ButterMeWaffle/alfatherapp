package app.hermesandroid.wiki

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.tasks.Segmented
import app.hermesandroid.ui.components.AfField
import app.hermesandroid.ui.components.Divider
import app.hermesandroid.ui.components.EmptyState
import app.hermesandroid.ui.components.ErrorState
import app.hermesandroid.ui.components.Refreshable
import app.hermesandroid.ui.components.ScreenHeader
import app.hermesandroid.ui.components.Skeleton
import app.hermesandroid.ui.icons.AF
import app.hermesandroid.ui.shell.PageBar
import app.hermesandroid.ui.theme.C
import app.hermesandroid.ui.theme.CType
import app.hermesandroid.ui.theme.Haptic
import app.hermesandroid.ui.theme.Radii
import app.hermesandroid.ui.theme.medium
import app.hermesandroid.ui.theme.pressable
import app.hermesandroid.ui.theme.row
import app.hermesandroid.ui.theme.rows
import app.hermesandroid.ui.theme.semibold
import app.hermesandroid.ui.theme.settingsCard
import java.text.DateFormat
import java.util.Date

// Memory Wiki page over the chat: Subjects | Days, read-only, with an in-page detail per row.

@Composable
fun WikiScreen(graph: AppGraph, bottomInset: Dp, onBack: () -> Unit) {
    val s = graph.wiki
    // A fresh open starts at the list: a detail left over from a previous visit shouldn't greet the user.
    LaunchedEffect(Unit) { s.closeDetail(); s.load() }
    val detail = s.detail
    val dayDetail = s.dayDetail
    Column(Modifier.fillMaxSize()) {
        PageBar(onBack = { if (detail != null || dayDetail != null) s.closeDetail() else onBack() })
        when {
            s.detailLoading -> Skeleton()
            detail != null -> SubjectDetail(detail, bottomInset)
            dayDetail != null -> DayDetail(dayDetail, bottomInset)
            else -> {
                ScreenHeader(
                    stringResource(R.string.wikiscreen_eyebrow),
                    stringResource(R.string.wiki_title),
                    "%02d".format(if (s.tab == WikiTab.Subjects) s.subjects.size else s.days.size),
                )
                Segmented(
                    listOf(stringResource(R.string.wikiscreen_tab_subjects), stringResource(R.string.wikiscreen_tab_days)),
                    s.tab.ordinal,
                    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                ) { i ->
                    s.tab = WikiTab.entries[i]
                    s.load()
                }
                Refreshable({ s.load().join() }) {
                    if (s.missing) EmptyState(AF.Brain, stringResource(R.string.wikiscreen_no_plugin), Modifier.fillMaxWidth())
                    else WikiList(s, bottomInset)
                }
            }
        }
    }
}

@Composable
private fun WikiList(s: WikiState, bottomInset: Dp) {
    Column(Modifier.fillMaxSize()) {
        if (s.tab == WikiTab.Subjects) {
            Box(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp)) {
                AfField(s.query, { s.search(it) }, null, stringResource(R.string.wikiscreen_search_hint))
            }
        }
        s.error?.let { err -> ErrorState(err) { s.load() } }
        val listEmpty = if (s.tab == WikiTab.Subjects) s.subjects.isEmpty() else s.days.isEmpty()
        if (s.loading && listEmpty) Skeleton()
        when (s.tab) {
            WikiTab.Subjects -> LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 16.dp)) {
                if (!s.loading && listEmpty && s.error == null) row("empty") {
                    EmptyState(AF.Brain, stringResource(if (s.query.isBlank()) R.string.wikiscreen_no_subjects else R.string.wikiscreen_no_match))
                }
                rows(s.subjects, key = { it.slug }) { sub -> SubjectRow(sub) { s.openSubject(sub.slug) } }
            }
            WikiTab.Days -> LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottomInset + 16.dp)) {
                if (!s.loading && listEmpty && s.error == null) row("empty") {
                    EmptyState(AF.Brain, stringResource(R.string.wikiscreen_no_days))
                }
                rows(s.days, key = { it.date }) { day -> DayRow(day) { s.openDay(day.date) } }
            }
        }
    }
}

@Composable
private fun SubjectRow(sub: WikiSubject, onClick: () -> Unit) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().pressable(haptic = Haptic.Light, onClick = onClick).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(sub.name, style = CType.callout.medium(), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.wikiscreen_counts, sub.sessionCount, sub.messageCount), style = CType.footnote, color = c.secondary)
        sub.lastSeen?.let { Text(dayText(it), style = CType.data, color = c.secondary) }
    }
    Divider(inset = 0.dp)
}

@Composable
private fun DayRow(day: WikiDay, onClick: () -> Unit) {
    val c = C.colors
    Column(
        Modifier.fillMaxWidth().pressable(haptic = Haptic.Light, onClick = onClick).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(day.date, style = CType.callout.medium(), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.wikiscreen_counts, day.sessionCount, day.messageCount), style = CType.footnote, color = c.secondary)
        val names = day.subjects.take(3).joinToString(" · ") { it.name }
        if (names.isNotEmpty()) Text(names, style = CType.footnote, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Divider(inset = 0.dp)
}

@Composable
private fun SubjectDetail(sub: WikiSubject, bottomInset: Dp) {
    val c = C.colors
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(sub.name, style = CType.title3.semibold(), color = c.text)
        Text(stringResource(R.string.wikiscreen_counts, sub.sessionCount, sub.messageCount), style = CType.footnote, color = c.secondary)
        if (sub.keywords.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                sub.keywords.forEach { kw ->
                    Box(Modifier.clip(Radii.pill).background(c.raised).padding(horizontal = 10.dp, vertical = 4.dp)) {
                        Text(kw, style = CType.caption, color = c.secondary)
                    }
                }
            }
        }
        if (sub.sessions.isNotEmpty()) {
            Text(stringResource(R.string.wikiscreen_sessions), style = CType.footnote.semibold(), color = c.secondary)
            sub.sessions.forEach { ses ->
                Column(Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(ses.title?.ifBlank { null } ?: ses.source?.ifBlank { null } ?: ses.id, style = CType.subheadline.medium(), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ses.startedAt?.let { Text(dayText(it), style = CType.caption, color = c.secondary) }
                    if (ses.preview.isNotBlank()) Text(ses.preview, style = CType.footnote, color = c.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (sub.snippets.isNotEmpty()) {
            Text(stringResource(R.string.wikiscreen_snippets), style = CType.footnote.semibold(), color = c.secondary)
            sub.snippets.forEach { sn ->
                Column(Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(sn.role, style = CType.caption2.semibold(), color = c.accent)
                        sn.timestamp?.let { Text(shortDateTime(it), style = CType.caption, color = c.secondary) }
                    }
                    Text(sn.text, style = CType.subheadline, color = c.text)
                }
            }
        }
    }
}

@Composable
private fun DayDetail(day: WikiDay, bottomInset: Dp) {
    val c = C.colors
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = bottomInset + 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(day.date, style = CType.title3.semibold(), color = c.text)
        Text(stringResource(R.string.wikiscreen_counts, day.sessionCount, day.messageCount), style = CType.footnote, color = c.secondary)
        if (day.workItems.isNotEmpty()) {
            Text(stringResource(R.string.wikiscreen_work_items), style = CType.footnote.semibold(), color = c.secondary)
            day.workItems.forEach { w ->
                Column(Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (w.kind.isNotBlank()) Text(w.kind, style = CType.caption2.semibold(), color = c.accent)
                    Text(w.text, style = CType.subheadline, color = c.text)
                    w.timestamp?.let { Text(shortDateTime(it), style = CType.caption, color = c.secondary) }
                }
            }
        }
        if (day.subjects.isNotEmpty()) {
            Text(stringResource(R.string.wikiscreen_tab_subjects), style = CType.footnote.semibold(), color = c.secondary)
            day.subjects.forEach { sb ->
                Row(Modifier.fillMaxWidth().settingsCard(Radii.md).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(sb.name, style = CType.subheadline, color = c.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${sb.count}", style = CType.data, color = c.secondary)
                }
            }
        }
    }
}

/** Localized short date for an epoch-ms timestamp (the wiki's floats are converted in WikiState). */
private fun dayText(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))

private fun shortDateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
