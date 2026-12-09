package app.hermesandroid.plugins

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import app.hermesandroid.AppGraph
import app.hermesandroid.R
import app.hermesandroid.net.HttpError
import app.hermesandroid.ui.icons.AF
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * One plugin view the Plugins page can open: its id, its row's icon, title and one-line description,
 * and [probePath] — a light GET the host answers 404 when the plugin is not turned on. The page
 * probes every entry when it opens and a row whose probe 404s hides: a registry that only grows is
 * soon a list of dead entries on hosts that do not run those plugins.
 */
data class PluginView(val id: String, val icon: ImageVector, val titleRes: Int, val descRes: Int, val probePath: String)

/** What one probe learned about one registry entry. */
private enum class ProbeResult { PRESENT, ABSENT, UNKNOWN }

/** Which plugin view is open over the list; null is the list itself. */
class PluginsState(private val graph: AppGraph) {
    /** null = the plugin list; "wiki"/"evolution" = that view is open over it. */
    var open by mutableStateOf<String?>(null)

    /** Ids whose probe answered 404. Merged, never replaced: a row stays hidden until a probe says
     *  PRESENT, so a flaky network mid-session never resurrects a dead entry. */
    private val hiddenIds = mutableStateOf(emptySet<String>())

    /** The registry minus what the host said it does not have — what the list renders. */
    val visible: List<PluginView> get() = VIEWS.filter { it.id !in hiddenIds.value }

    /**
     * Probe every registry entry in parallel, once per visit to the list. Only an explicit 404
     * hides a row: a timeout, a 5xx or no network answers UNKNOWN and leaves the row alone — the
     * views carry their own error states, and a busy host must not make a plugin vanish. A plugin
     * turned on since the last probe answers PRESENT and its row comes back: no app restart.
     */
    fun probeAll() {
        graph.scope.launch {
            val client = graph.client
            val results = coroutineScope {
                VIEWS.map { view ->
                    async {
                        val result = try {
                            client.rest("GET", client.withProfile(view.probePath), timeoutSec = PROBE_TIMEOUT_SEC)
                            ProbeResult.PRESENT
                        } catch (e: HttpError) {
                            if (e.code == 404) ProbeResult.ABSENT else ProbeResult.UNKNOWN
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ProbeResult.UNKNOWN
                        }
                        view.id to result
                    }
                }.awaitAll()
            }
            val present = results.filter { it.second == ProbeResult.PRESENT }.map { it.first }
            val absent = results.filter { it.second == ProbeResult.ABSENT }.map { it.first }
            hiddenIds.value = (hiddenIds.value - present) + absent
        }
    }

    companion object {
        /** A probe only needs a yes/no on "is the plugin loaded": a cold host index can outlast it
         *  and the row simply stays (fail-open) until the next probe answers. */
        private const val PROBE_TIMEOUT_SEC = 10L

        /** The page's registry. A new plugin view is one entry here plus one branch in PluginsScreen. */
        val VIEWS = listOf(
            PluginView("wiki", AF.Brain, R.string.wiki_title, R.string.plugins_wiki_desc, "/api/plugins/memory-wiki/subjects?limit=1"),
            PluginView("evolution", AF.Sparkles, R.string.evolution_title, R.string.plugins_evolution_desc, "/api/plugins/hermes-atlas-evolution/snapshot?days=1"),
        )
    }
}
