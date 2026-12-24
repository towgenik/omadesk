package dev.omadesk.wm

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import dev.omadesk.MainActivity
import dev.omadesk.config.AppEntry
import dev.omadesk.config.Apps
import dev.omadesk.config.Prefs
import dev.omadesk.config.Search
import dev.omadesk.shell.ShellClient
import dev.omadesk.ui.C
import dev.omadesk.ui.Icon
import dev.omadesk.ui.MenuRow
import dev.omadesk.ui.PopupContent
import dev.omadesk.ui.Themes
import dev.omadesk.wallpaper.LiveStyle
import kotlin.math.abs

fun Desk.toggleMenu() {
    // The press that closed the menu (outside touch at DOWN) must not reopen it at UP.
    if (consumeOutsideDismiss(OutsideChannel.MENU)) { hideMenu(); return }
    if (menuOpen) hideMenu() else showMenu()
}

fun Desk.toggleApps() {
    if (consumeOutsideDismiss(OutsideChannel.APPS)) { hideMenu(); return }
    if (appsOpen) hideMenu() else showApps()
}

fun Desk.showMenu() {
    if (stopped) return
    outsideGuard.clear()
    dismissPopup(); hideQuick(); hideHelp(); hideMenu(); hideQuake(); hideClipboard()
    menuCategory = null
    menuQuery = ""
    menuIndex = menuSelectable().firstOrNull() ?: 0
    menuWin.show(dp(380), WindowManager.LayoutParams.WRAP_CONTENT, Gravity.CENTER, centerXOffset, centerYOffset)
    menuOpen = menuWin.showing
}

fun Desk.showApps() {
    if (stopped) return
    outsideGuard.clear()
    // Cheap safety net in case an install was missed (the list updates in place when the list arrives).
    Apps.load(svc)
    dismissPopup(); hideQuick(); hideHelp(); hideMenu(); hideQuake(); hideClipboard()
    appsQuery = ""
    appsIndex = 0
    appsWin.show(dp(460), minOf(dp(540), deskArea.height() - dp(48)), Gravity.CENTER, centerXOffset, centerYOffset)
    appsOpen = appsWin.showing
}

fun Desk.hideMenu() {
    menuWin.hide()
    appsWin.hide()
    menuOpen = false
    appsOpen = false
    menuCategory = null
    phonePicker = false
    phoneTasks = emptyList()
}

fun Desk.filteredApps(): List<AppEntry> {
    val q = appsQuery.trim()
    return if (q.isEmpty()) Apps.all else Apps.all.filter { it.label.contains(q, ignoreCase = true) }
}

fun Desk.launcherExtras(): List<Search.Result> = Search.results(appsQuery)

fun Desk.appsMove(dir: Int) {
    val total = filteredApps().size + launcherExtras().size
    if (total == 0) return
    appsIndex = (appsIndex + dir).mod(total)
}

fun Desk.appsRun() {
    val apps = filteredApps()
    val extras = launcherExtras()
    val i = appsIndex
    if (i in apps.indices) {
        launch(apps[i].pkg)
    } else {
        val ei = i - apps.size
        extras.getOrNull(ei)?.let { r -> hideMenu(); r.action(this) }
    }
}

fun Desk.updateAppsQuery(q: String) {
    appsQuery = q
    appsIndex = 0
}

fun Desk.openMenuCategory(name: String) {
    menuCategory = name
    menuQuery = ""
    menuIndex = menuSelectable().firstOrNull() ?: 0
}

fun Desk.menuBack(): Boolean {
    if (phonePicker) {
        phonePicker = false
        phoneTasks = emptyList()
        menuIndex = menuSelectable().firstOrNull() ?: 0
        return true
    }
    if (menuCategory != null) {
        menuCategory = null
        menuQuery = ""
        menuIndex = menuSelectable().firstOrNull() ?: 0
        return true
    }
    return false
}

