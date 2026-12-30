package pl.mzych.noxoairlog

import pl.mzych.noxoairlog.data.TileTarget
import pl.mzych.noxoairlog.widget.WidgetStore
import pl.mzych.noxoairlog.widget.refreshWidgetsNow
import android.app.UiModeManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.graphics.Color
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import pl.mzych.noxoairlog.data.AppSettings
import pl.mzych.noxoairlog.data.Demo
import pl.mzych.noxoairlog.data.ReleaseNotes
import pl.mzych.noxoairlog.data.guideSteps
import pl.mzych.noxoairlog.data.showWelcome
import pl.mzych.noxoairlog.data.StepId
import pl.mzych.noxoairlog.data.ThemeMode
import pl.mzych.noxoairlog.ui.theme.NoxoAirLogTheme
import pl.mzych.noxoairlog.data.quickLook
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults

class MainActivity : ComponentActivity() {
    /** Tab asked for by a link (noxoairlog://state from the tank-question push, or a widget); null once shown. */
    private var linkedTab by mutableStateOf<AppTab?>(null)

    private fun readLink(intent: Intent?) {
        if (intent?.data?.scheme != "noxoairlog") return
        AppTab.entries.firstOrNull { it.name.equals(intent.data?.host, ignoreCase = true) }?.let { linkedTab = it }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readLink(intent)
    }

    /** Opening the app, also from a widget, refreshes the widgets too, even if it is closed again at once. */
    override fun onStart() {
        super.onStart()
        tailscaleOnOpen(applicationContext)
        refreshWidgetsNow(applicationContext)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) tailscaleOnClose(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) readLink(intent)   // not again after rotation
        setContent {
            val dark = when (AppSettings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // Status / navigation bar icons must match the app's theme, not the phone's. Again after uiMode changes: the
            // system sets them back then.
            LaunchedEffect(dark, LocalConfiguration.current.uiMode) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            // The system draws the start screen: it has to know the theme chosen here.
            LaunchedEffect(AppSettings.themeMode) {
                getSystemService(UiModeManager::class.java).setApplicationNightMode(when (AppSettings.themeMode) {
                    ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO   // for an app: like the phone
                    ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                    ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                })
            }
            // The widgets follow these settings too.
            LaunchedEffect(AppSettings.themeMode, AppSettings.dynamicColor, AppSettings.collectorSet, AppSettings.demoMode) {
                WidgetStore.redraw(applicationContext)
            }
            NoxoAirLogTheme(darkTheme = dark, dynamicColor = AppSettings.dynamicColor) {
                DysonApp(linkedTab, onLinkOpened = { linkedTab = null })
            }
        }
    }
}

