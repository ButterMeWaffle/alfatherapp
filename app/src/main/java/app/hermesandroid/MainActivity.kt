package app.hermesandroid

import app.hermesandroid.ui.components.NoticeBar
import androidx.compose.foundation.layout.imePadding
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import app.hermesandroid.ui.shell.PredictiveBackLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import app.hermesandroid.chat.ChatScreen
import app.hermesandroid.login.LoginScreen
import app.hermesandroid.sessions.ArtifactsPage
import app.hermesandroid.sessions.ProjectsScreen
import app.hermesandroid.sessions.Sidebar
import app.hermesandroid.ui.theme.frosted
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import app.hermesandroid.settings.SettingsScreen
import app.hermesandroid.ui.components.AppIconArt
import app.hermesandroid.ui.components.Eyebrow
import app.hermesandroid.ui.components.SettingsButton
import app.hermesandroid.ui.components.Wordmark
import app.hermesandroid.ui.theme.Backdrop
import app.hermesandroid.ui.theme.C
import app.hermesandroid.ui.theme.AfTheme
import app.hermesandroid.ui.theme.LocalHaze
import androidx.compose.runtime.CompositionLocalProvider
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import app.hermesandroid.ui.theme.Motion
import app.hermesandroid.ui.icons.AF
import app.hermesandroid.launcher.AssistantRequest
import app.hermesandroid.launcher.AssistantIntentResult
import app.hermesandroid.launcher.parseAssistantIntent
import app.hermesandroid.launcher.acceptAssistantIntent
import app.hermesandroid.launcher.confirmAssistantVoiceRequest
import app.hermesandroid.launcher.requestAssistantVoiceConfirmation
internal fun shouldLockAfterBackground(biometricLock: Boolean, stoppedAt: Long, now: Long): Boolean =
    biometricLock && stoppedAt > 0 && now - stoppedAt > 5 * 60_000