fun Desk.menuRows(): List<MenuRow> {
    if (phonePicker) return phoneRows()
    val q = menuQuery.trim()
    if (q.isNotEmpty()) {
        return allMenuLeafRows().filter { it.label.contains(q, ignoreCase = true) }
    }
    return when (menuCategory) {
        "Style" -> styleMenuRows()
        "Capture" -> captureMenuRows()
        "Windows" -> windowsMenuRows()
        "Setup" -> setupMenuRows()
        "System" -> systemMenuRows()
        "CLI launcher" -> harnessMenuRows()
        else -> rootMenuRows()
    }
}

internal fun Desk.menuSelectable(): List<Int> = menuRows().indices.filter { !menuRows()[it].header }

fun Desk.menuMove(dir: Int) {
    val sel = menuSelectable()
    if (sel.isEmpty()) return
    val at = sel.indexOf(menuIndex).let { if (it < 0) 0 else it }
    menuIndex = sel[(at + dir).mod(sel.size)]
}

fun Desk.menuRun() {
    val row = menuRows().getOrNull(menuIndex) ?: return
    if (row.header) return
    if (row.submenu) {
        row.action?.invoke()
    } else {
        hideMenu()
        row.action?.invoke()
    }
}

fun Desk.updateMenuQuery(q: String) {
    menuQuery = q
    menuIndex = menuSelectable().firstOrNull() ?: 0
}

/** The Omarchy hierarchical menu: clean top-level categories, zero shortcut clutter. */
private fun Desk.rootMenuRows(): List<MenuRow> = listOf(
    MenuRow("Apps", submenu = false) { toggleApps() },
    MenuRow("Style", submenu = true) { openMenuCategory("Style") },
    MenuRow("Capture", submenu = true) { openMenuCategory("Capture") },
    MenuRow("Windows", submenu = true) { openMenuCategory("Windows") },
    MenuRow("Setup", submenu = true) { openMenuCategory("Setup") },
    MenuRow("System", submenu = true) { openMenuCategory("System") },
)

private fun Desk.styleMenuRows(): List<MenuRow> = listOf(
    MenuRow("Theme: ${C.theme.name}") { showThemePicker() },
    MenuRow("Wallpaper") { cycleWallpaper() },
    MenuRow(liveWallpaperMenuLabel()) { toggleLiveWallpaper() },
    MenuRow("Bar background") { cycleBarBackground() },
    MenuRow("Bar position: ${barEdgeLabel()}") { cycleBarEdge() },
    MenuRow(if (barHidden) "Show the bar" else "Hide the bar") { toggleBar() },
    MenuRow("Dock: ${dockLabel()}") { cycleDock() },
    MenuRow(if (gapsEnabled) "Turn window gaps off" else "Turn window gaps on") { toggleGaps() },
    MenuRow(if (nightLight) "Turn night light off" else "Turn night light on") { toggleNightLight() },
    MenuRow("Interface size up") { stepScale(1) },
    MenuRow("Interface size down") { stepScale(-1) },
    MenuRow(if (fullscreenDesk) "Leave full screen desktop" else "Full screen desktop") { toggleFullscreenDesk() },
)

private fun Desk.captureMenuRows(): List<MenuRow> = listOf(
    MenuRow("Screenshot") { screenshot() },
    MenuRow("Region screenshot") { regionScreenshot() },
    MenuRow("Colour picker") { colourPicker() },
    MenuRow(if (recordingPath != null) "Stop recording" else "Record screen") { toggleRecording() },
)

private fun Desk.windowsMenuRows(): List<MenuRow> = listOf(
    MenuRow("Overview") { toggleOverview() },
    MenuRow("Next layout") { cycleLayout() },
    MenuRow("Previous layout") { cycleLayout(back = true) },
    MenuRow("Float / tile") { toggleFloating() },
    MenuRow("Pop out (all workspaces)") { toggleSticky() },
    MenuRow("Group / ungroup") { toggleGroup() },
    MenuRow("Move out of group") { ungroup() },
    MenuRow("Scratchpad") { toggleScratchpad() },
    MenuRow("Send to scratchpad") { sendToScratchpad() },
    MenuRow("Full screen") { if (fullscreenId != -1) exitFullscreen() else focusedTask()?.let { toggleFullscreen(it) } },
    MenuRow("Send window to phone") { focusedTask()?.let(::moveToPhone) },
    MenuRow("Bring window from phone", submenu = true) { openPhonePicker() },
    MenuRow("Move window to next display") { moveToNextDisplay() },
    MenuRow("Close window") { focusedTask()?.let { close(it) } },
)

