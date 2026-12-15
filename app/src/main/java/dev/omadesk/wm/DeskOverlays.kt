package dev.omadesk.wm

import android.content.ClipData
import android.graphics.Bitmap
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import dev.omadesk.Notif
import dev.omadesk.Notifs
import dev.omadesk.config.Prefs
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task
import dev.omadesk.ui.C
import dev.omadesk.ui.Icon
import dev.omadesk.ui.Osd
import dev.omadesk.ui.OsdContent
import dev.omadesk.ui.TipContent

// ---- overview ----

fun Desk.toggleOverview() = if (overviewOpen) hideOverview() else showOverview()

fun Desk.showOverview() {
    if (stopped || overviewOpen) return
    dismissPopup(); hideMenu(); hideQuick(); hideHelp(); hideClipboard(); hideTip(); switchCancel()
    overviewWin.show(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        Gravity.TOP or Gravity.LEFT, 0, 0,
    )
    if (!overviewWin.showing) return
    overviewOpen = true
    overviewBatches = 0
    refreshOverview()
}

fun Desk.hideOverview() {
    if (!overviewOpen) return
    ui.removeCallbacks(captureOverview)
    overviewDragCancel()
    overviewWin.hide()
    overviewOpen = false
    overviewItems = emptyList()
}

/** Rebuild the grid for the current workspace: after a switch the old cards and shots are stale. */
internal fun Desk.refreshOverview() {
    overviewDragCancel()
    val list = overviewTasks()
    overviewItems = list.map { OverviewItem(it) }
    overviewIndex = list.indexOfFirst { it.id == topId }.coerceAtLeast(0)
    scheduleOverviewCapture()
}

/**
 * Thumbnails come in batches of at most 12 (the [captureOverviewShots] budget), captured on a delay
 * so the surfaces have settled. One batch per open plus one per workspace switch, capped at
 * [overviewBatchCap]: a wheel through many workspaces stays cheap, and past the cap the cells keep
 * their app icon and title.
 */
private fun Desk.scheduleOverviewCapture() {
    ui.removeCallbacks(captureOverview)
    ui.postDelayed(captureOverview, 180)
}

/** Wheel or Super+Tab in the overview: step workspaces, wrapping, and stay open. */
fun Desk.overviewWorkspaceStep(dir: Int) {
    if (wsCount < 2) return
    switchWorkspace((workspace - 1 + dir).mod(wsCount) + 1)
}

