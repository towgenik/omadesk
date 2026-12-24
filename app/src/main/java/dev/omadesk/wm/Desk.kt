package dev.omadesk.wm

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import dev.omadesk.DeskService
import dev.omadesk.Notif
import dev.omadesk.NotifService
import dev.omadesk.Notifs
import dev.omadesk.TouchpadActivity
import dev.omadesk.config.Apps
import dev.omadesk.config.Chord
import dev.omadesk.config.KeyBinding
import dev.omadesk.config.Keymap
import dev.omadesk.config.Prefs
import dev.omadesk.shell.DisplayEntry
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task
import dev.omadesk.termux.ShellKind
import dev.omadesk.ui.AppLauncherContent
import dev.omadesk.ui.C
import dev.omadesk.ui.CallBannerContent
import dev.omadesk.ui.ClipboardPanelContent
import dev.omadesk.ui.DesktopContent
import dev.omadesk.ui.DockContent
import dev.omadesk.ui.DockEdge
import dev.omadesk.ui.FullscreenEdge
import dev.omadesk.ui.FullscreenPill
import dev.omadesk.ui.HelpContent
import dev.omadesk.ui.Icon
import dev.omadesk.ui.MenuContent
import dev.omadesk.ui.NightLightTint
import dev.omadesk.ui.NotifToastContent
import dev.omadesk.ui.Osd
import dev.omadesk.ui.QuakeConsoleContent
import dev.omadesk.ui.QuickPanelContent
import dev.omadesk.ui.SwitcherContent
import dev.omadesk.ui.TaskbarContent
import dev.omadesk.ui.ThemePickerContent
import dev.omadesk.ui.Themes
import dev.omadesk.ui.ToastContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Everything that lives on one external display: taskbar, start menu, window bookkeeping. */
/** [captureId] is the display screenshots are taken of: the monitor itself, which with a bridge is not [display]. */
class Desk(val svc: DeskService, val display: Display, val captureId: Int = display.displayId) {
    val ctx: Context = svc.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        .also { it.setTheme(android.R.style.Theme_DeviceDefault) }
    val wm: WindowManager = ctx.getSystemService(WindowManager::class.java)
    val id get() = display.displayId