private fun Desk.setupMenuRows(): List<MenuRow> = listOf(
    MenuRow("Omadesk settings") { openSettings() },
    MenuRow("Keyboard shortcuts") { toggleHelp() },
    MenuRow("Reset bar layout") { resetBarOrder() },
    MenuRow("Setup guide") {
        svc.startActivity(Intent(svc, MainActivity::class.java).putExtra("guide", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    },
)

private fun Desk.systemMenuRows(): List<MenuRow> = listOf(
    MenuRow("Quick settings") { toggleQuick() },
    MenuRow("Clipboard history") { toggleClipboard() },
    MenuRow("Console") { toggleQuake() },
    MenuRow("Terminal") { openTermuxTerminal() },
    MenuRow("CLI launcher", submenu = true) { openMenuCategory("CLI launcher") },
    MenuRow("Lock screen") { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) },
    MenuRow("Power menu") { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG) },
)

/** Open the menu straight on its CLI-launcher category (Super+Ctrl+Enter, launcher rows). */
fun Desk.openHarnessMenu() {
    hideQuake()
    if (!menuOpen) showMenu()
    if (menuOpen) openMenuCategory("CLI launcher")
}

/**
 * The CLI-launcher category: a plain fixed list of common commands, each opening Termux on the
 * desk. No installer, no availability check, no cached state: the tools are the user's Termux
 * install, and Settings → Termux holds the Auto-launch option.
 */
private fun Desk.harnessMenuRows(): List<MenuRow> {
    val rows = ArrayList<MenuRow>()
    rows += MenuRow("CLI LAUNCHER", header = true)
    rows += MenuRow("Terminal") { openTermuxTerminal() }
    for (c in Search.CLI_COMMANDS) rows += MenuRow(c.name) { openHarness(c.command) }
    rows += MenuRow("MORE", header = true)
    rows += MenuRow("Termux settings…") { openSettings() }
    return rows
}

private fun Desk.allMenuLeafRows(): List<MenuRow> =
    listOf(MenuRow("All apps") { toggleApps() }) +
        styleMenuRows() + captureMenuRows() + windowsMenuRows() + setupMenuRows() + systemMenuRows()

fun Desk.showPopup(anchorX: Int, items: List<MenuItem>, fromBottom: Boolean = false) {
    if (stopped) return
    // A second right-click on the same icon dismisses at DOWN and reopens at UP: only close.
    val channel = if (fromBottom) OutsideChannel.POPUP_DOCK else OutsideChannel.POPUP_BAR
    if (consumeOutsideDismiss(channel, anchorX, 0, radius = 0)) { dismissPopup(); return }
    outsideGuard.clear()
    dismissPopup()
    hideTip()
    val w = OverlayWindow(this, focusable = false, onOutside = { outsideDismiss(channel, anchorX, 0) { dismissPopup() } }) {
        PopupContent(items) { dismissPopup() }
    }
    val gravity = if (fromBottom) Gravity.TOP or Gravity.LEFT else barGravity(Gravity.LEFT)
    // Dock callers pass screen-absolute x; bar callers pass x within the inset taskbar window.
    val x = if (fromBottom) {
        anchorX.coerceIn(screen.left + dp(8), maxOf(screen.left + dp(8), screen.right - dp(260)))
    } else {
        screen.left + anchorX.coerceIn(dp(8), maxOf(dp(8), screen.width() - dp(260)))
    }
    // A dock menu opens above the dock; bar menus open just past the bar's edge.
    val y = if (fromBottom) {
        (screen.bottom - dp(66) - dp(42) * items.size - dp(12) - (if (barTop) 0 else barH))
            .coerceAtLeast(screen.top + dp(8))
    } else if (barTop) {
        topInset(dp(8))
    } else {
        barH + dp(8) + systemBarInsets.bottom
    }
    w.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, gravity, x, y)
    popup = w.takeIf { it.showing }
}