/** The windows the overview offers: this workspace's, sticky ones and the scratchpad included, in tile order. */
private fun Desk.overviewTasks(): List<Task> {
    val order = wsOrder[workspace] ?: emptyList()
    return tasks.filter { (workspaceOf(it) == workspace || it.id in sticky || it.id == scratchpadId) && it.id !in groupHidden }
        .sortedBy { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
}

internal fun Desk.captureOverviewShots() {
    if (stopped || !helper || overviewBatches >= overviewBatchCap || overviewItems.isEmpty()) return
    overviewBatches++
    // The thumbnail budget: past this the cells keep the icon and title.
    for (item in overviewItems.take(12)) {
        // Decor owns a window while it moves it: its snapshot would be half a frame.
        if (decor.owns(item.task.id)) continue
        ShellClient.snapshot(item.task.id) { bmp ->
            if (stopped || !overviewOpen || bmp == null) return@snapshot
            val shot = downscale(bmp).asImageBitmap()
            overviewItems = overviewItems.map { if (it.task.id == item.task.id) it.copy(shot = shot) else it }
        }
    }
}

/**
 * A smaller copy for the grid. The helper hands back hardware bitmaps, which cannot be drawn on a
 * software canvas, so the rescale is best effort: the cell scales whatever comes back anyway.
 */
private fun Desk.downscale(b: Bitmap): Bitmap {
    val max = dp(320)
    if (b.width <= max) return b
    val h = (b.height.toLong() * max / b.width).toInt().coerceAtLeast(1)
    return try {
        Bitmap.createScaledBitmap(b, max, h, true)
    } catch (_: Exception) {
        b
    }
}

fun Desk.overviewCols(): Int = when {
    overviewItems.size <= 1 -> 1
    overviewItems.size <= 4 -> 2
    overviewItems.size <= 9 -> 3
    else -> 4
}

fun Desk.overviewMove(dx: Int, dy: Int) {
    if (overviewItems.isEmpty()) return
    val step = if (dx != 0) dx else dy * overviewCols()
    overviewIndex = (overviewIndex + step).coerceIn(0, overviewItems.size - 1)
}

fun Desk.overviewFocusSelected() {
    overviewItems.getOrNull(overviewIndex)?.let { overviewActivate(it.task) }
}

fun Desk.overviewCloseSelected() {
    overviewItems.getOrNull(overviewIndex)?.let { overviewClose(it.task) }
}

fun Desk.overviewActivate(t: Task) {
    if (tasks.none { it.id == t.id }) { removeOverview(t.id); return }
    hideOverview()
    activate(t)
}

fun Desk.overviewClose(t: Task) {
    removeOverview(t.id)
    close(t)
}

private fun Desk.removeOverview(id: Int) {
    overviewItems = overviewItems.filterNot { it.task.id == id }
    overviewIndex = overviewIndex.coerceIn(0, maxOf(0, overviewItems.size - 1))
}

/**
 * A strip click switches in place: [switchWorkspace] rebuilds the grid for the new workspace, so
 * the overview stays up like it does for a wheel step.
 */
fun Desk.overviewToWorkspace(n: Int) = switchWorkspace(n)

fun Desk.overviewDragStart(item: OverviewItem) {
    overviewDrag = item
    overviewDropWs = 0
}

fun Desk.overviewDragTo(at: Offset, target: Int) {
    overviewDragAt = at
    overviewDropWs = target
}

/** A drop keeps the overview open: the card leaves the grid, so no new thumbnail batch is needed. */
fun Desk.overviewDrop() {
    val item = overviewDrag
    val target = overviewDropWs
    overviewDragCancel()
    if (item == null || target == 0 || target == workspace || tasks.none { it.id == item.task.id }) return
    // Sticky and scratchpad windows follow every workspace: moving them would only change their home.
    if (item.task.id in sticky || item.task.id == scratchpadId) return
    moveToWorkspace(target, follow = false, task = item.task)
    removeOverview(item.task.id)
}

fun Desk.overviewDragCancel() {
    overviewDrag = null
    overviewDropWs = 0
}

// ---- Quake console ----

fun Desk.toggleQuake() = if (quakeOpen) hideQuake() else showQuake()

fun Desk.showQuake() {
    if (stopped) return
    dismissPopup(); hideMenu(); hideQuick(); hideHelp(); hideThemePicker(); hideOverview(); hideClipboard(); switchCancel()
    val topY = if (barTop && !barHidden) barH else 0
    quakeWin.show(
        WindowManager.LayoutParams.MATCH_PARENT, (screen.height() * 0.45f).toInt(),
        Gravity.TOP, 0, topY,
    )
    quakeOpen = quakeWin.showing
}

fun Desk.hideQuake() {
    quakeWin.hide()
    quakeOpen = false
}

fun Desk.updateQuakeInput(s: String) {
    quakeInput = s
    quakeHistoryIndex = -1
}

/** Up (-1) and down (1) through the persisted commands; past the newest is an empty line. */
fun Desk.quakeHistory(dir: Int) {
    val h = Prefs.shellHistory
    if (h.isEmpty()) return
    val i = if (quakeHistoryIndex < 0) {
        if (dir > 0) return
        h.size - 1
    } else {
        (quakeHistoryIndex + dir).let { if (it >= h.size) -1 else it.coerceAtLeast(-1) }
    }
    quakeHistoryIndex = i
    quakeInput = if (i < 0) "" else h[i]
}

fun Desk.quakeClear() {
    quakeLines = emptyList()
}

/** Runs the typed command through the helper as the shell user; nothing runs on its own. */
fun Desk.quakeSubmit() {
    if (quakeRunning) return
    val cmd = quakeInput.replace('\n', ' ').trim()
    if (cmd.isEmpty()) return
    quakeInput = ""
    quakeHistoryIndex = -1
    val h = Prefs.shellHistory
    if (h.lastOrNull() != cmd) Prefs.shellHistory = (h + cmd).takeLast(Desk.QUAKE_HISTORY)
    if (cmd == "clear") { quakeClear(); return }
    quakeAppend(listOf(QuakeLine("$ $cmd", QuakeKind.Input)))
    if (!ShellClient.connected) {
        quakeAppend(listOf(QuakeLine("helper offline: no shell is connected", QuakeKind.Error)))
        return
    }
    quakeRunning = true
    ShellClient.request("sh", cmd) { out ->
        if (stopped) return@request
        quakeRunning = false
        if (out == null) quakeAppend(listOf(QuakeLine("error: the helper did not answer", QuakeKind.Error)))
        else if (out.isNotEmpty()) quakeAppend(out.split('\n').map { QuakeLine(it.take(Desk.QUAKE_MAX_LINE), QuakeKind.Output) })
    }
}

/** Keep only the tail: a chatty command must not grow the console's memory without bound. */
private fun Desk.quakeAppend(lines: List<QuakeLine>) {
    quakeLines = (quakeLines + lines).takeLast(Desk.QUAKE_MAX_LINES)
}

// ---- notifications ----

fun Desk.showCall(n: Notif) {
    if (!Prefs.notifications || stopped) return
    ui.post {
        if (stopped) return@post
        callNotif = n
        callWin.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, topInset(dp(12)))
        if (!callWin.showing) callNotif = null
    }
}