// FragmentActivity: BiometricPrompt needs one.
class MainActivity : FragmentActivity() {
    private var stoppedAt = 0L
    private var assistantForCar by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        assistantForCar = savedInstanceState?.getBoolean("assistant_for_car") == true
        if (savedInstanceState == null) handleLink(intent)
        val graph = graph
        setContent {
            AfTheme {
                LaunchedEffect(graph.signedIn, graph.locked, graph.pendingAssistantRequest, graph.carAssistantLauncher) {
                    val pending = graph.pendingAssistantRequest ?: return@LaunchedEffect
                    if (!graph.signedIn || graph.locked || graph.carAssistantLauncher != null) return@LaunchedEffect
                    graph.pendingAssistantRequest = null
                    if (pending.dashboard != null && pending.dashboard != graph.activeDashboard) {
                        graph.notify(getString(R.string.assistant_dashboard_changed))
                        return@LaunchedEffect
                    }
                    if (graph.liveCall.active && (pending.request == AssistantRequest.Conversation || graph.profile != "default")) {
                        graph.notify(getString(R.string.assistant_voice_busy))
                        return@LaunchedEffect
                    }
                    graph.switchProfile("default")
                    graph.bots.closeRoom()
                    when (val request = pending.request) {
                        AssistantRequest.NewChat -> { graph.showCall = false; graph.chat.openNew() }
                        AssistantRequest.Conversation -> {
                            requestAssistantVoiceConfirmation(graph, graph.activeDashboard)
                        }
                        is AssistantRequest.Task -> {
                            graph.showCall = false
                            graph.chat.openNew()
                            graph.chat.draft = request.text
                            graph.chat.literalDraft = true
                            graph.notify(getString(R.string.assistant_review_task))
                        }
                    }
                }
                if (assistantForCar && graph.carAssistantLauncher != null && graph.signedIn && !graph.locked) {
                    LaunchedEffect(Unit) { finish() }
                } else if (graph.locked && graph.store.biometricLock) LockScreen(::authenticate) else Root(graph)
                graph.pendingAssistantVoiceConfirmation?.let {
                    AlertDialog(
                        onDismissRequest = { graph.pendingAssistantVoiceConfirmation = null },
                        title = { Text(stringResource(R.string.assistant_confirm_voice_title)) },
                        text = { Text(stringResource(R.string.assistant_confirm_voice_message)) },
                        confirmButton = {
                            TextButton(onClick = {
                                graph.pendingAssistantVoiceDashboard = confirmAssistantVoiceRequest(graph) ?: return@TextButton
                                talk()
                            }) { Text(stringResource(R.string.assistant_confirm_voice_action)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { graph.pendingAssistantVoiceConfirmation = null }) {
                                Text(stringResource(R.string.assistant_confirm_voice_cancel))
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("assistant_for_car", assistantForCar)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = SystemClock.elapsedRealtime()
        app.hermesandroid.push.AppVisibility.foreground = false
        app.hermesandroid.push.Progress.appHidden(this, graph.store)
        graph.wake.hidden()
    }

    override fun onStart() {
        super.onStart()
        app.hermesandroid.push.AppVisibility.foreground = true
        app.hermesandroid.push.Progress.appShown(this, graph.store)
        graph.wake.shown()
        graph.phone.sync("foreground")
        graph.location.onAppOpen()
        graph.health.sync("foreground")
        // Lock again after five minutes away.
        if (shouldLockAfterBackground(graph.store.biometricLock, stoppedAt, SystemClock.elapsedRealtime())) graph.locked = true
    }

    private fun authenticate() {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = graph.unlock()
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(getString(R.string.mainactivity_unlock_title))
                .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
                .build()
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLink(intent)
    }

    /** allfather:// (or conduit://, hermes://) connect?url=…&username=…&password=…. Only prefills a new dashboard. */
    private val micPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) talk() else {
            graph.pendingAssistantVoiceDashboard = null
            graph.notify(getString(R.string.mainactivity_mic_needed, app.hermesandroid.ui.shell.defaultProfileTitle))
        }
    }

    /** "Talk" from a shortcut, the widget or the tile: a Gemini Live call once the mic is allowed. */
    private fun talk() {
        val dashboard = graph.pendingAssistantVoiceDashboard
        val guard: (() -> Boolean)? = dashboard?.let { {
            graph.signedIn && !graph.locked && graph.activeDashboard == it &&
                graph.profile == "default" && graph.carAssistantLauncher == null
        } }
        if (guard != null && !guard()) {
            graph.pendingAssistantVoiceDashboard = null
            graph.notify(getString(R.string.assistant_dashboard_changed))
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(android.Manifest.permission.RECORD_AUDIO); return
        }
        graph.pendingAssistantVoiceDashboard = null
        graph.talkWhenReady(guard = guard) { graph.notify(it) }
    }

    private fun handleLink(intent: Intent?) {
        assistantForCar = false
        val assistant = parseAssistantIntent(intent)
        if (assistant != AssistantIntentResult.Unrelated) {
            intent?.data = null
            acceptAssistantIntent(graph, assistant)
            if (assistant is AssistantIntentResult.Valid) {
                try {
                    graph.carAssistantLauncher?.let { it(); assistantForCar = true }
                } catch (e: Exception) {
                    assistantForCar = false
                    graph.notify(getString(R.string.assistant_car_open_failed))
                }
            }
            return
        }
        when (intent?.getStringExtra(app.hermesandroid.launcher.EXTRA_LAUNCH)) {
            app.hermesandroid.launcher.LAUNCH_NEW_CHAT -> {
                intent.removeExtra(app.hermesandroid.launcher.EXTRA_LAUNCH)
                if (graph.signedIn) graph.chat.openNew()
                return
            }
            app.hermesandroid.launcher.LAUNCH_TALK -> { intent.removeExtra(app.hermesandroid.launcher.EXTRA_LAUNCH); talk(); return }
        }
        if (intent?.getBooleanExtra(app.hermesandroid.sharesheet.EXTRA_SHARED, false) == true) {
            intent.removeExtra(app.hermesandroid.sharesheet.EXTRA_SHARED)
            graph.openShared()
            return
        }
        app.hermesandroid.voice.HermesCalls.decode(intent?.getStringExtra(app.hermesandroid.voice.HermesCalls.EXTRA_CALL))?.let { call ->
            // Answered from the lock screen: show over it and wake the screen.
            setShowWhenLocked(true); setTurnScreenOn(true)
            app.hermesandroid.voice.HermesCalls.dismiss(this)
            intent?.removeExtra(app.hermesandroid.voice.HermesCalls.EXTRA_CALL)
            graph.answerIncoming(call)
            return
        }
        val session = intent?.getStringExtra(app.hermesandroid.push.EXTRA_SESSION)
        val pulse = intent?.getBooleanExtra(app.hermesandroid.push.EXTRA_PULSE, false) == true
        if (session != null || pulse) {
            graph.openFromPush(intent.getStringExtra(app.hermesandroid.push.EXTRA_DASHBOARD), intent.getStringExtra(app.hermesandroid.push.EXTRA_PROFILE), session, intent.getStringExtra(app.hermesandroid.push.EXTRA_TITLE), pulse)
            intent.removeExtra(app.hermesandroid.push.EXTRA_SESSION)
            intent.removeExtra(app.hermesandroid.push.EXTRA_PULSE)
            return
        }
        val uri = intent?.data ?: return
        if (uri.host != "connect") return
        if (graph.signedIn) graph.beginAddDashboard()
        graph.login.prefill(uri.toString())
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    val c = C.colors
    LaunchedEffect(Unit) { onUnlock() }
    Box(Modifier.fillMaxSize()) {
        Backdrop(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
            AppIconArt(96.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Eyebrow(stringResource(R.string.mainactivity_locked))
                Wordmark(stringResource(R.string.app_name))
            }
            SettingsButton(stringResource(R.string.mainactivity_unlock), AF.Fingerprint, prominent = true, onClick = onUnlock)
        }
    }
}

/**
 * RootView → LoginView or the home: the chat (Claude's structure), the sidebar on the left with the chats and every
 * other section, and those sections as pages over the chat.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Root(graph: AppGraph) {
    if (!graph.signedIn) {
        LoginScreen(graph)
        return
    }
    val chat = graph.chat
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    // Home always holds a chat: a fresh one when none is open (first start, after a profile switch).
    LaunchedEffect(chat.isOpen) { if (!chat.isOpen) chat.openNew() }
    // Whatever covers the chat (a page, the sidebar, a bot room, a call) takes the composer's keyboard with it.
    val focus = LocalFocusManager.current
    // targetValue: the keyboard goes as the sidebar starts opening, not after (isOpen flips only once it has settled).
    var composer by remember { mutableStateOf(0.dp) }
    val covered = graph.page != null || drawer.targetValue == DrawerValue.Open || graph.bots.room != null || graph.showCall
    LaunchedEffect(chat.opened) { drawer.close() }
    LaunchedEffect(covered) { if (covered) focus.clearFocus() }
    // Back with the keyboard up closes the keyboard first. Android hands back to the newest handler, and the chat's
    // or a page's (registered after the keyboard's) used to win: the chat reset or the page closed under the keyboard.
    if (WindowInsets.isImeVisible) BackHandler { focus.clearFocus() }
    // What the sidebar's frosted glass blurs: the chat, or a page just picked in the sidebar as it closes over it.
    val haze = rememberHazeState()
    // The notice sits over everything, the sidebar included (an archive there shows its Undo above the scrim). An open
    // sheet is a window of its own above all this: while one is, the sheet draws the notice.
    CompositionLocalProvider(app.hermesandroid.ui.components.LocalNotices provides graph.notices) {
    Box(Modifier.fillMaxSize()) {
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = graph.page == null || drawer.isOpen,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        drawerContent = {
            val sheet = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)
            // With its state the sheet handles back itself, predictive gesture included.
            ModalDrawerSheet(
                drawerState = drawer,
                drawerContainerColor = Color.Transparent,
                drawerShape = sheet,
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0),
            ) {
                CompositionLocalProvider(LocalHaze provides haze) {
                    Box(Modifier.fillMaxSize().frosted(sheet)) {
                        // A frame first: the picked chat or page composes while nothing moves, then the sidebar closes over it.
                        Sidebar(graph) { scope.launch { withFrameNanos {}; drawer.close() } }
                    }
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize().hazeSource(haze)) {
            // Covered, the chat stays composed (pages slide over it) but leaves the accessibility tree: TalkBack
            // otherwise reached its menu, "Nuevo chat" and "Más" under every page.
            Box(if (covered) Modifier.clearAndSetSemantics {} else Modifier) {
                var profilesSheet by remember { mutableStateOf(false) }
                if (profilesSheet) app.hermesandroid.settings.ProfilesSheet(graph) { profilesSheet = false }
                ChatScreen(graph, onMenu = { scope.launch { drawer.open() } }, onComposer = { composer = it }, onProfiles = { profilesSheet = true })
            }
            // Keep the last page on screen while it slides away.
            var shown by remember { mutableStateOf(graph.page) }
            if (graph.page != null) shown = graph.page
            AnimatedVisibility(
                graph.page != null,
                // Picked in the sidebar it is already there under it (one motion: the sidebar closing); else it slides in.
                enter = if (drawer.isOpen) EnterTransition.None else slideInHorizontally(Motion.page()) { it },
                exit = slideOutHorizontally(Motion.page()) { it },
            ) {
                PredictiveBackLayer(graph.page != null, onBack = { graph.page = null }) {
                    Backdrop(Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                        CompositionLocalProvider(app.hermesandroid.ui.shell.LocalPageScrolled provides remember(shown) { mutableStateOf(false) }) {
                            val back = { graph.page = null }
                            when (shown) {
                                Page.Tasks -> app.hermesandroid.tasks.TasksScreen(graph, bottomInset = 0.dp, onBack = back) { id, title, profile -> chat.open(id, title, profile) }
                                Page.Bots -> app.hermesandroid.bots.BotsScreen(graph, bottomInset = 0.dp, onBack = back)
                                Page.Settings -> SettingsScreen(graph, bottomInset = 0.dp, onBack = back)
                                Page.Projects -> ProjectsScreen(graph, onBack = back)
                                Page.Pulse -> app.hermesandroid.settings.PulseScreen(graph, onBack = back) { id -> chat.open(id, "Pulse") }
                                Page.Artifacts -> ArtifactsPage(graph, 0.dp, onBack = back) { id, title -> chat.open(id, title) }
                                null -> {}
                            }
                        }
                    }
                }
            }
            var shownRoom by remember { mutableStateOf(graph.bots.room) }
            graph.bots.room?.let { shownRoom = it }
            AnimatedVisibility(
                graph.bots.room != null,
                enter = slideInHorizontally(Motion.page()) { it },
                exit = slideOutHorizontally(Motion.page()) { it },
            ) {
                PredictiveBackLayer(graph.bots.room != null, onBack = graph.bots::closeRoom) { shownRoom?.let { app.hermesandroid.bots.RoomScreen(graph, it) } }
            }
            AnimatedVisibility(
                graph.showCall,
                enter = slideInHorizontally(Motion.page()) { it },
                exit = slideOutHorizontally(Motion.page()) { it },
                modifier = Modifier.zIndex(2f),
            ) {
                val hide = { graph.showCall = false }
                PredictiveBackLayer(graph.showCall, onBack = hide) { app.hermesandroid.voice.LiveCallScreen(graph, hide) }
            }
        }
    }
    // Over the chat it sits just above the composer (whatever it holds); over a page or the sidebar, at the foot.
    NoticeBar(
        graph.notices.current.takeIf { graph.notices.sheets == 0 }, graph.notices::undo, graph.notices::settle,
        Modifier.align(Alignment.BottomCenter).zIndex(3f).navigationBarsPadding().imePadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp + if (covered) 0.dp else composer),
    )
    }
    }
}