fun Desk.dismissPopup() {
    popup?.hide()
    popup = null
}

// ---- Alt+Tab ----

/** Step Alt+Tab switcher and auto-commit after brief pause (for phone-triggered taps). */
fun Desk.switchNextAutoCommit(reverse: Boolean = false) {
    switchNext(reverse)
    ui.removeCallbacks(autoCommitSwitch)
    if (switcherOpen) ui.postDelayed(autoCommitSwitch, 1100L)
}

fun Desk.switchNext(reverse: Boolean) {
    if (switcher.isEmpty()) {
        val list = tasks.filter { it.id !in groupHidden }.sortedBy { zOrder.indexOf(it.id) }
        if (list.isEmpty()) return
        switcher = list
        loadPreviews(list)
        switcherIndex = if (reverse) list.size - 1 else minOf(1, list.size - 1)
        switcherWin.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.CENTER, centerXOffset, centerYOffset)
    } else {
        val n = switcher.size
        switcherIndex = (switcherIndex + (if (reverse) -1 else 1) + n) % n
    }
}

fun Desk.switchCommit() {
    val t = switcher.getOrNull(switcherIndex)
    switchCancel()
    if (t != null) activate(t)
}

fun Desk.switchCancel() {
    ui.removeCallbacks(autoCommitSwitch)
    switcherWin.hide()
    switcher = emptyList()
}

// ---- help & theme picker ----

fun Desk.toggleHelp() = if (helpOpen) hideHelp() else showHelp()

fun Desk.showHelp() {
    if (stopped) return
    outsideGuard.clear()
    hideMenu(); hideQuick(); hideClipboard(); dismissPopup()
    helpWin.show(dp(640), minOf(dp(780), deskArea.height() - dp(40)), Gravity.CENTER, centerXOffset, centerYOffset)
    helpOpen = helpWin.showing
}

fun Desk.hideHelp() {
    helpWin.hide()
    helpOpen = false
}

fun Desk.toggleThemePicker() = if (themeOpen) hideThemePicker() else showThemePicker()

fun Desk.showThemePicker() {
    if (stopped) return
    outsideGuard.clear()
    dismissPopup(); hideQuick(); hideHelp(); hideMenu(); hideClipboard()
    themeWin.show(dp(640), minOf(dp(760), deskArea.height() - dp(40)), Gravity.CENTER, centerXOffset, centerYOffset)
    themeOpen = themeWin.showing
}

fun Desk.hideThemePicker() {
    themeWin.hide()
    themeOpen = false
}

// ---- bar, dock, theme, scale & config ----

fun Desk.cycleBarBackground() {
    barBackground = (barBackground + 1) % 3
    Prefs.barBackground = barBackground
}

fun Desk.barEdgeLabel() = if (barTop) "top" else "bottom"

/** Move the bar to [edge]: the taskbar, the desk area and everything anchored to the bar follow. */
fun Desk.applyBarEdge(edge: BarEdge) {
    if (barEdge != edge) {
        barEdge = edge
        Prefs.barEdge = edge
        if (!barHidden) { taskbar.hide(); showTaskbar() }
        hideQuick(); dismissPopup(); hideTip()
        // The dock and its reveal edge hang off the bar, so they move with it.
        if (dockVisible) { dockWin.hide(); dockVisible = false }
        if (dockEdge.showing) dockEdge.hide()
    }
    updateDesktop()
    updateDock()
}

fun Desk.cycleBarEdge() {
    applyBarEdge(if (barTop) BarEdge.BOTTOM else BarEdge.TOP)
    showOsd("Bar: ${barEdgeLabel()}", icon = Icon.Dock)
}

fun Desk.barWidgets(section: BarSection): List<BarWidget> = barOrder[section] ?: BarLayout.defaultOrder(section)

fun Desk.moveBarWidget(section: BarSection, from: Int, to: Int) {
    val next = BarLayout.move(barOrder, section, from, to)
    if (next == barOrder) return
    barOrder = next
    Prefs.barOrder = BarLayout.encode(next)
}