/** Takes the banner down, unless [key] names a different call than the one on screen (the newest wins). */
fun Desk.hideCall(key: String? = null) {
    if (stopped) return
    if (key != null && callNotif?.key != key) return
    ui.post {
        if (stopped) return@post
        if (key != null && callNotif?.key != key) return@post
        callWin.hide()
        callNotif = null
    }
}

fun Desk.callAction(a: Notif.Action) {
    if (!Notifs.send(svc, a.intent, id)) toast("The call app did not answer")
}

/** A banner without actions opens the call app itself, without cancelling the call notification. */
fun Desk.openCall(n: Notif) {
    hideCall(n.key)
    if (!Notifs.open(svc, n, id)) launch(n.pkg)
    svc.scheduleRefresh(200)
}

fun Desk.showNotification(n: Notif) {
    if (!Prefs.notifications || stopped) return
    ui.post {
        if (stopped) return@post
        toastNotif = n
        notifWin.show(dp(380), WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.RIGHT, dp(16), topInset(dp(16)))
        if (!notifWin.showing) { toastNotif = null; return@post }
        ui.removeCallbacks(hideNotif)
        ui.postDelayed(hideNotif, 5500)
    }
}

fun Desk.dismissNotifToast() {
    ui.removeCallbacks(hideNotif)
    hideNotif.run()
}

fun Desk.openNotification(n: Notif) {
    dismissNotifToast()
    hideQuick()
    if (!Notifs.open(svc, n, id)) launch(n.pkg)
    Notifs.dismiss(n)
    svc.scheduleRefresh(200)
}

// ---- window previews ----

/** Fetch fresh pictures of the given windows for the switcher and taskbar hover cards. */
internal fun Desk.loadPreviews(list: List<Task>) {
    for (t in list) ShellClient.snapshot(t.id) { bmp ->
        if (stopped) { bmp?.recycle(); return@snapshot }
        if (bmp != null) previews = previews + (t.id to bmp.asImageBitmap())
    }
}