@Composable
fun DysonApp(linkedTab: AppTab? = null, onLinkOpened: () -> Unit = {}) {
    // Which tab is open. "rememberSaveable" keeps it when the screen rotates.
    // The pager is the single source of truth for the open tab (it survives rotation by itself).
    val pager = rememberPagerState(initialPage = AppTab.NOW.ordinal) { AppTab.entries.size }
    val scope = rememberCoroutineScope()
    // Settings is a full page opened from the top-right button, not a tab.
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    // Settings → Notifications → "Manage notifications": a full page over Settings.
    var notificationsOpen by rememberSaveable { mutableStateOf(false) }
    var notificationsBack by remember { mutableStateOf(BackPreview()) }
    val motion = MaterialTheme.motionScheme
    // Now-screen data lives here, so it is kept (and refreshed) while other tabs are open.
    val nowModel = rememberNowModel()
    val controlModel = rememberControlModel()
    ControlHaptics(controlModel)
    // Outdoor data for the Tips tab, also kept across tab switches.
    val tipsModel = rememberTipsModel()
    // A link (the tank-question push) opens its tab over whatever page was open.
    LaunchedEffect(linkedTab) {
        val tab = linkedTab ?: return@LaunchedEffect
        settingsOpen = false
        notificationsOpen = false
        pager.scrollToPage(tab.ordinal)
        nowModel.retry()   // recompute now: the tank question may be newer than the last 10-min recompute
        onLinkOpened()
    }

    // Predictive back: how far the back gesture has gone (0 = not started, 1 = fully dragged)
    // and from which screen edge it started. The page under the finger follows these.
    var settingsBack by remember { mutableStateOf(BackPreview()) }
    var tabBack by remember { mutableStateOf(BackPreview()) }
    // "What's inside" cards, opened from the Welcome Screen or Settings → About.
    var learnMoreOpen by rememberSaveable { mutableStateOf(false) }
    // "About the data", opened from Settings → About.
    var dataGuideOpen by rememberSaveable { mutableStateOf(false) }
    // Demo mode: sample data instead of a collector; Exit goes back to how the app was before.
    val startDemo = {
        Demo.start()
        learnMoreOpen = false
        nowModel.retry()
    }
    val exitDemo = {
        Demo.stop()
        settingsOpen = false
        nowModel.retry()
    }
    // Collector setup guide: over everything, opened from Welcome, "Collector not set up" or Settings.
    var guideOpen by rememberSaveable { mutableStateOf(false) }
    var guideStep by rememberSaveable { mutableIntStateOf(0) }
    // "I already have a collector" (on the Choose step) jumps to the last step; back returns to this step.
    var guideJumpedFrom by rememberSaveable { mutableIntStateOf(-1) }
    // Opened for one skipped step from a Settings reminder: Next or back closes it again.
    var guideSingle by rememberSaveable { mutableStateOf(false) }
    var guideBack by remember { mutableStateOf(BackPreview()) }
    val openGuide = {
        guideJumpedFrom = -1
        guideSingle = false
        guideStep = 0
        guideBack = BackPreview()
        guideOpen = true
    }
    val openGuideStep = { id: StepId ->
        guideJumpedFrom = -1
        guideSingle = true
        guideStep = guideSteps(AppSettings.onboardingDevice).indexOfFirst { it.id == id }.coerceAtLeast(0)
        guideBack = BackPreview()
        guideOpen = true
    }
    // "Update the collector" pop-up: "Later" hides it until the next app start.
    var updateNoticeClosed by rememberSaveable { mutableStateOf(false) }
    // "What's changed" after an app update; empty = nothing to show.
    val context = LocalContext.current
    var whatsChanged by remember { mutableStateOf<List<ReleaseNotes>>(emptyList()) }
    LaunchedEffect(Unit) { whatsChanged = notesAfterUpdate(context) }
    fun guideStepBack() {
        if (guideSingle || guideStep == 0) guideOpen = false
        else if (guideJumpedFrom >= 0 && guideStep == guideSteps(AppSettings.onboardingDevice).lastIndex) {
            guideStep = guideJumpedFrom
            guideJumpedFrom = -1
        } else guideStep--
    }
    // Quick Tiles editor: a full page over the tabs (and over Settings when opened from there).
    var tilesEditorOpen by rememberSaveable { mutableStateOf(false) }
    var tilesBack by remember { mutableStateOf(BackPreview()) }
    val openTilesEditor = {
        tilesBack = BackPreview()
        tilesEditorOpen = true
    }

    // Back on Settings: the page shrinks with the finger, then closes when you let go.
    PredictiveBackHandler(enabled = settingsOpen) { events ->
        try {
            events.collect { settingsBack = BackPreview(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT) }
            settingsOpen = false          // finger released: close (the exit animation starts from the shrunk size)
        } catch (e: CancellationException) {
            settingsBack = BackPreview()  // gesture cancelled: spring back to full size
            throw e
        }
    }
    // Back on the editor: same shrink as Settings; whatever was under it (Settings or the tabs) shows again.
    // Declared after the Settings handler, so it wins while both are enabled.
    PredictiveBackHandler(enabled = tilesEditorOpen) { events ->
        try {
            events.collect { tilesBack = BackPreview(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT) }
            tilesEditorOpen = false
        } catch (e: CancellationException) {
            tilesBack = BackPreview()
            throw e
        }
    }
    // Back on "Manage notifications": back to Settings (declared after Settings, so it wins).
    PredictiveBackHandler(enabled = notificationsOpen) { events ->
        try {
            events.collect { notificationsBack = BackPreview(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT) }
            notificationsOpen = false
        } catch (e: CancellationException) {
            notificationsBack = BackPreview()
            throw e
        }
    }
    // Back on "What's inside": back to Welcome or Settings → About (declared after Settings, so it wins).
    PredictiveBackHandler(enabled = learnMoreOpen && !guideOpen) { events ->
        events.collect { }
        learnMoreOpen = false
    }
    // Back on "About the data": back to Settings → About (declared after Settings, so it wins).
    PredictiveBackHandler(enabled = dataGuideOpen && !guideOpen) { events ->
        events.collect { }
        dataGuideOpen = false
    }
    // Back in the guide: one step back (the page dips with the finger), closing it from the first step.
    PredictiveBackHandler(enabled = guideOpen) { events ->
        try {
            events.collect { guideBack = BackPreview(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT) }
            guideStepBack()
        } finally {
            guideBack = BackPreview()
        }
    }
    // Back on any tab other than Now goes to Now first; on Now it leaves the app (system animation).
    PredictiveBackHandler(enabled = !settingsOpen && !tilesEditorOpen && !guideOpen && pager.targetPage != AppTab.NOW.ordinal) { events ->
        try {
            events.collect { tabBack = BackPreview(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT) }
            scope.launch { pager.slideTo(AppTab.NOW.ordinal, motion.defaultSpatialSpec()) }
        } finally {
            tabBack = BackPreview()
        }
    }

    Box(Modifier.fillMaxSize()) {
        // The tabs stay underneath Settings, so the back gesture can reveal them.
        MainTabs(
            pager = pager,
            onOpenSettings = {
                settingsBack = BackPreview()
                settingsOpen = true
            },
            nowModel = nowModel,
            controlModel = controlModel,
            tipsModel = tipsModel,
            onEditTiles = openTilesEditor,
            onOpenGuide = openGuide,
            onTryDemo = startDemo,
            onExitDemo = exitDemo,
            modifier = Modifier.predictiveBack(tabBack, strength = 0.5f),
        )
        // First run (fresh install): Welcome over the tabs until Skip or a finished setup.
        if (showWelcome(AppSettings.collectorUrl, AppSettings.onboardingSeen || AppSettings.demoMode)) {
            WelcomeScreen(
                onLearnMore = { learnMoreOpen = true },
                onSetUp = openGuide,
                onTryDemo = startDemo,
                onSkip = AppSettings::markOnboardingSeen,
            )
        }
        if (whatsChanged.isNotEmpty() && !AppSettings.demoMode && !guideOpen && !learnMoreOpen &&
            !showWelcome(AppSettings.collectorUrl, AppSettings.onboardingSeen)
        ) {
            WhatsChangedSheet(whatsChanged, onClose = {
                AppSettings.updateWhatsChangedSeen(installedVersion(context))
                whatsChanged = emptyList()
            })
        } else if (nowModel.data?.collectorTooOld == true && AppSettings.collectorSet && !AppSettings.demoMode &&
            !guideOpen && !learnMoreOpen && !updateNoticeClosed
        ) {
            CollectorUpdateDialog(onClose = { updateNoticeClosed = true })
        }
        AnimatedVisibility(
            visible = settingsOpen,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f),
        ) {
            SettingsScreen(
                nowModel = nowModel,
                controlModel = controlModel,
                onBack = { settingsOpen = false },
                onEditQuickTiles = openTilesEditor,
                onManageNotifications = {
                    notificationsBack = BackPreview()
                    notificationsOpen = true
                },
                onOpenGuide = openGuide,
                onOpenGuideStep = openGuideStep,
                onOpenWhatsInside = { learnMoreOpen = true },
                onOpenDataGuide = { dataGuideOpen = true },
                onExitDemo = exitDemo,
                modifier = Modifier.predictiveBack(settingsBack),
            )
        }
        AnimatedVisibility(
            visible = tilesEditorOpen,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f),
        ) {
            QuickTilesEditor(
                inputs = rememberTileInputs(nowModel, tipsModel, controlModel),
                controls = controlModel,
                onBack = { tilesEditorOpen = false },
                modifier = Modifier.predictiveBack(tilesBack),
            )
        }
        AnimatedVisibility(
            visible = notificationsOpen,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f),
        ) {
            NotificationsScreen(controlModel, onBack = { notificationsOpen = false }, modifier = Modifier.predictiveBack(notificationsBack))
        }
        AnimatedVisibility(
            visible = dataGuideOpen,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f),
        ) {
            DataGuideScreen(onClose = { dataGuideOpen = false })
        }
        // "What's inside" (from Welcome or Settings → About), above Settings and the editor, below the guide.
        AnimatedVisibility(
            visible = learnMoreOpen,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f),
        ) {
            LearnMoreScreen(
                onSetUp = {
                    learnMoreOpen = false
                    openGuide()
                },
                collectorSet = AppSettings.collectorUrl.isNotBlank(),
                onTryDemo = if (AppSettings.collectorSet) null else startDemo,
                onClose = { learnMoreOpen = false },
            )
        }
        AnimatedVisibility(
            visible = guideOpen,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f),
        ) {
            GuideScreen(
                step = guideStep,
                onStep = { if (guideSingle) guideOpen = false else guideStep = it },
                onHaveCollector = {
                    guideJumpedFrom = guideStep
                    guideStep = guideSteps(AppSettings.onboardingDevice).lastIndex
                },
                onBack = ::guideStepBack,
                onClose = { guideOpen = false },
                onFinished = {
                    guideOpen = false
                    nowModel.retry()
                },
                modifier = Modifier.predictiveBack(guideBack, strength = 0.5f),
            )
        }
    }
}