fun Desk.resetBarOrder() {
    barOrder = BarLayout.defaults()
    Prefs.barOrder = ""
    toast("Bar layout reset")
}

fun Desk.toggleGaps() {
    gapsEnabled = !gapsEnabled
    Prefs.gaps = gapsEnabled
    layoutNow()
}

/** Omarchy's "full screen desktop": hide the bar and drop the window gaps (and back). */
fun Desk.toggleFullscreenDesk() {
    fullscreenDesk = !fullscreenDesk
    if (barHidden != fullscreenDesk) toggleBar()
    if (gapsEnabled == fullscreenDesk) toggleGaps()
    updateDock()
}

fun Desk.toggleBar() {
    barHidden = !barHidden
    if (barHidden) taskbar.hide() else showTaskbar()
    requestLayout()
    updateDock()
    updateDesktop()
}

fun Desk.dockLabel() = when (dockMode) {
    Prefs.DOCK_ALWAYS -> "always visible"
    Prefs.DOCK_OFF -> "off"
    else -> "auto-hide"
}

fun Desk.cycleDock() {
    applyDockMode((dockMode + 1) % 3)
    showOsd("Dock: ${dockLabel()}", icon = Icon.Dock)
}

fun Desk.applyDockMode(mode: Int) {
    dockMode = mode.coerceIn(Prefs.DOCK_AUTO, Prefs.DOCK_OFF)
    Prefs.dockMode = dockMode
    dockRevealed = false
    updateDock()
}

/** Re-read the settings an imported configuration changed (Settings → Configuration), without a restart. */
fun Desk.applyConfig() {
    if (stopped) return
    C.applyTo(Prefs.themeName, svc)
    decor.reloadWallpaper()
    barBackground = Prefs.barBackground
    barOrder = BarLayout.parse(Prefs.barOrder)
    applyBarEdge(Prefs.barEdge)
    wsRatio.clear()
    applyDockDnd()
    entries = computeEntries()
    if (gapsEnabled != Prefs.gaps) toggleGaps()
    if (nightLight != Prefs.nightLight) applyNightLight()
    if (workspace > Prefs.wsCount) switchWorkspace(Prefs.wsCount)
    applyDockMode(Prefs.dockMode)
    setTiling(Prefs.tiling)
    layoutNow()
    applyScale()
}

/** The bottom edge was reached (hover, or a tap on a touch screen): bring the dock in. */
fun Desk.revealDock(on: Boolean) {
    ui.removeCallbacks(hideDock)
    if (on) {
        dockRevealed = true
        updateDock()
        // A tap, or a pointer that never sends a hover exit, must not pin it forever.
        ui.postDelayed(hideDock, 4000)
    } else {
        if (!dockRevealed) return
        dockRevealed = false
        updateDock()
    }
}

/** A hovered dock keeps itself out while the pointer rests on it, even without new motion events. */
fun Desk.keepDock() {
    if (!dockRevealed) return
    ui.removeCallbacks(hideDock)
    ui.postDelayed(hideDock, 4000)
}

/**
 * Auto-hide: the dock is out of the way as soon as the workspace has a window, and the bottom edge
 * brings it back. With an empty workspace (or "always") it stays. Full screen has no dock at all.
 */
internal fun Desk.updateDock() {
    val blocked = fullscreenId != -1 || fullscreenDesk
    val want = !blocked && when (dockMode) {
        Prefs.DOCK_ALWAYS -> true
        Prefs.DOCK_OFF -> false
        else -> dockRevealed || !workspaceHasWindows(workspace)
    }
    val dockGravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
    val dockX = centerXOffset
    val dockY = systemBarInsets.bottom + (if (barTop) 0 else barH)
    if (want != dockVisible) {
        dockVisible = want
        if (want) {
            dockWin.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, dockGravity, dockX, dockY)
        } else {
            hideTip()
            dockWin.hide()
        }
    } else if (want && dockWin.showing) {
        dockWin.layout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, dockGravity, dockX, dockY)
    }
    val edge = dockMode == Prefs.DOCK_AUTO && !want && !blocked
    val edgeGravity = Gravity.BOTTOM or Gravity.LEFT
    val edgeY = systemBarInsets.bottom + (if (barTop) 0 else barH)
    if (edge) {
        if (!dockEdge.showing) dockEdge.show(screen.width(), dp(3), edgeGravity, screen.left, edgeY)
        else dockEdge.layout(screen.width(), dp(3), edgeGravity, screen.left, edgeY)
    } else if (dockEdge.showing) {
        dockEdge.hide()
    }
}