internal fun Desk.prunePreviews(ids: Set<Int>) {
    if (previews.keys.all { it in ids }) return
    previews = previews.filterKeys { it in ids }
}

fun Desk.toggleNightLight() {
    Prefs.nightLight = !nightLight
    applyNightLight()
    showOsd(if (nightLight) "Night light on" else "Night light off", icon = Icon.Moon)
}

/** Show or drop the monitor's warm tint. The overlay is built on this desk's display context, never the phone. */
internal fun Desk.applyNightLight() {
    nightLight = Prefs.nightLight
    if (nightLight) {
        nightWin.show(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            Gravity.TOP or Gravity.LEFT, 0, 0,
        )
    } else {
        nightWin.hide()
    }
}

fun Desk.toggleQuick() {
    if (quickOpen) {
        hideQuick()
        return
    }
    if (stopped) return
    dismissPopup(); hideMenu(); hideHelp(); hideClipboard()
    quickWin.show(dp(340), WindowManager.LayoutParams.WRAP_CONTENT, barGravity(Gravity.RIGHT), dp(12), barH + dp(12))
    quickOpen = quickWin.showing
}

fun Desk.hideQuick() {
    quickWin.hide()
    quickOpen = false
}

// ---- clipboard ----

fun Desk.toggleClipboard() = if (clipboardOpen) hideClipboard() else showClipboard()

fun Desk.showClipboard() {
    if (stopped || clipboardOpen) return
    dismissPopup(); hideQuick(); hideHelp(); hideMenu(); hideQuake(); hideThemePicker(); hideOverview(); switchCancel()
    clipIndex = 0
    clipboardWin.show(dp(480), minOf(dp(560), deskArea.height() - dp(40)), Gravity.CENTER, 0, 0)
    if (!clipboardWin.showing) return
    clipboardOpen = true
    if (!clipboardListening) {
        try {
            clipboard.addPrimaryClipChangedListener(clipListener)
            clipboardListening = true
        } catch (_: Exception) {}
    }
    // The window takes focus a moment after it is added, and Android shares the clipboard with the
    // focused app only.
    ui.postDelayed({ if (!stopped && clipboardOpen) captureClipboard() }, 150)
    ui.removeCallbacks(clipPoll)
    ui.post(clipPoll)
}

fun Desk.hideClipboard() {
    ui.removeCallbacks(clipPoll)
    clipboardWin.hide()
    clipboardOpen = false
    if (clipboardListening) {
        try {
            clipboard.removePrimaryClipChangedListener(clipListener)
            clipboardListening = false
        } catch (_: Exception) {}
    }
}

/** Remember text from either source, newest first; an unchanged clipboard leaves the list (and the selection) alone. */
internal fun Desk.rememberClip(text: String) {
    if (text.isEmpty() || clipHistory.firstOrNull() == text) return
    clipHistory = (listOf(text) + clipHistory.filter { it != text }).take(Desk.MAX_CLIP)
    clipIndex = 0
}

/** The clipboard's text, or null when Android does not hand it over (no focus, or no text item). */
private fun Desk.readClipboard(): String? {
    return try {
        val clip = clipboard.primaryClip ?: return null
        (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }
            .joinToString("\n").ifEmpty { null }
    } catch (_: Exception) {
        null
    }
}

/** Remember the clipboard's text, newest first. In memory only: clipboard text can be passwords. */
fun Desk.captureClipboard() {
    val text = readClipboard()
    // Android 10+ hides the clipboard from apps without focus: "unavailable" is the expected answer
    // whenever no Omadesk overlay has it, and what a device check should look for.
    Log.i("Omadesk", "clipboard capture: ${text?.let { "${it.length} chars" } ?: "unavailable"}")
    if (text != null) rememberClip(text)
}

fun Desk.clipMove(dir: Int) {
    if (clipHistory.isEmpty()) return
    clipIndex = (clipIndex + dir).mod(clipHistory.size)
}