/** State of a back gesture in progress. */
private data class BackPreview(val progress: Float = 0f, val fromLeftEdge: Boolean = true)

/**
 * Material 3 predictive-back look for a full-screen page: while the gesture is held the page
 * shrinks (to 90 %), drifts away from the edge the swipe started at, and gets rounded corners.
 * [strength] < 1 gives a subtler version (used for "back to Now").
 */
private fun Modifier.predictiveBack(back: BackPreview, strength: Float = 1f): Modifier =
    graphicsLayer {
        val p = back.progress * strength
        val scale = 1f - 0.1f * p
        scaleX = scale
        scaleY = scale
        val maxShift = size.width / 20f - 8.dp.toPx()
        translationX = (if (back.fromLeftEdge) 1f else -1f) * maxShift * p
        shape = RoundedCornerShape(32.dp * back.progress)
        clip = back.progress > 0f
    }

/** Header + tabs + floating pill bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainTabs(
    pager: PagerState,
    onOpenSettings: () -> Unit,
    nowModel: NowModel,
    controlModel: ControlModel,
    tipsModel: TipsModel,
    onEditTiles: () -> Unit,
    onOpenGuide: () -> Unit,
    onTryDemo: () -> Unit,
    onExitDemo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val scope = rememberCoroutineScope()
    // One page per tab ([pager]); swiping left / right moves between them.
    // Scroll positions live here, so tapping the open tab's pill again can scroll it back to the top.
    val scrolls = AppTab.entries.map { rememberScrollState() }

    // The pill floats over the content (no bar slot with its own background): screens scroll
    // underneath it and end with BottomBarSpacer() so their last card can be scrolled above it.
    Scaffold(
        modifier = modifier.fillMaxSize(),
        // Header: app name (centre), Settings (right) — the same on every tab.
        topBar = {
            CenterAlignedTopAppBar(
                title = { NoxoLogo() },
                actions = {
                    FilledTonalIconButton(onClick = onOpenSettings, modifier = Modifier.padding(end = 8.dp)) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            )
        },
    ) { innerPadding ->
        Column(Modifier.fillMaxSize().padding(top = innerPadding.calculateTopPadding())) {
        if (AppSettings.demoMode) DemoBanner(onExitDemo)
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pager,
                // Keep the neighbouring tabs ready, so a swipe shows them at once.
                beyondViewportPageCount = 1,
                key = { AppTab.entries[it].name },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                // Without a collector address only Outside (public weather / air data) can show anything.
                if (!AppSettings.collectorSet && AppTab.entries[page] != AppTab.OUTSIDE) {
                    CollectorNotSetUp(onOpenGuide = onOpenGuide, onOpenSettings = onOpenSettings, onTryDemo = onTryDemo)
                    return@HorizontalPager
                }
                when (AppTab.entries[page]) {
                    AppTab.NOW -> NowScreen(
                        model = nowModel,
                        controls = controlModel,
                        visible = pager.currentPage == page,
                        tiles = rememberTileInputs(nowModel, tipsModel, controlModel),
                        onEditTiles = onEditTiles,
                        onOpenTile = { target ->
                            when (target) {
                                TileTarget.STATE -> scope.launch { pager.slideTo(AppTab.STATE.ordinal, motion.defaultSpatialSpec()) }
                                TileTarget.OUTSIDE -> scope.launch { pager.slideTo(AppTab.OUTSIDE.ordinal, motion.defaultSpatialSpec()) }
                                TileTarget.REPORTS -> scope.launch { pager.slideTo(AppTab.REPORTS.ordinal, motion.defaultSpatialSpec()) }
                                TileTarget.SETTINGS -> onOpenSettings()
                            }
                        },
                        onOpenSettings = onOpenSettings,
                        scroll = scrolls[page],
                    )
                    AppTab.OUTSIDE -> TipsScreen(tipsModel, nowModel, scroll = scrolls[page])
                    AppTab.STATE -> StateScreen(nowModel, controlModel, visible = pager.currentPage == page, onOpenSettings, scroll = scrolls[page])
                    AppTab.CHARTS -> ChartsScreen(scroll = scrolls[page])
                    AppTab.REPORTS -> ReportsScreen(nowModel, scroll = scrolls[page])
                }
            }
            PillNavBar(
                // Follows the finger: switches as soon as the swipe passes half a page.
                selected = AppTab.entries[pager.currentPage],
                // Outside shows the weather right now (first forecast hour); a cloud until it has loaded.
                iconFor = { tab ->
                    val hour = tipsModel.forecast.firstOrNull()
                    if (tab == AppTab.OUTSIDE && hour?.weatherCode != null) weatherIcon(hour.weatherCode, hour.gustKmh, hour.isDay) else tab.icon
                },
                // State gets a "!" when something stops the purifier working properly (empty tank, used-up filter…).
                alertOn = { tab -> tab == AppTab.STATE && AppSettings.collectorSet && quickLook(nowModel.data, nowModel.maintenance).any { it.hard } },
                onSelect = { tab ->
                    scope.launch {
                        if (tab.ordinal == pager.currentPage) scrolls[tab.ordinal].animateScrollTo(0)
                        else pager.slideTo(tab.ordinal, motion.defaultSpatialSpec())
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
            )
        }
        }
    }
}

/** Slides to [page]; far jumps (e.g. Now → Reports) skip the pages in between and slide only the last step. */
private suspend fun PagerState.slideTo(page: Int, spec: AnimationSpec<Float>) {
    val from = currentPage
    if (abs(page - from) > 1) scrollToPage(if (page > from) page - 1 else page + 1)
    animateScrollToPage(page, animationSpec = spec)
}