// ---- desktop menu ----
//
// The desktop layer is an accessibility overlay, so the system stacks it above every app window:
// a full-screen touchable layer would swallow each click meant for a window. It therefore covers
// the desk only while the workspace is empty, and moves off screen as soon as any window is open.
// Super+Alt+D opens the desktop menu from anywhere.

internal fun Desk.updateDesktop() {
    if (!desktopWin.showing) return
    val rects = windowRects()
    val clear = fullscreenId == -1 && rects.isEmpty()
    val area = deskArea
    if (clear) {
        desktopWin.layout(area.width(), area.height(), Gravity.TOP or Gravity.LEFT, area.left, area.top)
    } else {
        desktopWin.layout(1, 1, Gravity.TOP or Gravity.LEFT, -2, area.top)
    }
}

/** The rectangles of windows really on this monitor: from the helper, or from accessibility when it is offline. */
private fun Desk.windowRects(): List<Rect> {
    if (helper) {
        return tasks.filter { it.visible && it.id !in minimized && it.bounds.top < displayBounds.height() }.map { Rect(it.bounds) }
    }
    return try {
        svc.windowsOnAllDisplays.get(id).orEmpty().mapNotNull { w ->
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
            val pkg = w.root?.packageName?.toString()
            // A window whose owner cannot be read counts as occupied: never risk a click.
            if (pkg != null && (pkg == ctx.packageName || isHome(pkg))) null else Rect().also { w.getBoundsInScreen(it) }
        }
    } catch (e: Exception) {
        emptyList()
    }
}

fun Desk.toggleDesktopMenu() {
    if (popup != null) dismissPopup() else showDesktopMenu(screen.left + dp(16), deskArea.top + dp(8))
}

/** Right-click on the wallpaper: the desktop menu, every entry an action the desk already has. */
fun Desk.showDesktopMenu(x: Int, y: Int) {
    hideQuick()
    hideHelp()
    hideMenu()
    popupAt(x, y, listOf(
        MenuItem("Menu") { toggleMenu() },
        MenuItem("All apps") { toggleApps() },
        MenuItem("Theme: ${C.theme.name}") { cycleTheme() },
        MenuItem("Wallpaper") { cycleWallpaper() },
        MenuItem(liveWallpaperMenuLabel()) { toggleLiveWallpaper() },
        MenuItem(if (gapsEnabled) "Turn window gaps off" else "Turn window gaps on") { toggleGaps() },
        MenuItem("Dock: ${dockLabel()}") { cycleDock() },
        MenuItem(if (tilingEnabled) "Turn tiling off" else "Turn tiling on") {
            setTiling(!tilingEnabled)
            toast(if (tilingEnabled) "Tiling on" else "Tiling off")
        },
        MenuItem("Omadesk settings") { openSettings() },
        MenuItem("Bring a window from the phone") { openPhonePicker() },
    ))
}