fun Desk.clipDelete(index: Int = clipIndex) {
    if (index !in clipHistory.indices) return
    clipHistory = clipHistory.filterIndexed { i, _ -> i != index }
    clipIndex = clipIndex.coerceAtMost(clipHistory.size - 1).coerceAtLeast(0)
}

fun Desk.clipClear() {
    clipHistory = emptyList()
    clipIndex = 0
}

/** Paste an entry: it becomes the clipboard, then the app gets Ctrl+V (an accessibility paste without the helper). */
fun Desk.clipPaste(index: Int = clipIndex) {
    val text = clipHistory.getOrNull(index) ?: return
    hideClipboard()
    try { clipboard.setPrimaryClip(ClipData.newPlainText("Omadesk", text)) } catch (_: Exception) {}
    if (helper) sendKey(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON) else svc.pasteOn(id, text)
}

/** Send a Ctrl shortcut to the focused app; an open clipboard panel would take the keys itself. */
internal fun Desk.ctrlKey(code: Int) {
    hideClipboard()
    sendKey(code, KeyEvent.META_CTRL_ON)
}

// ---- toast, OSD & tooltip ----

fun Desk.toast(text: String) {
    if (stopped) return
    toastText = text
    toastWin.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, topInset(dp(12)))
    ui.removeCallbacks(hideToast)
    ui.postDelayed(hideToast, 2200)
}

/**
 * Flash a state change in the OSD. A second call replaces the pill and restarts its timer, so a burst
 * of changes (Super+3, Super+L) never leaves stale content behind. An [action] makes the pill
 * clickable and keeps it up longer: it is the one-time hint's way to offer a rule.
 */
fun Desk.showOsd(
    text: String, icon: Icon? = null, badge: String? = null, level: Float? = null, tint: Color = C.accent,
    action: String? = null, onAction: (() -> Unit)? = null,
) {
    if (stopped) return
    osd = Osd(text, icon, badge, level, tint, action)
    osdAction = onAction
    val touchable = action != null
    if (osdWin == null || osdTouchable != touchable) {
        osdWin?.hide()
        osdWin = OverlayWindow(this, focusable = false, touchable = touchable) { OsdContent(osd) { runOsdAction() } }
        osdTouchable = touchable
    }
    // Bottom centre, clear of the dock and of a bottom bar: the top of the monitor belongs to the
    // bar, toasts and notification banners, and the bottom is where a media/volume-style OSD is expected.
    osdWin?.show(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(72) + if (barTop) 0 else barH,
    )
    ui.removeCallbacks(hideOsd)
    ui.postDelayed(hideOsd, if (action != null) Desk.OSD_ACTION_MS else Desk.OSD_MS)
}

private fun Desk.runOsdAction() {
    val action = osdAction ?: return
    ui.removeCallbacks(hideOsd)
    hideOsd.run()
    action()
}

fun Desk.showTip(anchorX: Int, text: String, pkg: String? = null, fromBottom: Boolean = false) {
    if (stopped) return
    hideTip()
    if (popup != null || menuOpen || appsOpen) return
    tipText = text
    val t = pkg?.let { p -> tasks.filter { it.pkg == p }.minByOrNull { zOrder.indexOf(it.id) } }
    tipTask = t?.id ?: -1
    if (t != null) loadPreviews(listOf(t))
    val w = OverlayWindow(this, focusable = false, touchable = false) { TipContent(tipText, previews[tipTask]) }
    if (fromBottom) {
        // Just above the dock, which sits above a bottom bar.
        w.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(62) + if (barTop) 0 else barH)
    } else {
        w.show(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, barGravity(Gravity.LEFT), maxOf(dp(4), anchorX - dp(8)), barH + dp(6))
    }
    tipWin = w
}

fun Desk.hideTip() {
    tipWin?.hide()
    tipWin = null
}
