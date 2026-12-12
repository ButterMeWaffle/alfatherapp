package app.hermesandroid.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.net.bool
import app.hermesandroid.net.obj
import app.hermesandroid.net.str
import app.hermesandroid.tr
import app.hermesandroid.ui.components.ErrorState
import app.hermesandroid.ui.components.ScreenHeader
import app.hermesandroid.ui.components.SettingsButton
import app.hermesandroid.ui.components.Skeleton
import app.hermesandroid.ui.shell.PageBar
import app.hermesandroid.ui.shell.ReportScroll
import app.hermesandroid.ui.shell.ScrollRule
import app.hermesandroid.ui.shell.profileTitle
import app.hermesandroid.ui.theme.C
import app.hermesandroid.ui.theme.CType
import app.hermesandroid.ui.theme.Radii
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A roster row for the picker: the profile name, its display title, and whether it is the orchestrator. */
private data class SoulProfile(val name: String, val title: String, val isDefault: Boolean)

/**
 * Settings > Chat > Personality: edit any profile's SOUL.md. The roster comes over the WebSocket
 * (profiles.list, the default profile first, like BotsState); profiles.describe loads a soul and
 * profiles.configure saves it, reporting applied.soul. Unsaved edits live in [drafts] per profile,
 * so switching in the picker never loses them.
 */
@Composable
fun SoulEditorPage(graph: AppGraph, bottomInset: Dp, onBack: () -> Unit) {
    val c = C.colors
    val scope = rememberCoroutineScope()
    val client = graph.client
    var profiles by remember { mutableStateOf<List<SoulProfile>?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    val souls = remember { mutableStateMapOf<String, String>() }
    val drafts = remember { mutableStateMapOf<String, String>() }
    var loadError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }

    LaunchedEffect(attempt) {
        try {
            // Gateway-wide listing, unscoped so the active profile never shrinks the roster (BotsState.load).
            val r = client.call("profiles.list", null, scoped = false).obj()
            val list = (r?.get("profiles") as? JsonArray).orEmpty().mapNotNull { p ->
                val o = p.obj() ?: return@mapNotNull null
                val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                SoulProfile(
                    name,
                    o.str("display_name")?.takeIf { it.isNotBlank() } ?: profileTitle(name),
                    o.bool("is_default") == true || name == "default",
                )
            }.sortedWith(compareBy({ !it.isDefault }, { it.name }))
            profiles = list
            loadError = null
            // The orchestrator the app talks to is the default pick.
            if (selected == null) selected = list.firstOrNull { it.isDefault }?.name ?: list.firstOrNull()?.name
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            profiles = null
            loadError = tr(R.string.souleditor_roster_failed, e.message.toString())
        }
    }
    LaunchedEffect(selected, attempt) {
        val name = selected ?: return@LaunchedEffect
        if (name in souls) return@LaunchedEffect
        try {
            val r = client.call("profiles.describe", buildJsonObject { put("name", name) }, scoped = false).obj()
            souls[name] = r?.str("soul").orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            souls.remove(name)
            loadError = tr(R.string.souleditor_load_error, e.message.toString())
        }
    }

    fun save() {
        val name = selected ?: return
        val text = drafts[name] ?: souls[name] ?: return
        scope.launch {
            saving = true
            try {
                val applied = client.call("profiles.configure", buildJsonObject { put("name", name); put("soul", text) }, scoped = false)
                    .obj()?.get("applied")?.obj()?.bool("soul") == true
                saving = false
                if (applied) {
                    souls[name] = text
                    drafts.remove(name)
                    graph.notify(tr(R.string.souleditor_saved))
                } else {
                    graph.notify(tr(R.string.souleditor_save_failed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saving = false
                graph.notify("${tr(R.string.souleditor_save_failed)}: ${e.message}")
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        PageBar(onBack)
        ScreenHeader(stringResource(R.string.settingsscreen_eyebrow), stringResource(R.string.souleditor_title), profiles?.size?.let { "%02d".format(it) })
        ScrollRule()
        val scroll = rememberScrollState()
        ReportScroll(scroll)
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomInset + 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val err = loadError
            val list = profiles
            when {
                err != null -> ErrorState(err, inset = 0.dp) { loadError = null; attempt++ }
                list == null -> Skeleton(inset = 0.dp)
                list.isEmpty() -> Help(stringResource(R.string.souleditor_no_profiles))
                else -> {
                    Help(stringResource(R.string.souleditor_help))
                    Picker(stringResource(R.string.souleditor_profile), selected.orEmpty(), list.map { it.name to it.title }) { selected = it }
                    val name = selected
                    val soul = name?.let { souls[it] }
                    if (name != null && soul != null) {
                        val text = drafts[name] ?: soul
                        val soulLabel = stringResource(R.string.souleditor_title)
                        Box(Modifier.fillMaxWidth().heightIn(min = 280.dp).clip(Radii.md).background(c.raised).padding(14.dp)) {
                            if (text.isEmpty()) Text(stringResource(R.string.botsscreen_soul_hint), style = CType.subheadline, color = c.secondary)
                            BasicTextField(
                                text, { drafts[name] = it },
                                textStyle = CType.subheadline.copy(color = c.text), cursorBrush = SolidColor(c.accent),
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = soulLabel },
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SettingsButton(stringResource(if (saving) R.string.configpages_saving else R.string.configpages_save), prominent = true) { if (!saving) save() }
                            if (drafts[name] != null && drafts[name] != soul) Text(stringResource(R.string.souleditor_unsaved), style = CType.caption, color = c.secondary)
                        }
                    } else if (name != null) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}