/** Omadesk's own settings, on the phone: MainActivity is the phone's screen, not a desk window. */
fun Desk.openSettings() {
    try {
        svc.startActivity(Intent(svc, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        toast("Could not open settings")
    }
}

fun Desk.appInfo(pkg: String) {
    try {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        svc.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        toast("No app info for that app")
    }
}

/** A context menu at a point on the desk, shared by the desktop, icon and window menus. */
internal fun Desk.popupAt(x: Int, y: Int, items: List<MenuItem>) {
    if (stopped) return
    // Same-point right-click toggles the context menu: close instead of flickering it back open.
    if (consumeOutsideDismiss(OutsideChannel.POPUP_AT, x, y, radius = dp(24))) { dismissPopup(); return }
    outsideGuard.clear()
    dismissPopup()
    hideTip()
    val w = OverlayWindow(this, focusable = false, onOutside = { outsideDismiss(OutsideChannel.POPUP_AT, x, y) { dismissPopup() } }) { PopupContent(items) { dismissPopup() } }
    val px = x.coerceIn(screen.left + dp(8), maxOf(screen.left + dp(8), screen.right - dp(260)))
    val py = y.coerceIn(screen.top + dp(8), maxOf(screen.top + dp(8), deskArea.bottom - dp(44) * items.size - dp(24)))
    w.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT, px, py)
    popup = w.takeIf { it.showing }
}

fun Desk.cycleTheme() {
    val ids = Themes.all.map { it.id } + Themes.DYNAMIC
    applyTheme(ids[(ids.indexOf(C.theme.id) + 1).mod(ids.size)])
}

/** Switch the theme from anywhere on the desk (the cycle key, the theme picker) with one OSD. */
fun Desk.applyTheme(id: String) {
    C.applyTo(id, svc)
    decor.reloadWallpaper()
    showOsd("Theme: ${C.theme.name}")
}

fun Desk.cycleWallpaper() {
    if (!Wallpaper.photo.exists()) { toast("Pick a photo in Settings"); return }
    Prefs.wallpaper = if (Prefs.wallpaper == -1) 0 else -1
    decor.reloadWallpaper()
    toast(if (Prefs.wallpaper == -1) "Wallpaper: your photo" else "Wallpaper: the theme")
}

private fun liveWallpaperStyleLabel(photo: Boolean): String =
    if (photo) "Photo drift" else LiveStyle.parse(Prefs.liveStyle).label

private fun Desk.liveWallpaperMenuLabel(): String =
    if (!Prefs.liveWallpaper) "Live wallpaper: off"
    else if (Prefs.reduceMotion) "Live wallpaper: paused (Reduce motion)"
    else "Live wallpaper: ${liveWallpaperStyleLabel(Prefs.wallpaper == -1 && Wallpaper.photo.exists())}"

fun Desk.toggleLiveWallpaper() {
    Prefs.liveWallpaper = !Prefs.liveWallpaper
    decor.reloadWallpaper()
    val on = Prefs.liveWallpaper
    val label = if (!on) "Live wallpaper: off" else if (Prefs.reduceMotion) "Live wallpaper: paused (Reduce motion)" else "Live wallpaper: ${liveWallpaperStyleLabel(Prefs.wallpaper == -1 && Wallpaper.photo.exists())}"
    toast(label)
}

fun Desk.stepScale(dir: Int) {
    val steps = listOf(85, 100, 115, 130, 150)
    val i = steps.indexOf(Prefs.scale).let { if (it < 0) 1 else it }
    val next = steps[(i + dir).coerceIn(0, steps.size - 1)]
    if (next == Prefs.scale) return
    Prefs.scale = next
    showOsd("Interface size: $next%", level = (next - 70) / 130f)
    applyScale()
}

/**
 * Apply the chosen interface size as a density override on this display. Our own overlays are built for the
 * density they were created at, so the desk is rebuilt once when it actually changes.
 */
fun Desk.applyScale() {
    if (stopped || scaleBusy) return
    scaleBusy = true
    ShellClient.request("density", id) { out ->
        if (stopped) { scaleBusy = false; return@request }
        val v = out?.split(' ')?.mapNotNull { it.toIntOrNull() }
        if (v == null || v.size != 2) { scaleBusy = false; return@request }
        val (native, current) = v
        val want = (native * Prefs.scale.coerceIn(70, 200) / 100).coerceIn(96, 640)
        if (abs(current - want) <= 1) { scaleBusy = false; return@request }
        ShellClient.request("density", id, if (want == native) 0 else want) { r ->
            if (stopped) { scaleBusy = false; return@request }
            // Rebuild only if the change really happened; otherwise we would loop.
            val now = r?.split(' ')?.getOrNull(1)?.toIntOrNull()
            if (now != null && abs(now - want) <= 1) {
                ui.postDelayed({ if (!stopped) svc.restartDesk() }, 700)
            } else {
                scaleBusy = false
            }
        }
    }
}
