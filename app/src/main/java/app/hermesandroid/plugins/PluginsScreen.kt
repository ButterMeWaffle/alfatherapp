package app.hermesandroid.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.ui.components.Divider
import app.hermesandroid.ui.components.EmptyState
import app.hermesandroid.ui.components.IconWell
import app.hermesandroid.ui.components.ScreenHeader
import app.hermesandroid.ui.icons.AF
import app.hermesandroid.ui.shell.PageBar
import app.hermesandroid.ui.theme.C
import app.hermesandroid.ui.theme.CType
import app.hermesandroid.ui.theme.Haptic
import app.hermesandroid.ui.theme.medium
import app.hermesandroid.ui.theme.pressable
import app.hermesandroid.ui.theme.rows

/**
 * The Plugins page: the sidebar's one entry for every host plugin view. [onBack] returns to the
 * chat; a view's own back returns here, to the list.
 */
@Composable
fun PluginsScreen(graph: AppGraph, bottomInset: Dp, onBack: () -> Unit) {
    val s = graph.plugins
    when (s.open) {
        "wiki" -> app.hermesandroid.wiki.WikiScreen(graph, bottomInset, onBack = { s.open = null })
        "evolution" -> app.hermesandroid.evolution.EvolutionScreen(graph, bottomInset, onBack = { s.open = null })
        else -> PluginList(s, bottomInset, onBack)
    }
}

@Composable
private fun PluginList(s: PluginsState, bottomInset: Dp, onBack: () -> Unit) {
    // Ask the host which plugins it actually runs, once per visit: rows whose plugin is not turned
    // on drop out (PluginsState.probeAll), so the page never fills up with dead entries.
    LaunchedEffect(Unit) { s.probeAll() }
    val views = s.visible
    Column(Modifier.fillMaxSize()) {
        PageBar(onBack)
        ScreenHeader(stringResource(R.string.plugins_eyebrow), stringResource(R.string.plugins_title), "%02d".format(views.size))
        if (views.isEmpty()) {
            EmptyState(AF.Extension, stringResource(R.string.plugins_none_title), Modifier.fillMaxWidth(), hint = stringResource(R.string.plugins_none_hint))
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = bottomInset + 16.dp)) {
                rows(views, key = { it.id }) { view -> PluginRow(view) { s.open = view.id } }
            }
        }
    }
}

@Composable
private fun PluginRow(view: PluginView, onClick: () -> Unit) {
    val c = C.colors
    Row(
        Modifier.fillMaxWidth().pressable(haptic = Haptic.Light, onClick = onClick).padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconWell(view.icon, tint = c.secondary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(view.titleRes), style = CType.callout.medium(), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(view.descRes), style = CType.footnote, color = c.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(AF.Forward, null, tint = c.tertiary, modifier = Modifier.size(16.dp))
    }
    Divider(inset = 0.dp)
}