    private val density get() = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * density + 0.5f).toInt()
    val barH get() = dp(26)

    /**
     * System-bar insets of this display (e.g. Android 15's navigation bar on external/scrcpy displays).
     * Updated from the attached stage's WindowInsets; zero on phone/HyperOS displays without bars.
     */
    var systemBarInsets by mutableStateOf(readInitialInsets())
        internal set

    /** The whole display rectangle, including system-bar regions. */
    val displayBounds: Rect get() = wm.maximumWindowMetrics.bounds
    /** The usable display rectangle: [displayBounds] minus the system bars. */
    val screen: Rect get() = systemBarInsets.usable(displayBounds.toBox()).toRect()

    var barEdge by mutableStateOf(Prefs.barEdge)
        internal set
    val barTop get() = barEdge == BarEdge.TOP

    /** Widget order per section; [BarLayout] repairs whatever an old save holds. */
    var barOrder by mutableStateOf(BarLayout.parse(Prefs.barOrder))
        internal set

    /** Everything outside the bar (the full usable screen when the bar is hidden). */
    val deskArea: Rect get() = screen.let {
        if (barHidden) Rect(it)
        else if (barTop) Rect(it.left, it.top + barH, it.right, it.bottom)
        else Rect(it.left, it.top, it.right, it.bottom - barH)
    }
    /** Where an app's own rectangle may go: the desk minus room for the title bar drawn above it. */
    val workArea: Rect get() = deskArea.also { it.top += decor.barH }

    /** Gravity for something that hangs off the bar: below a top bar, above a bottom one. */
    fun barGravity(horizontal: Int) = (if (barTop) Gravity.TOP else Gravity.BOTTOM) or horizontal

    /** Offsets that centre a window in the usable area instead of the full display. */
    val centerXOffset get() = systemBarInsets.centerXShift()
    val centerYOffset get() = systemBarInsets.centerYShift()

    /** Y offset just inside the monitor from a top bar, and none when the bar is at the bottom. */
    fun topInset(extra: Int) = screen.top + (if (barTop) barH else 0) + extra

    /**
     * Outside-press bookkeeping: a bar/dock button press first dismisses the open panel (outside
     * touch at DOWN), then clicks the button (UP). The guard lets that click only close.
     */
    internal val outsideGuard = OutsideToggleGuard()

    /** Record that an outside press hides [channel]'s panel, then hide it. */
    internal fun outsideDismiss(channel: String, x: Int = 0, y: Int = 0, dismiss: () -> Unit) {
        outsideGuard.dismissed(channel, SystemClock.uptimeMillis(), x, y)
        dismiss()
    }

    /** True when this toggle call belongs to the outside press that just dismissed its panel. */
    internal fun consumeOutsideDismiss(channel: String, x: Int = 0, y: Int = 0, radius: Int = -1): Boolean =
        outsideGuard.consume(channel, SystemClock.uptimeMillis(), x, y, radius)

    /** Windows on this display, in the order they were first seen. */
    var tasks: List<Task> = emptyList()
        internal set
    var helper by mutableStateOf(false)
        internal set

    fun visibleCount(): Int = tasks.count {
        it.visible && it.id !in minimized && it.id !in wsParked && it.id !in groupHidden
    }
    var entries by mutableStateOf(listOf<BarEntry>())
        internal set
    var menuOpen by mutableStateOf(false)
        internal set
    var appsOpen by mutableStateOf(false)
        internal set
    var panelOff by mutableStateOf(false)
        internal set

    // Exclusive full screen: one window covers the whole monitor, with no title bar and no taskbar.
    var fullscreenId = -1
        internal set
    /** Maximized (full-width) window in tiling mode: keeps the top bar, covers deskArea. */
    internal var maximizedId = -1
    internal var fullscreenSince = 0L
    internal val fsEdge = OverlayWindow(this, focusable = false) { FullscreenEdge(this) }
    internal val fsPill = OverlayWindow(this, focusable = false) { FullscreenPill(this) }
    internal val hideFsPill = Runnable { fsPill.hide() }

    internal companion object {
        const val MODE_WINDOW = 6
        const val OSD_MS = 1200L
        const val OSD_ACTION_MS = 6000L
        const val INSET_POLL_MS = 1500L
        const val QUAKE_MAX_LINES = 500
        const val QUAKE_MAX_LINE = 2000
        const val QUAKE_HISTORY = 50
        /** How long the console waits for a Termux command result; Termux keeps running it after that. */
        const val QUAKE_TERMUX_TIMEOUT_MS = 60_000L
        const val MAX_CLIP = 20
    }

    internal val order = ArrayList<Int>()

    // ---- workspaces and tiling ----
    //
    // Every window belongs to one workspace. Only the active workspace's windows are on screen;
    // the others are parked below the display (the same mechanism minimize uses) and laid out
    // again when their workspace comes back. Tiling is the layout engine in LayoutEngine.kt.

    var tilingEnabled by mutableStateOf(Prefs.tiling)
        internal set
    var workspace by mutableStateOf(Prefs.activeWorkspace.coerceIn(1, Prefs.wsCount))
        internal set
    val wsCount get() = Prefs.wsCount

    /** task id → workspace. */
    internal val wsOf = HashMap<Int, Int>()
    /** workspace → task ids in tile order (masters first). */
    internal val wsOrder = HashMap<Int, MutableList<Int>>()
    /** workspace → the window to focus when coming back. */
    internal val wsFocus = HashMap<Int, Int>()
    /** Windows the user took out of the layout (Super+T). */
    internal val floating = HashSet<Int>()
    /** Popped-out windows (Super+O): floating and visible on every workspace. */
    internal val sticky = HashSet<Int>()
    /**
     * The scratchpad's one window (Super+S shows/hides it, Super+Alt+S sends the focused window here).
     * Kept apart from [sticky] on purpose: Super+O is the user's own pin toggle, and the scratchpad must
     * neither be unpinned by it nor leave a window pinned forever when another window takes its place.
     * It reuses [floating] for the layout and [minimized] for show/hide, so the overview and the dock
     * see it like any other window.
     */
    internal var scratchpadId = -1
    internal val savedFloat = HashMap<Int, Rect>()
    /** Windows hidden because they belong to another workspace, with the rectangle to restore. */
    internal val wsParked = HashSet<Int>()
    internal val savedWs = HashMap<Int, Rect>()
    /** Master split per workspace, persisted so a layout survives a restart. */
    internal val wsRatio = HashMap<Int, Float>()
    /** Windows the user explicitly tiled even though the app says it cannot resize. */
    internal val forceTiled = HashSet<Int>()
    /** Apps already shown a resize hint, so it stays one per app per session. */
    internal val warnedFit = HashSet<String>()
    /** Tiled windows the app letterboxes inside their tile: id → the content rectangle it wants. */
    internal val letterbox = HashMap<Int, Rect>()
    /** Consecutive refreshes a tiled window reported bounds other than its tile. */
    internal val offTile = HashMap<Int, Int>()
    /** Windows the platform will not shrink to their tile (id → that tile): left alone, never asked again. */
    internal val refused = HashMap<Int, Rect>()
    /** When a window was last restored from another workspace, to ignore its stale off-screen bounds. */
    internal val unparkedAt = HashMap<Int, Long>()
    internal var layoutPending = false
    internal var knownWs: Set<Int> = emptySet()

    // ---- window groups (tabs) ----
    //
    // A group is a set of windows on one workspace that share one tile: the active member is on
    // screen and focused, the others are parked off screen exactly like a window on another
    // workspace. Groups are session-only: their members are task ids, which do not survive a restart.

    internal val groupOf = HashMap<Int, Int>()
    internal val groupMembers = HashMap<Int, MutableList<Int>>()
    internal val groupActive = HashMap<Int, Int>()
    internal val groupHidden = HashSet<Int>()
    internal var nextGroup = 1

    /** Minimized windows are parked below the screen edge; this remembers where they came from. */
    internal val minimized = HashMap<Int, Rect>()
    internal val normalized = HashSet<Int>()
    /** Bounds Desk most recently commanded per task: the authority for the freeform recovery guard. */
    internal val commandedBounds = HashMap<Int, Rect>()
    internal val commandedAt = HashMap<Int, Long>()
    internal val guardSnapshotTargets = HashMap<Int, Rect>()
    internal val guardAbsentSince = HashMap<Int, Long>()
    internal val guardTracker = GuardTracker()
    internal val guardPasses = ArrayList<Runnable>()
    internal val firstSeen = HashMap<Int, Long>()
    internal val attempts = HashMap<Int, Int>()
    /** Task ids seen with MIUI freeform tracking; remembered while the task lives because MIUI hides its info after mode 6. */
    internal val legacyFreeform = HashSet<Int>()
    /** True on MIUI/HyperOS where freeform needs cleanup; false on stock AOSP where mode 5 is normal freeform. */
    internal val miuiFreeformAvailable: Boolean =
        LaunchPolicy.miuiFreeformAvailable() || LaunchPolicy.isXiaomiManufacturer(android.os.Build.MANUFACTURER)
    /** Task ids currently running the bounded in-place freeform-cleanup command. */
    internal val sanitizing = HashSet<Int>()
    /** Task ids whose launch click arrived while they were sanitizing; activate when migration finishes. */
    internal val pendingActivate = HashSet<Int>()
    /** Task ids for which automatic migration has already been considered once. */
    internal val migrationAttempted = HashSet<Int>()
    internal val migrationBudget = LaunchPolicy.MigrationBudget()
    /** When a task was first missing from a snapshot, so transient omission doesn't erase migration state. */
    internal val migrationAbsentSince = HashMap<Int, Long>()
    internal val migrationBusyRetries = HashMap<Int, Int>()
    /** Packages launched by Desk recently: given a short grace period before auto-migration can react. */
    internal val pendingClean = HashMap<String, Long>()
    internal var topId = -1
    internal var zOrder: List<Int> = emptyList()
    val decor = Decor(this)
    internal val restore = HashMap<Int, Rect>()
    internal var fallbackPkgs: List<String> = emptyList()
    internal var launches = 0

    // The taskbar also hears every click elsewhere on the monitor, which is our cue that focus may have changed.
    internal val taskbar = OverlayWindow(this, focusable = false, onOutside = { svc.burstRefresh() }) { TaskbarContent(this) }

    // The desktop layer: pinned-app icons and the wallpaper's right-click menu. It is shown before the
    // bar and the dock, so those (and every menu) stay stacked above it.
    internal val desktopWin = OverlayWindow(this, focusable = false) { DesktopContent(this) }

    // The dock: Omarchy's separate launcher bar at the bottom, with the apps button, pinned and running apps.
    var dockMode by mutableStateOf(Prefs.dockMode)
        internal set
    var dockVisible by mutableStateOf(false)
        internal set
    internal var dockRevealed = false
    internal val dockWin = OverlayWindow(this, focusable = false) { DockContent(this) }
    internal val dockEdge = OverlayWindow(this, focusable = false) { DockEdge(this) }
    internal val hideDock = Runnable { revealDock(false) }
    val dockEnabled get() = dockMode != Prefs.DOCK_OFF
    internal val menuWin = OverlayWindow(this, focusable = true, onOutside = { outsideDismiss(OutsideChannel.MENU) { hideMenu() } }) { MenuContent(this) }
    internal val appsWin = OverlayWindow(this, focusable = true, onOutside = { outsideDismiss(OutsideChannel.APPS) { hideMenu() } }) { AppLauncherContent(this) }
    internal val quakeWin = OverlayWindow(this, focusable = true, onOutside = { outsideDismiss(OutsideChannel.QUAKE) { hideQuake() } }) { QuakeConsoleContent(this) }
    internal var popup: OverlayWindow? = null

    // Alt+Tab switcher
    var switcher by mutableStateOf(listOf<Task>())
        internal set
    var switcherIndex by mutableStateOf(0)
        internal set
    val switcherOpen get() = switcher.isNotEmpty()
    internal val switcherWin = OverlayWindow(this, focusable = false, touchable = false) { SwitcherContent(this) }

    // Quick settings, toast, tooltip
    var quickOpen by mutableStateOf(false)
        internal set

    // Night light: a warm wash over the monitor only, drawn by a non-touchable overlay. Android's own
    // night display is a phone-wide setting (ColorDisplayManager has no per-display API) that also
    // tints the phone panel and outlives the desk, so the monitor gets its own tint instead.
    var nightLight by mutableStateOf(Prefs.nightLight)
        internal set
    internal val nightWin = OverlayWindow(this, focusable = false, touchable = false) { NightLightTint() }

    internal val quickWin = OverlayWindow(this, focusable = false, onOutside = { outsideDismiss(OutsideChannel.QUICK) { hideQuick() } }) { QuickPanelContent(this) }
    var toastText by mutableStateOf("")
        internal set
    internal val toastWin = OverlayWindow(this, focusable = false, touchable = false) { ToastContent(toastText) }
    // On-screen display for state changes (workspace, layout, dock, theme, size, night light, recording).
    // One window: newer content replaces the pill instead of stacking, and the timer restarts. It is
    // rebuilt when an action needs it to take clicks (a plain OSD stays click-through).
    var osd by mutableStateOf<Osd?>(null)
        internal set
    internal var osdWin: OverlayWindow? = null
    internal var osdTouchable = false
    internal var osdAction: (() -> Unit)? = null
    internal val hideOsd = Runnable { osdWin?.hide(); osd = null; osdAction = null }
    var tipText by mutableStateOf("")
        internal set
    internal var tipWin: OverlayWindow? = null
    internal val ui = Handler(Looper.getMainLooper())

    // Clipboard history. Android 10+ only hands the clipboard to the app that has focus (or the default
    // IME), and accessibility services are not reliably exempt. While the panel is open it is read two
    // ways: through the helper, which as the shell user may call the internal clipboard service directly,
    // and from the focused overlay itself as a fallback. Nothing is captured in the background.
    internal val clipboard get() = svc.getSystemService(ClipboardManager::class.java)
    internal val clipboardWin = OverlayWindow(this, focusable = true, onOutside = { outsideDismiss(OutsideChannel.CLIPBOARD) { hideClipboard() } }) { ClipboardPanelContent(this) }
    var clipboardOpen by mutableStateOf(false)
        internal set
    var clipHistory by mutableStateOf(emptyList<String>())
        internal set
    var clipIndex by mutableStateOf(0)
        internal set
    internal val clipListener = ClipboardManager.OnPrimaryClipChangedListener { captureClipboard() }
    internal var clipboardListening = false
    internal val clipPoll = object : Runnable {
        override fun run() {
            if (stopped || !clipboardOpen) return
            if (helper) ShellClient.request("clip", "get") { r ->
                if (!stopped && clipboardOpen && !r.isNullOrEmpty()) rememberClip(r)
            }
            ui.postDelayed(this, 2000)
        }
    }

    // Screen recording of the monitor: the helper runs screenrecord, the app only tracks the file.
    var recordingPath by mutableStateOf<String?>(null)
        internal set
    internal val recordCheck = Runnable { refreshRecording() }
    internal var recordGen = 0
    internal var recordStopping = false

    // Notification toast (top right) and window previews
    var toastNotif by mutableStateOf<Notif?>(null)
        internal set
    internal val notifWin = OverlayWindow(this, focusable = false) { NotifToastContent(this) }
    internal val hideNotif = Runnable { notifWin.hide(); toastNotif = null }
    var previews by mutableStateOf(mapOf<Int, ImageBitmap>())
        internal set
    var tipTask by mutableStateOf(-1)
        internal set
    internal val onTop = HashSet<Int>()
    internal val dpiApplied = HashSet<Int>()
    /** Windows that appeared after we started: they open behind our always-on-top windows and must be raised once. */
    internal val fresh = HashSet<Int>()
    internal val ruleFullscreenApplied = HashSet<Int>()
    internal var known: Set<Int>? = null
    internal val raiseAgain = HashSet<Int>()
    /** New windows still owed a re-layout nudge: id → how many have been done. */
    internal val kicks = HashMap<Int, Int>()

    // Menu and launcher state live here, not in the Compose overlay: keys can arrive on another display,
    // where only this service's filter sees them.
    var menuIndex by mutableStateOf(0)
        internal set
    var menuQuery by mutableStateOf("")
        internal set
    var menuCategory by mutableStateOf<String?>(null)
        internal set

    var appsIndex by mutableStateOf(0)
        internal set
    var appsQuery by mutableStateOf("")
        internal set

    internal val autoCommitSwitch = Runnable { if (switcherOpen) switchCommit() }

    // Overview state
    var overviewOpen by mutableStateOf(false)
        internal set
    var overviewItems by mutableStateOf(listOf<OverviewItem>())
        internal set
    var overviewIndex by mutableStateOf(0)
        internal set
    var overviewDrag by mutableStateOf<OverviewItem?>(null)
        internal set
    var overviewDragAt by mutableStateOf(Offset.Zero)
        internal set
    var overviewDropWs by mutableStateOf(0)
        internal set
    internal val overviewWin = OverlayWindow(this, focusable = true) { OverviewContent(this) }
    internal val captureOverview = Runnable { if (overviewOpen) captureOverviewShots() }
    internal var overviewBatches = 0
    internal val overviewBatchCap = 3

    // Quake console state
    var quakeOpen by mutableStateOf(false)
        internal set
    var quakeLines by mutableStateOf(listOf<QuakeLine>())
        internal set
    var quakeInput by mutableStateOf("")
        internal set
    var quakeRunning by mutableStateOf(false)
        internal set
    internal var quakeHistoryIndex = -1
    /** Session shell choice: null follows [Prefs.termuxShell] and Termux readiness. */
    var quakeShellOverride by mutableStateOf<ShellKind?>(null)
        internal set
    /** What the running job is (Termux or the helper), for the header. */
    var quakeJob by mutableStateOf(QuakeJob.None)
        internal set
    /** When the running job started (elapsedRealtime), for the header's elapsed time. */
    var quakeStartedAt by mutableStateOf(0L)
        internal set
    /** Bumped when a console action changes shell choice or setup state, so the UI recomposes. */
    var quakeRevision by mutableStateOf(0)
        internal set
    /** Identifies the current console job: a stale job's completion must not reset a newer one. */
    internal var quakeGeneration = 0
    /** Non-null while a Termux job can be abandoned; cancels the wait, not the Termux process. */
    internal var quakeStopWaiting by mutableStateOf<(() -> Unit)?>(null)
    /**
     * Console jobs: Termux results are suspending, so they live here. Cancelled in [stop] with the
     * rest of the desk; a cancelled job only stops waiting, Termux may still run it.
     */
    internal val quakeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // The help overlay: the whole Omarchy-style map, on screen.
    internal val helpWin = OverlayWindow(this, focusable = true, onOutside = { outsideDismiss(OutsideChannel.HELP) { hideHelp() } }) { HelpContent { hideHelp() } }
    var helpOpen by mutableStateOf(false)
        internal set

    internal var barHidden = false
    internal val themeWin = OverlayWindow(this, focusable = true, onOutside = { outsideDismiss(OutsideChannel.THEME) { hideThemePicker() } }) { ThemePickerContent(this) }
    var themeOpen by mutableStateOf(false)
        internal set
    internal var fullscreenDesk = false

    // Bar and gap appearance, toggled from the menu (Omarchy's Appearance entries).
    var barBackground by mutableStateOf(Prefs.barBackground)
        internal set
    var gapsEnabled by mutableStateOf(Prefs.gaps)
        internal set

    // An incoming call: a banner at the top of the monitor until its notification goes away.
    var callNotif by mutableStateOf<Notif?>(null)
        internal set
    internal val callWin = OverlayWindow(this, focusable = false) { CallBannerContent(this) }

    internal var scaleBusy = false
    internal val hideToast = Runnable { toastWin.hide() }

    /** The region picker's frozen capture. */
    var regionImage by mutableStateOf<Bitmap?>(null)
        internal set
    var regionOpen by mutableStateOf(false)
        internal set
    internal var regionWin: OverlayWindow? = null

    /** The colour picker's frozen capture. */
    var pickerImage by mutableStateOf<Bitmap?>(null)
        internal set
    var pickerOpen by mutableStateOf(false)
        internal set
    internal var pickerWin: OverlayWindow? = null

    internal var captureBusy = false
    internal var stopped = false

    internal var refreshInFlight = false
    internal var refreshQueued = false

    /** The phone's home app: background, never a managed window. */
    internal val homePkg: String? by lazy {
        ctx.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
    }

    /** Phone windows listed by the bring-back picker. */
    internal var phoneTasks by mutableStateOf(listOf<Task>())
    internal var phonePicker by mutableStateOf(false)
    /** A task just pulled back: focus it once it appears on this display. */
    internal var pullTarget = -1
    /** Tasks on their way to the phone, hidden from the monitor's list until the helper settles. */
    internal val inTransit = HashMap<Int, Long>()

    /** True when the desk runs on its own display while the monitor mirrors the phone (the Android 17 bridge). */
    val bridged get() = captureId != display.displayId

    /** The helper's display inventory from the last query, for the bar and the debug hook. */
    var displays by mutableStateOf(listOf<DisplayEntry>())
        internal set

    /** Rotates across presses so [moveToNextDisplay] really cycles through the live targets. */
    internal var displayCursor = 0

    internal fun showTaskbar() {
        val h = barH
        val gravity = (if (barTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.LEFT
        val x = screen.left
        val y = if (barTop) systemBarInsets.top else systemBarInsets.bottom
        if (taskbar.showing) taskbar.layout(screen.width(), h, gravity, x, y)
        else taskbar.show(screen.width(), h, gravity, x, y, keepScreenOn = true)
    }

    /** True once [start] has installed the desk chrome; inset updates before that are folded into startup. */
    private var started = false

    /** Called from the attached stage's WindowInsets: update the usable area and reflow the desk. */
    fun onSystemBarInsets(next: DeskInsets) {
        val clean = next.sanitized()
        if (clean == systemBarInsets) return
        systemBarInsets = clean
        if (!started || stopped) return
        reflowForInsets()
    }

    private fun reflowForInsets() {
        decor.onScreenAreaChanged()
        if (fullscreenId == -1 && !barHidden) showTaskbar()
        updateDock()
        updateDesktop()
        if (fsEdge.showing) fsEdge.layout(screen.width(), dp(2), Gravity.TOP or Gravity.LEFT, screen.left, screen.top)
        if (fsPill.showing) fsPill.layout(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL, centerXOffset, screen.top + dp(10),
        )
        if (nightWin.showing) nightWin.layout(screen.width(), screen.height(), Gravity.TOP or Gravity.LEFT, screen.left, screen.top)
        if (overviewWin.showing) overviewWin.layout(screen.width(), screen.height(), Gravity.TOP or Gravity.LEFT, screen.left, screen.top)
        if (quakeWin.showing) quakeWin.layout(
            screen.width(), (screen.height() * 0.45f).toInt(), Gravity.TOP or Gravity.LEFT,
            screen.left, screen.top + (if (barTop && !barHidden) barH else 0),
        )
        // Fullscreen and maximized tasks are not part of the tiling frames, so move them explicitly.
        fullscreenId.takeIf { it != -1 }?.let { id -> tasks.firstOrNull { it.id == id } }?.let { t ->
            val r = Rect(screen)
            noteCommanded(t.id, r)
            ShellClient.request("resize", t.id, *rectArgs(r))
        }
        maximizedId.takeIf { it != -1 }?.let { id -> tasks.firstOrNull { it.id == id } }?.let { t ->
            val r = Rect(deskArea)
            noteCommanded(t.id, r)
            ShellClient.request("resize", t.id, *rectArgs(r))
        }
        // Tiled windows follow the new deskArea.
        layoutNow()
        // Floating / non-tiling windows that no longer fit inside the new work area are pulled in.
        val wa = workArea
        for (t in tasks.toList()) {
            if (t.id == fullscreenId || t.id == maximizedId) continue
            if (t.id in minimized || t.id in wsParked || t.id in groupHidden || t.id in sanitizing) continue
            if (isTiled(t.id)) continue
            if (wa.contains(t.bounds)) continue
            val r = if (isMaximized(t.bounds)) wa else fit(t.bounds)
            noteCommanded(t.id, r)
            ShellClient.request("resize", t.id, *rectArgs(r))
        }
        svc.scheduleRefresh(80)
    }

    /**
     * System-bar insets as reported by WindowManager for this overlay WindowContext. The display's
     * max metrics windowInsets include the nav/status bars even though the overlay itself is laid out
     * full-display with fitInsetsTypes(0) (which strips systemBars from View WindowInsets on A15).
     */
    private fun readWindowManagerInsets(): DeskInsets? {
        val max = try { systemBarInsetsOf(wm.maximumWindowMetrics.windowInsets) } catch (_: Throwable) { null }
        if (max != null && !max.isEmpty) return max
        return try { systemBarInsetsOf(wm.currentWindowMetrics.windowInsets) } catch (_: Throwable) { max }
    }

    /** Best-effort initial insets before the stage is attached and the first poll runs. */
    private fun readInitialInsets(): DeskInsets = readWindowManagerInsets() ?: DeskInsets.ZERO

    /** Re-read the display insets from WindowManager; updates the desk only when they changed. */
    private fun refreshSystemBarInsets() {
        val next = readWindowManagerInsets() ?: return
        if (next != systemBarInsets) onSystemBarInsets(next)
    }

    private val insetPoll = object : Runnable {
        override fun run() {
            if (stopped) return
            refreshSystemBarInsets()
            ui.postDelayed(this, INSET_POLL_MS)
        }
    }

    fun start() {
        stopped = false
        setXiaomiDots(false)
        decor.start()
        // 1×1 off screen until refresh() knows what the workspace holds: a full-screen touchable
        // overlay would swallow the first click meant for a window.
        desktopWin.show(1, 1, Gravity.TOP or Gravity.LEFT, -2, deskArea.top)
        showTaskbar()
        updateDock()
        bindMice(offerTouchpad = true)
        if (Prefs.panelOff && miuiFreeformAvailable) setPanel(false)
        ShellClient.request("fixnav")
        ensureNotificationAccess()
        applyScale()
        setMonitorIme(true)
        setDockDnd(true)
        applyNightLight()
        refreshDisplays()
        refresh()
        ui.postDelayed(insetPoll, INSET_POLL_MS)
        started = true
    }

    /**
     * Clear the helper's virtual-gamepad→display association when this desk goes away, without stopping
     * the pad itself (TouchpadActivity may still be in Game mode). gamepad_start with a negative display
     * would also start a stopped pad, so only ask for it when the helper reports the pad is running.
     * If a replacement desk is already up, point the running pad at its display instead.
     */
    private fun clearGamepadDisplay() {
        if (!ShellClient.connected) return
        ShellClient.request("gamepad_disassociate")
    }

    fun stop() {
        stopped = true
        outsideGuard.clear()
        quakeScope.cancel()
        quakeStopWaiting = null
        captureBusy = false
        closeRegion()
        closePicker()
        dismissPopup()
        hideMenu()
        hideQuick()
        hideClipboard()
        hideHelp()
        hideThemePicker()
        hideTip()
        hideOverview()
        hideQuake()
        switchCancel()
        toastWin.hide()
        osdWin?.hide()
        notifWin.hide()
        callWin.hide()
        callNotif = null
        toastNotif = null
        fsEdge.hide()
        fsPill.hide()
        fullscreenId = -1
        clearGuardPasses()
        guardTracker.stop()
        hideSystemNav(false)
        ui.removeCallbacks(insetPoll)
        ui.removeCallbacksAndMessages(null)
        decor.stop()
        taskbar.hide()
        desktopWin.hide()
        dockWin.hide()
        dockEdge.hide()
        nightWin.hide()
        setXiaomiDots(true)
        previews = emptyMap()
        ShellClient.request("mouse", -1)
        ShellClient.request("pointer_stop")
        clearGamepadDisplay()
        setMonitorIme(false)
        setDockDnd(false)
        if (panelOff) setPanel(true)
    }

    fun onHelperConnected() {
        if (stopped) return
        if (fullscreenId == -1) hideSystemNav(false)
        ShellClient.request("fixnav")
        ensureNotificationAccess()
        applyScale()
        setMonitorIme(true)
        bindMice(offerTouchpad = true)
        if (Prefs.panelOff && miuiFreeformAvailable) setPanel(false)
        refreshDisplays()
        refresh()
    }

    private var touchpadOffered = false

    /** Bind attached mice to this display; with none attached, open the phone touchpad once. */
    private fun bindMice(offerTouchpad: Boolean) {
        if (!Prefs.autoMouse) return
        ShellClient.request("mouse", id) { n ->
            if (stopped) return@request
            if (offerTouchpad && n == "0" && Prefs.autoTouchpad && !touchpadOffered) {
                touchpadOffered = true
                TouchpadActivity.open(svc)
            }
        }
    }

    private var keyboardFor = 0L

    /**
     * A view on the monitor was focused or clicked. An editable one calls up the phone's keyboard (unless a real
     * keyboard is attached); a click on anything else puts it away again.
     */
    fun onFieldFocus(editable: Boolean, clicked: Boolean) {
        if (!Prefs.autoKeyboard || !helper) return
        val now = SystemClock.uptimeMillis()
        if (editable) {
            if (svc.hasHardwareKeyboard()) return
            keyboardFor = now
            TouchpadActivity.showKeyboard(svc)
        } else if (clicked && now - keyboardFor > 600) {
            TouchpadActivity.hideKeyboard()
        }
    }

    private fun setDockDnd(docked: Boolean) {
        if (docked) {
            if (Prefs.dockDnd && !Prefs.dndManaged) {
                ShellClient.request("sh", "cmd notification set_dnd priority") { r ->
                    if (!stopped && r != null) Prefs.dndManaged = true
                }
            }
        } else if (Prefs.dndManaged) {
            ShellClient.request("sh", "cmd notification set_dnd off")
            Prefs.dndManaged = false
        }
    }

    fun applyDockDnd() = setDockDnd(Prefs.dockDnd).also { if (!Prefs.dockDnd) setDockDnd(false) }

    /** The system's own on-screen keyboard would open on the monitor itself; keep it off there while docked. */
    private fun setMonitorIme(hidden: Boolean) = ShellClient.request("imepolicy", id, if (hidden) 2 else 0)

    private fun ensureNotificationAccess() {
        if (Prefs.notifications && !Notifs.allowed(svc)) {
            ShellClient.request("sh", "cmd notification allow_listener ${svc.packageName}/${NotifService::class.java.name}")
        }
    }

    /**
     * Xiaomi draws three dots at the top of every window and reserves a strip for them, which leaves a gap under
     * our title bar. Its own secure setting turns that off; we hold it off only while the monitor is in use.
     */
    private fun setXiaomiDots(on: Boolean) {
        try {
            val cr = svc.contentResolver
            if (!on) {
                if (Settings.Secure.getInt(cr, "disable_decoration_dot", 0) == 0) {
                    Settings.Secure.putInt(cr, "disable_decoration_dot", 1)
                    Prefs.dotsManaged = true
                }
            } else if (Prefs.dotsManaged) {
                Settings.Secure.putInt(cr, "disable_decoration_dot", 0)
                Prefs.dotsManaged = false
            }
        } catch (e: SecurityException) {
            Log.w("Omadesk", "cannot change disable_decoration_dot (grant WRITE_SECURE_SETTINGS)")
        }
    }

    /** Type text into whatever has keyboard focus on the monitor: as key presses if possible, otherwise by pasting. */
    fun typeText(text: String) {
        ShellClient.request("text", id, text) { r -> if (!stopped && r != "ok") svc.pasteOn(id, text) }
    }

    fun sendKey(code: Int, meta: Int = 0) = ShellClient.request("key", id, code, meta)

    /**
     * Dispatch a keystroke originating from the on-phone touchpad/keyboard: honors modal overlays,
     * Quake console lock, Alt+Tab, Alt+F4, and user-configured [Keymap] chords before falling back
     * to injecting [code]+[meta] onto the monitor.
     */
    fun dispatchVirtualKey(code: Int, meta: Int = 0) {
        val shift = (meta and KeyEvent.META_SHIFT_ON) != 0
        val ctrl = (meta and KeyEvent.META_CTRL_ON) != 0
        val alt = (meta and KeyEvent.META_ALT_ON) != 0
        val sup = (meta and KeyEvent.META_META_ON) != 0
        val chord = Chord(code, meta = sup, shift = shift, ctrl = ctrl, alt = alt)

        if (quakeOpen) {
            if (code == KeyEvent.KEYCODE_ESCAPE) { hideQuake(); return }
            val b = Keymap.effective().firstOrNull { it.chord() == chord }
            if (b?.action == Keymap.QUAKE) { toggleQuake(); return }
            when (code) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { quakeSubmit(); return }
                KeyEvent.KEYCODE_DPAD_UP -> { quakeHistory(-1); return }
                KeyEvent.KEYCODE_DPAD_DOWN -> { quakeHistory(1); return }
            }
            if (code == KeyEvent.KEYCODE_L && ctrl) { quakeClear(); return }
            if (code == KeyEvent.KEYCODE_C && ctrl && quakeRunning) { quakeStopOrHint(); return }
            if (b != null) return
            sendKey(code, meta)
            return
        }

        if (code == KeyEvent.KEYCODE_TAB && alt && !sup && !ctrl) {
            switchNextAutoCommit(shift)
            return
        }
        if (switcherOpen) {
            when (code) {
                KeyEvent.KEYCODE_ESCAPE -> { switchCancel(); return }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { switchCommit(); return }
            }
        }
        if (alt && code == KeyEvent.KEYCODE_F4) {
            focusedTask()?.let { close(it) }
            return
        }

        if (overviewOpen && !sup && !alt && !ctrl) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { overviewMove(-1, 0); return }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { overviewMove(1, 0); return }
                KeyEvent.KEYCODE_DPAD_UP -> { overviewMove(0, -1); return }
                KeyEvent.KEYCODE_DPAD_DOWN -> { overviewMove(0, 1); return }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { overviewFocusSelected(); return }
                KeyEvent.KEYCODE_X -> { overviewCloseSelected(); return }
                KeyEvent.KEYCODE_ESCAPE -> { hideOverview(); return }
            }
        }
        if (menuOpen && !sup && !alt) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { menuMove(1); return }
                KeyEvent.KEYCODE_DPAD_UP -> { menuMove(-1); return }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { menuRun(); return }
                KeyEvent.KEYCODE_DEL -> if (menuQuery.isEmpty() && menuBack()) return
            }
        }
        if (appsOpen && !sup && !alt) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { appsMove(1); return }
                KeyEvent.KEYCODE_DPAD_UP -> { appsMove(-1); return }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { appsRun(); return }
            }
        }
        if (clipboardOpen && !sup && !alt) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { clipMove(1); return }
                KeyEvent.KEYCODE_DPAD_UP -> { clipMove(-1); return }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { clipPaste(); return }
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> { clipDelete(); return }
            }
        }
        if (code == KeyEvent.KEYCODE_ESCAPE && !sup && !alt) {
            when {
                pickerOpen -> { closePicker(); return }
                regionOpen -> { closeRegion(); return }
                overviewOpen -> { hideOverview(); return }
                helpOpen -> { hideHelp(); return }
                menuOpen -> { if (!menuBack()) hideMenu(); return }
                appsOpen -> { hideMenu(); return }
                quickOpen -> { hideQuick(); return }
                themeOpen -> { hideThemePicker(); return }
                clipboardOpen -> { hideClipboard(); return }
            }
        }

        val b = Keymap.effective().firstOrNull { it.chord() == chord }
        if (b != null) {
            runAction(b)
            return
        }
        sendKey(code, meta)
    }

    /** See HelperProvider: lets a developer exercise keyboard- and mouse-only features over adb. */
    fun debug(command: String) {
        val a = command.split(' ')
        fun task() = tasks.firstOrNull { it.pkg == a.getOrNull(1) } ?: focusedTask()
        when (a[0]) {
            "fullscreen" -> task()?.let(::toggleFullscreen)
            "exitfs" -> exitFullscreen()
            "menu" -> toggleMenu()
            "launcher" -> toggleApps()
            "quick" -> toggleQuick()
            "overview" -> toggleOverview()
            "help" -> toggleHelp()
            "themepicker" -> toggleThemePicker()
            "togglebar" -> toggleBar()
            "fsdesk" -> toggleFullscreenDesk()
            "switch" -> switchNext(false)
            "commit" -> switchCommit()
            "winmenu" -> task()?.let { showWindowMenu(it.bounds.left + dp(40), it.bounds.top, it) }
            "maximize" -> task()?.let(::toggleMaximize)
            "minimize" -> task()?.let(::minimize)
            "apps" -> Log.i("Omadesk", "apps=${Apps.all.size} has(${a.getOrNull(1)})=${Apps.all.any { it.pkg == a.getOrNull(1) }}")
            "scale" -> { Prefs.scale = a.getOrNull(1)?.toIntOrNull() ?: 100; applyScale() }
            "ws" -> switchWorkspace(a.getOrNull(1)?.toIntOrNull() ?: 1)
            "wsmove" -> moveToWorkspace(a.getOrNull(1)?.toIntOrNull() ?: 1, follow = a.getOrNull(2) != "0")
            "cyclelayout" -> cycleLayout(a.getOrNull(1) == "back")
            "float" -> toggleFloating()
            "sticky" -> toggleSticky()
            "scratchpad" -> toggleScratchpad()
            "scratchsend" -> sendToScratchpad()
            "group" -> focusedTask()?.let { toggleGroup(it) }
            "ungroup" -> focusedTask()?.let { ungroup(it) }
            "tab" -> cycleGroupTab(if (a.getOrNull(1) == "back") -1 else 1)
            "tabn" -> a.getOrNull(1)?.toIntOrNull()?.let(::jumpGroupTab)
            "tiling" -> setTiling(a.getOrNull(1) != "0")
            "open" -> a.getOrNull(1)?.let(::launch)
            "ratio" -> adjustRatio(a.getOrNull(1)?.toIntOrNull() ?: 100)
            "theme" -> { C.applyTo(a.getOrNull(1) ?: Themes.DEFAULT, svc); decor.reloadWallpaper() }
            "dock" -> a.getOrNull(1)?.toIntOrNull()?.let(::applyDockMode) ?: cycleDock()
            "bar" -> when (val v = a.getOrNull(1)) {
                null -> showOsd("Bar: ${barEdgeLabel()}", icon = Icon.Dock)
                "reset" -> resetBarOrder()
                else -> BarEdge.entries.firstOrNull { it.name.equals(v, true) }?.let(::applyBarEdge)
            }
            "nightlight" -> if (a.getOrNull(1) == null) toggleNightLight() else { Prefs.nightLight = a[1] == "1"; applyNightLight() }
            "quake" -> toggleQuake()
            "terminal" -> openTermuxTerminal()
            "harness" -> openHarnessMenu()
            "harness-open" -> a.getOrNull(1)?.let { openHarness(it) }
            "clipboard" -> toggleClipboard()
            "clip" -> captureClipboard()
            "record" -> toggleRecording()
            "focus" -> focusDir(a.getOrNull(1)?.toIntOrNull() ?: 0, a.getOrNull(2)?.toIntOrNull() ?: 0)
            "swap" -> swapDir(a.getOrNull(1)?.toIntOrNull() ?: 0, a.getOrNull(2)?.toIntOrNull() ?: 0)
            "displays" -> refreshDisplays { list ->
                val text = list?.joinToString("; ") { d ->
                    buildString {
                        append("${d.id} '${d.name}' ${d.width}x${d.height}@${d.density} ${d.stateName} own=${d.ownContent}")
                        if (d.id == id) append(" desk")
                        if (bridged && d.id == captureId) append(" mirrored")
                    }
                }
                Log.i("Omadesk", "displays: ${text ?: "helper offline"} bridged=$bridged")
            }
            "display" -> moveToDisplay(a.getOrNull(1)?.toIntOrNull())
            "state" -> Log.i(
                "Omadesk",
                "ws=$workspace/$wsCount tiling=$tilingEnabled order=${wsOrder.mapValues { it.value }} " +
                    "wsOf=$wsOf min=${minimized.keys} wsParked=$wsParked float=$floating scratch=$scratchpadId " +
                    "focus=${focusedTask()?.id} groups=${groupMembers.mapValues { it.value }} gactive=$groupActive ghidden=$groupHidden " +
                    "letterbox=$letterbox refused=${refused.keys} legacy=$legacyFreeform sanitizing=$sanitizing " +
                    "tasks=${tasks.map { it.id to it.pkg }} top=$topId",
            )
        }
    }

    /** Runs one keymap binding. Every action here is also reachable with a mouse. */
    fun runAction(b: KeyBinding) {
        val t = focusedTask()
        when (b.action) {
            Keymap.MENU -> toggleMenu()
            Keymap.DESKTOP -> toggleDesktopMenu()
            Keymap.APPS -> toggleApps()
            Keymap.SYSTEM_MENU -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            Keymap.LOCK -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            Keymap.HELP -> toggleHelp()
            Keymap.CLOSE -> t?.let { close(it) }
            Keymap.BACK -> navigateBack()
            Keymap.HOME -> showDesktop()
            Keymap.MINIMIZE -> t?.let { minimize(it) }
            Keymap.MAXIMIZE -> t?.let { toggleMaximize(it) }
            Keymap.FULLSCREEN -> if (fullscreenId != -1) exitFullscreen() else t?.let { toggleFullscreen(it) }
            Keymap.TOGGLE_BAR -> toggleBar()
            Keymap.DOCK -> cycleDock()
            Keymap.NIGHT_LIGHT -> toggleNightLight()
            Keymap.NOTIFICATIONS -> toggleQuick()
            Keymap.CLEAR_NOTIFICATIONS -> Notifs.clear()
            Keymap.DISMISS_NOTIFICATION -> Notifs.list.firstOrNull()?.let { Notifs.dismiss(it) }
            Keymap.THEME -> toggleThemePicker()
            Keymap.WALLPAPER -> cycleWallpaper()
            Keymap.SCALE_UP -> stepScale(1)
            Keymap.SCALE_DOWN -> stepScale(-1)
            Keymap.RESIZE -> {
                val kind = LayoutKind.of(Prefs.wsLayout(workspace))
                val isTiledWin = tilingEnabled && t != null && t.id !in floating &&
                    t.id != fullscreenId && t.id != maximizedId && kind != LayoutKind.Floating
                if (isTiledWin) {
                    if (kind == LayoutKind.Dwindle || kind == LayoutKind.MasterStack) {
                        adjustRatio(if (b.dx != 0) b.dx else b.dy)
                    }
                } else {
                    resizeFocused(b.dx, b.dy)
                }
            }
            Keymap.SCREENSHOT -> screenshot()
            Keymap.REGION_SCREENSHOT -> regionScreenshot()
            Keymap.COLOUR_PICKER -> colourPicker()
            Keymap.RECORD -> toggleRecording()
            Keymap.OVERVIEW -> toggleOverview()
            Keymap.QUAKE -> toggleQuake()
            Keymap.TERMINAL -> openTermuxTerminal()
            Keymap.HARNESS -> openHarnessMenu()
            Keymap.VOICE -> try {
                svc.startActivity(Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { toast("No voice assistant on this phone") }
            Keymap.QUICK -> toggleQuick()
            Keymap.SELECT_ALL -> ctrlKey(KeyEvent.KEYCODE_A)
            Keymap.COPY -> ctrlKey(KeyEvent.KEYCODE_C)
            Keymap.CUT -> ctrlKey(KeyEvent.KEYCODE_X)
            Keymap.PASTE -> if (clipboardOpen) clipPaste() else ctrlKey(KeyEvent.KEYCODE_V)
            Keymap.CLIPBOARD -> toggleClipboard()
            Keymap.FOCUS_LEFT -> focusDir(-1, 0)
            Keymap.FOCUS_RIGHT -> focusDir(1, 0)
            Keymap.FOCUS_UP -> focusDir(0, -1)
            Keymap.FOCUS_DOWN -> focusDir(0, 1)
            Keymap.MOVE_LEFT -> swapDir(-1, 0)
            Keymap.MOVE_RIGHT -> swapDir(1, 0)
            Keymap.MOVE_UP -> swapDir(0, -1)
            Keymap.MOVE_DOWN -> swapDir(0, 1)
            Keymap.WORKSPACE -> switchWorkspace(b.arg)
            Keymap.MOVE_WORKSPACE -> moveToWorkspace(b.arg, follow = true)
            Keymap.MOVE_WORKSPACE_SILENT -> moveToWorkspace(b.arg, follow = false)
            Keymap.WORKSPACE_NEXT -> switchWorkspace(if (workspace >= wsCount) 1 else workspace + 1)
            Keymap.WORKSPACE_PREV -> switchWorkspace(if (workspace <= 1) wsCount else workspace - 1)
            Keymap.LAYOUT -> cycleLayout()
            Keymap.LAYOUT_BACK -> cycleLayout(back = true)
            Keymap.FLOAT -> toggleFloating()
            Keymap.STICKY -> toggleSticky()
            Keymap.SCRATCHPAD -> toggleScratchpad()
            Keymap.SCRATCHPAD_SEND -> sendToScratchpad()
            Keymap.GROUP -> toggleGroup(t)
            Keymap.GROUP_OUT -> ungroup(t)
            // Super+Alt+Tab is both the group cycle and the overview: the group wins when one is focused.
            Keymap.GROUP_CYCLE -> if (t != null && isGrouped(t.id)) cycleGroupTab(t = t) else toggleOverview()
            Keymap.GROUP_TAB -> jumpGroupTab(b.arg)
            Keymap.PHONE_SEND -> t?.let(::moveToPhone)
            Keymap.PHONE_PULL -> openPhonePicker()
            Keymap.DISPLAY_NEXT, Keymap.DISPLAY_CYCLE -> moveToNextDisplay(1)
            Keymap.DISPLAY_PREV -> moveToNextDisplay(-1)
            Keymap.TOGGLE_GAPS -> toggleGaps()
            Keymap.FULLSCREEN_DESK -> toggleFullscreenDesk()
        }
    }
}

/** System-bar insets (status/navigation bars) from a platform [WindowInsets]; non-negative. */
internal fun systemBarInsetsOf(insets: WindowInsets): DeskInsets {
    val bars = insets.getInsets(WindowInsets.Type.systemBars())
    return DeskInsets(
        left = bars.left.coerceAtLeast(0),
        top = bars.top.coerceAtLeast(0),
        right = bars.right.coerceAtLeast(0),
        bottom = bars.bottom.coerceAtLeast(0),
    )
}
