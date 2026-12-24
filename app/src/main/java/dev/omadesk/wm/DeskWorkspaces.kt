package dev.omadesk.wm

import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import dev.omadesk.config.Apps
import dev.omadesk.config.FloatMode
import dev.omadesk.config.Prefs
import dev.omadesk.config.Rules
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task
import dev.omadesk.ui.Icon
import kotlin.math.abs

/**
 * The system's own navigation buttons sit on top of apps at the bottom of the monitor (our taskbar normally
 * covers them). The only way to remove them is the phone-wide switch to gesture navigation with the gesture
 * line hidden, so full screen flips that on and puts the previous values back afterwards.
 */
internal fun Desk.hideSystemNav(hide: Boolean) {
    if (hide) {
        if (Prefs.navSaved.isNotEmpty()) return
        ShellClient.request("sh", "settings get global force_fsg_nav_bar; settings get global hide_gesture_line") { r ->
            if (stopped) return@request
            val v = r?.lines()?.map { it.trim().let { x -> if (x == "1") "1" else "0" } } ?: return@request
            if (fullscreenId == -1) return@request
            Prefs.navSaved = v.getOrElse(0) { "0" } + "," + v.getOrElse(1) { "0" }
            ShellClient.request("sh", "settings put global force_fsg_nav_bar 1; settings put global hide_gesture_line 1")
        }
    } else {
        val saved = Prefs.navSaved.split(',')
        if (saved.size != 2) return
        Prefs.navSaved = ""
        ShellClient.request("sh", "settings put global force_fsg_nav_bar ${saved[0]}; settings put global hide_gesture_line ${saved[1]}")
    }
}

fun Desk.isFullscreen(taskId: Int) = taskId == fullscreenId

fun Desk.toggleFullscreen(t: Task) = if (fullscreenId == t.id) exitFullscreen() else enterFullscreen(t)

internal fun Desk.enterFullscreen(t: Task) {
    exitFullscreen()
    if (!helper) return
    rememberNormal(t, t.bounds)
    fullscreenId = t.id
    fullscreenSince = SystemClock.uptimeMillis()
    dismissPopup(); hideMenu(); hideQuick(); hideTip()
    taskbar.hide()
    minimized.remove(t.id)
    val full = Rect(screen)
    noteCommanded(t.id, full)
    ShellClient.request("resize", t.id, *rectArgs(full))
    ShellClient.request("focus", t.id)
    // A hair-thin strip along the top edge of the usable screen: pushing the pointer against it offers the way out.
    fsEdge.show(screen.width(), dp(2), Gravity.TOP or Gravity.LEFT, screen.left, screen.top)
    updateDock()
    hideSystemNav(true)
    toast("Full screen · Meta+F, F11 or the top edge to leave")
    svc.scheduleRefresh(60)
}

fun Desk.exitFullscreen() {
    val id = fullscreenId
    if (id == -1) return
    fullscreenId = -1
    hideSystemNav(false)
    fsEdge.hide()
    ui.removeCallbacks(hideFsPill)
    fsPill.hide()
    if (!barHidden) showTaskbar()
    updateDock()
    tasks.firstOrNull { it.id == id }?.let { t ->
        if (tilingEnabled && t.id !in floating) {
            restore.remove(id)
            layoutNow()
        } else {
            applyBounds(t, restore.remove(id) ?: fit(Prefs.bounds(t.pkg) ?: defaultBounds()))
        }
    }
    svc.scheduleRefresh(60)
}

fun Desk.offerFullscreenExit() {
    if (fullscreenId == -1) return
    fsPill.show(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        Gravity.TOP or Gravity.CENTER_HORIZONTAL, centerXOffset, screen.top + dp(10),
    )
    ui.removeCallbacks(hideFsPill)
    ui.postDelayed(hideFsPill, 2800)
}

fun Desk.workspaceOf(t: Task): Int = wsOf[t.id] ?: 1

fun Desk.workspaceHasWindows(ws: Int): Boolean =
    (wsOrder[ws] ?: emptyList()).any { id -> tasks.any { it.id == id } }

fun Desk.switchWorkspace(n: Int) {
    val target = n.coerceIn(1, wsCount)
    if (target == workspace) return
    if (fullscreenId != -1) exitFullscreen()
    focusedTask()?.let { wsFocus[workspace] = it.id }
    hideMenu(); hideQuick(); dismissPopup(); hideTip()
    for (t in tasks) if (workspaceOf(t) == workspace) parkWs(t)
    workspace = target
    Prefs.activeWorkspace = target
    // A group restores as one tile: only its active tab comes back, the rest stay parked.
    for (t in tasks) if (workspaceOf(t) == target && t.id !in groupHidden) unparkWs(t)
    layoutNow()
    val wanted = wsFocus[target]?.let { id -> tasks.firstOrNull { it.id == id } }
        ?: tasks.firstOrNull { workspaceOf(it) == target && it.id !in minimized && it.id !in groupHidden }
    if (wanted != null) ShellClient.request("focus", wanted.id)
    updateDock()
    updateDesktop()
    showOsd("Workspace", badge = "$target")
    svc.scheduleRefresh(80)
    if (overviewOpen) refreshOverview()
}

/** Keep windows on their workspace: hide the others, show this workspace's (unless the user minimized them). */
internal fun Desk.settleWorkspaces() {
    for (t in tasks) {
        if (t.id in sanitizing) continue
        val here = workspaceOf(t) == workspace
        if (!here && t.id !in wsParked && t.id !in minimized) parkWs(t)
        else if (here && t.id in wsParked && t.id !in groupHidden) unparkWs(t)
    }
}

fun Desk.moveToWorkspace(n: Int, follow: Boolean, task: Task? = null) {
    val t = task ?: focusedTask() ?: return
    val target = n.coerceIn(1, wsCount)
    val from = workspaceOf(t)
    if (target == from) return
    if (t.id == fullscreenId) exitFullscreen()
    if (t.id == maximizedId) maximizedId = -1
    forgetGroupMember(t.id)
    wsOrder[from]?.remove(t.id)
    wsOf[t.id] = target
    wsOrder.getOrPut(target) { ArrayList() }.add(t.id)
    Prefs.setWorkspace(t.pkg, target)
    if (follow) {
        switchWorkspace(target)
    } else {
        parkWs(t)
        layoutNow()
        val nextFocus = tasks.firstOrNull {
            it.id != t.id && workspaceOf(it) == from && it.id !in minimized && it.id !in wsParked && it.id !in groupHidden
        }
        if (nextFocus != null) ShellClient.request("focus", nextFocus.id)
        updateDock()
        updateDesktop()
        showOsd("Moved to workspace $target", badge = "$target")
        svc.scheduleRefresh(60)
    }
}

fun Desk.cycleLayout(back: Boolean = false) {
    val next = LayoutKind.next(LayoutKind.of(Prefs.wsLayout(workspace)), back)
    Prefs.setWsLayout(workspace, next.ordinal)
    layoutNow()
    showOsd("Layout: ${next.label}", icon = Icon.Layout)
}

/** Super+-/= in a tiled workspace moves the master split instead of resizing one window. */
fun Desk.adjustRatio(delta: Int) {
    val cur = wsRatio[workspace] ?: Prefs.wsRatio(workspace)
    val next = (cur + delta / 1000f).coerceIn(0.25f, 0.75f)
    wsRatio[workspace] = next
    Prefs.setWsRatio(workspace, next)
    layoutNow()
}

/** Omarchy's Super+O: pop a window out, floating and following every workspace. */
fun Desk.toggleSticky(t: Task? = null) {
    val w = t ?: focusedTask() ?: return
    if (w.id in groupOf) forgetGroupMember(w.id)
    if (w.id in sticky) {
        sticky.remove(w.id)
        toast("Unpinned")
    } else {
        sticky.add(w.id)
        if (w.id in wsParked) unparkWs(w)
        if (w.id !in floating) {
            floating.add(w.id)
            forceTiled.remove(w.id)
            place(w, fit(Rect(w.bounds)))
        }
        toast("Pinned to every workspace")
    }
}

fun Desk.toggleFloating(t: Task? = null) {
    val w = t ?: focusedTask() ?: return
    if (w.id == scratchpadId) { toast("The scratchpad window stays floating"); return }
    if (w.id in groupOf) forgetGroupMember(w.id)
    if (w.id in floating) {
        floating.remove(w.id)
        forceTiled.add(w.id)
        savedFloat[w.id] = Rect(w.bounds)
        layoutNow()
    } else {
        floating.add(w.id)
        forceTiled.remove(w.id)
        place(w, fit(Prefs.bounds(w.pkg) ?: defaultBounds()))
    }
    toast(if (w.id in floating) "Floating window" else "Tiled window")
}

// ---- scratchpad ----
//
// Omarchy's special workspace: one floating window that follows every workspace, hidden and shown
// as a whole through the same minimize/restore path as any other window.

/** 60% of the desk, centred: where a window lands when it is sent to the scratchpad. */
private fun Desk.scratchpadRect(): Rect {
    val wa = workArea
    val w = (wa.width() * 0.6f).toInt()
    val h = (wa.height() * 0.6f).toInt()
    val l = wa.left + (wa.width() - w) / 2
    val t = wa.top + (wa.height() - h) / 2
    return Rect(l, t, l + w, t + h)
}

fun Desk.toggleScratchpad() {
    val t = tasks.firstOrNull { it.id == scratchpadId }
    if (t == null) {
        // No placeholder window: an empty scratchpad is just a toast telling how to fill it.
        scratchpadId = -1
        toast("Scratchpad is empty. Send a window here with Super+Alt+S")
        return
    }
    if (t.id in minimized) showScratchpad(t, minimized[t.id] ?: Rect(t.bounds)) else minimize(t)
}

fun Desk.sendToScratchpad(t: Task? = null) {
    val w = t ?: focusedTask() ?: return
    if (fullscreenId == w.id) exitFullscreen()
    scratchpadId = w.id
    floating.add(w.id)
    forceTiled.remove(w.id)
    showScratchpad(w, scratchpadRect())
    requestLayout()
    toast("Sent to the scratchpad")
}

/** Put [t] on screen at [r] with a raw resize (like park/unpark), so the app keeps its remembered size. */
private fun Desk.showScratchpad(t: Task, r: Rect) {
    minimized.remove(t.id)
    wsParked.remove(t.id)
    savedWs.remove(t.id)
    // The resize is asynchronous: do not let refresh() take the old off-screen bounds for a minimize.
    unparkedAt[t.id] = SystemClock.uptimeMillis()
    val target = fit(r)
    noteCommanded(t.id, target)
    ShellClient.request("resize", t.id, *rectArgs(target))
    ShellClient.request("focus", t.id)
    svc.scheduleRefresh(60)
}

fun Desk.focusDir(dx: Int, dy: Int) {
    val cur = focusedTask() ?: return
    val next = neighbour(cur, dx, dy) ?: return
    ShellClient.request("focus", next.id)
    svc.scheduleRefresh(60)
}

fun Desk.swapDir(dx: Int, dy: Int) {
    val cur = focusedTask() ?: return
    val other = neighbour(cur, dx, dy) ?: return
    val ids = wsOrder[workspace] ?: return
    // Groups occupy the slot of their first window in the order: swap those, not one tab.
    val i = ids.indexOf(groupAnchor(cur.id))
    val j = ids.indexOf(groupAnchor(other.id))
    if (i < 0 || j < 0) return
    val tmp = ids[i]
    ids[i] = ids[j]
    ids[j] = tmp
    layoutNow()
}

private fun Desk.groupAnchor(id: Int): Int {
    val g = groupOf[id] ?: return id
    val ids = wsOrder[workspace] ?: return id
    return groupMembers[g].orEmpty().firstOrNull { it in ids } ?: id
}

/** The closest window in a direction, measured from window centres. */
private fun Desk.neighbour(from: Task, dx: Int, dy: Int): Task? {
    val cx = from.bounds.centerX().toLong()
    val cy = from.bounds.centerY().toLong()
    return tasks.asSequence()
        .filter { it.id != from.id && it.visible && it.id !in minimized && it.id !in groupHidden && workspaceOf(it) == workspace }
        .map { t ->
            val x = t.bounds.centerX().toLong() - cx
            val y = t.bounds.centerY().toLong() - cy
            Triple(t, if (dx != 0) x * dx else y * dy, if (dx != 0) abs(y) else abs(x))
        }
        .filter { it.second > 0 }
        .minWithOrNull(compareBy({ it.second + it.third / 2 }, { it.third }))
        ?.first
}

fun Desk.setTiling(on: Boolean) {
    tilingEnabled = on
    Prefs.tiling = on
    if (on) { floating.clear(); requestLayout() }
}

/** Adopt new windows into workspaces and forget the dead ones. Called from [refresh]. */
internal fun Desk.syncWorkspaces() {
    val ids = tasks.map { it.id }.toSet()
    wsOrder.values.forEach { it.retainAll(ids) }
    wsOf.keys.retainAll(ids)
    floating.retainAll(ids)
    savedFloat.keys.retainAll(ids)
    sticky.retainAll(ids)
    if (scratchpadId != -1 && scratchpadId !in ids) scratchpadId = -1
    wsParked.retainAll(ids)
    savedWs.keys.retainAll(ids)
    unparkedAt.keys.retainAll(ids)
    for (t in tasks) {
        if (t.id in wsOf) continue
        val rule = Rules.resolve(t.pkg, Prefs.rules)
        val remembered = Prefs.workspaceOf(t.pkg).takeIf { it in 1..wsCount }
        val ruled = rule?.workspace?.takeIf { it in 1..wsCount }
        val ws = ruled ?: if (t.id in minimized && remembered != null) remembered else workspace
        wsOf[t.id] = ws
        wsOrder.getOrPut(ws) { ArrayList() }.add(t.id)
        if (rule?.float == FloatMode.Always) floating.add(t.id)
    }
    // Parked windows found after a restart belong to their workspace, not to "minimized by the user".
    // The scratchpad is the exception: its hidden state is a minimize and must survive a workspace switch.
    for (t in tasks) {
        if (workspaceOf(t) != workspace && t.id != scratchpadId && t.id in minimized && t.id !in wsParked) {
            savedWs[t.id] = minimized.remove(t.id) ?: Rect(t.bounds)
            wsParked.add(t.id)
        }
    }
    val added = ids - knownWs
    val removed = knownWs - ids
    knownWs = ids
    if (added.isNotEmpty() || removed.isNotEmpty()) requestLayout()
}

/** Coalesce layout requests: one pass after a burst of window changes, and one late pass that
 *  re-asserts the layout after a freshly adopted window's window-mode change has landed. */
internal fun Desk.requestLayout() {
    if (stopped || !tilingEnabled || layoutPending) return
    layoutPending = true
    ui.postDelayed({ layoutPending = false; layoutNow() }, 80)
    ui.postDelayed({ layoutNow() }, 600)
}

internal fun Desk.layoutNow() {
    if (stopped || !tilingEnabled) return
    autoFloat()
    val frames = layoutFrames()
    if (frames.isEmpty()) return
    for ((t, body) in frames) {
        // A sanitizing task keeps its reserved tile slot in the layout above, but its bounds are owned
        // by the helper's mode-1->6 callback until the migration completes.
        if (t.id in sanitizing) continue
        // A window the platform refuses to shrink keeps its own size: asking again every pass would fight it,
        // unless the tile itself changed, which is a new question.
        if (t.id in refused && refused[t.id] == body) continue
        refused.remove(t.id)
        noteCommanded(t.id, body)
        if (t.bounds != body) ShellClient.request("resize", t.id, *rectArgs(body))
    }
    svc.scheduleRefresh(120)
}

/** The windows of the active workspace with the rectangle each should occupy (title bar included). */
internal fun Desk.layoutFrames(): List<Pair<Task, Rect>> {
    val kind = LayoutKind.of(Prefs.wsLayout(workspace))
    if (kind == LayoutKind.Floating) return emptyList()
    val ids = wsOrder[workspace] ?: return emptyList()
    // One tile per group, in the slot of its first window: only the active tab takes part,
    // the other tabs are parked. The rest of the order is the plain window order.
    val list = ArrayList<Task>()
    val groups = HashSet<Int>()
    for (id in ids) {
        val t = tasks.firstOrNull { it.id == id } ?: continue
        val g = groupOf[t.id]
        if (g != null) {
            if (!groups.add(g)) continue
            val active = groupActive[g]?.let { mid -> tasks.firstOrNull { it.id == mid } } ?: continue
            if (active.id in minimized || active.id in floating || !active.visible || active.id == fullscreenId || active.id == maximizedId || active.id == scratchpadId) continue
            list.add(active)
        } else if (t.id !in minimized && t.id !in floating && t.visible && t.id != fullscreenId && t.id != maximizedId && t.id != scratchpadId) {
            list.add(t)
        }
    }
    if (list.isEmpty()) return emptyList()
    val frames = LayoutEngine.layout(
        kind, Box(deskArea.left, deskArea.top, deskArea.right, deskArea.bottom),
        list.size, ratio = wsRatio[workspace] ?: Prefs.wsRatio(workspace), masterCount = 1,
        gap = if (gapsEnabled) dp(5) else 0, outerGap = if (gapsEnabled) dp(6) else 0,
        maxWidths = list.map { maxWidthPx(it.pkg) },
    )
    return list.mapIndexedNotNull { i, t ->
        frames.getOrNull(i)?.let { f ->
            // Tiled windows have no title bar (Decor knows), so the app gets the whole tile.
            // A group's tab strip lives in that title bar: the app starts below it.
            val top = if (isGrouped(t.id)) f.top + decor.barH else f.top
            t to clampMaxWidth(Rect(f.left, top, f.right, f.bottom), t.pkg)
        }
    }
}

/** Apps that cannot be resized keep their own size as floating windows instead of being crushed into a tile. */
private fun Desk.autoFloat() {
    val ids = wsOrder[workspace] ?: return
    val now = SystemClock.uptimeMillis()
    for (id in ids) {
        val t = tasks.firstOrNull { it.id == id } ?: continue
        if (id in sanitizing) continue
        if (t.resizeable || id in floating || id in forceTiled || id in groupOf || id in minimized || id in wsParked) continue
        if (guardTracker.active(now) || guardTracker.isProtected(id, now)) continue
        val rule = Rules.resolve(t.pkg, Prefs.rules)
        if (rule?.float == FloatMode.Never) continue
        floating.add(id)
        savedFloat[id] = Rect(t.bounds)
        noteCommanded(id, t.bounds)
        if (rule?.float != FloatMode.Always) resizeHint(t, "can't be resized")
    }
}

/**
 * The resize policy for a window whose app wants more than its tile.
 *
 * The tile is handed to the task as-is even when it is below the app's declared minimum: the task
 * keeps that rectangle and the platform fits the app inside it (normally by letterboxing the
 * content at its minimum). Because the task still covers the whole tile, a click in the empty
 * margin lands on the window like any other (focus included), and the overflow outline is drawn
 * on the click-through stage, which takes no input.
 *
 * Not every app or windowing stack accepts a task below its minimum: if the reported bounds keep
 * coming back off the tile, the platform has clamped the window to its own minimum instead.
 * Android cannot clip one app's window to another's rectangle, so there is nothing to letterbox
 * with - the window is floated at the size it insists on. A "never float" rule (or an explicit
 * tile request) wins: the window is then left where it is and no longer resized.
 */
internal fun Desk.checkSizes() {
    if (!tilingEnabled) {
        letterbox.clear(); offTile.clear(); refused.clear()
        return
    }
    val frames = layoutFrames()
    val live = frames.map { it.first.id }.toSet()
    letterbox.keys.retainAll(live)
    offTile.keys.retainAll(live)
    refused.keys.retainAll(live)
    val now = SystemClock.uptimeMillis()
    val slop = dp(4)
    for ((t, tile) in frames) {
        // The slot stays reserved for layout geometry, but checkSizes must not judge or float it
        // while launch migration owns its temporary fullscreen bounds.
        if (t.id in sanitizing) {
            letterbox.remove(t.id); offTile.remove(t.id)
            continue
        }
        if (t.minW <= tile.width() && t.minH <= tile.height()) {
            letterbox.remove(t.id); offTile.remove(t.id); refused.remove(t.id)
            continue
        }
        // A window mid-transition is not evidence of anything yet.
        if (t.id in wsParked || decor.owns(t.id) || !onScreen(t.bounds)) {
            letterbox.remove(t.id); offTile.remove(t.id)
            continue
        }
        if (near(t.bounds, tile, slop)) {
            // Centred at the minimum, clipped to the tile: the margin is what the outline marks.
            val content = LayoutEngine.letterbox(Box(tile.left, tile.top, tile.right, tile.bottom), t.minW, t.minH)
            letterbox[t.id] = Rect(content.left, content.top, content.right, content.bottom)
            offTile.remove(t.id)
            refused.remove(t.id)
            continue
        }
        letterbox.remove(t.id)
        if (refused[t.id] == tile) continue
        if (guardSuppressesSizes(t, now)) {
            offTile.remove(t.id)
            continue
        }
        // Let a fresh window finish launching and the resize round trip land before judging it.
        if (now - (firstSeen[t.id] ?: now) < 2000) continue
        val n = (offTile[t.id] ?: 0) + 1
        if (n < 3) { offTile[t.id] = n; continue }
        offTile.remove(t.id)
        if (Rules.resolve(t.pkg, Prefs.rules)?.float == FloatMode.Never || t.id in forceTiled || t.id in groupOf) {
            refused[t.id] = tile
            noteCommanded(t.id, t.bounds)
            continue
        }
        floating.add(t.id)
        savedFloat[t.id] = Rect(t.bounds)
        noteCommanded(t.id, t.bounds)
        resizeHint(t, "doesn't fit this tile")
    }
}

/** True when two rectangles agree within [slop] pixels on every edge. */
private fun Desk.near(a: Rect, b: Rect, slop: Int) =
    abs(a.left - b.left) <= slop && abs(a.top - b.top) <= slop &&
        abs(a.right - b.right) <= slop && abs(a.bottom - b.bottom) <= slop

/** The app's wanted content rectangle when its tile is too small, for the stage's overflow outline. */
fun Desk.letterboxOf(id: Int): Rect? = letterbox[id]

/** One OSD per app when a window cannot fit, offering the float rule that would settle it. */
private fun Desk.resizeHint(t: Task, why: String) {
    if (!warnedFit.add(t.pkg)) return
    val app = Apps.get(ctx, t.pkg)?.label ?: t.pkg
    showOsd("$app $why", action = "Float") {
        Prefs.setRule(Rules.of(Prefs.rules, t.pkg).copy(float = FloatMode.Always))
        if (t.id !in floating) {
            floating.add(t.id)
            savedFloat[t.id] = Rect(t.bounds)
            noteCommanded(t.id, t.bounds)
        }
        layoutNow()
        svc.scheduleRefresh(60)
        toast("$app always floats")
    }
}

/** Where a window belongs in the tiling, if it is part of it. */
internal fun Desk.tileFor(t: Task): Rect? = layoutFrames().firstOrNull { it.first.id == t.id }?.second

/** True when the layout owns this window's rectangle, so Decor draws no title bar for it. */
fun Desk.isTiled(id: Int): Boolean =
    tilingEnabled && id != scratchpadId && id !in floating && id !in groupOf && id !in minimized && id !in wsParked &&
        LayoutKind.of(Prefs.wsLayout(workspace)) != LayoutKind.Floating &&
        wsOrder[workspace]?.contains(id) == true

/** True when a group's tile is owned by the layout, so its tab strip is not a drag handle. */
fun Desk.groupInLayout(id: Int): Boolean =
    id in groupOf && tilingEnabled && LayoutKind.of(Prefs.wsLayout(workspace)) != LayoutKind.Floating

internal fun Desk.parkWs(t: Task) {
    // The scratchpad window is at home on every workspace.
    if (t.id in wsParked || t.id in sticky || t.id == scratchpadId) return
    wsParked.add(t.id)
    savedWs[t.id] = Rect(t.bounds)
    forgetCommanded(t.id)
    val y = displayBounds.height() + dp(200)
    ShellClient.request("resize", t.id, t.bounds.left, y, t.bounds.right, y + t.bounds.height())
}

internal fun Desk.unparkWs(t: Task) {
    val r = savedWs.remove(t.id) ?: return
    wsParked.remove(t.id)
    // The resize is asynchronous: don't mistake the window for "parked" again before it lands.
    unparkedAt[t.id] = SystemClock.uptimeMillis()
    if (t.id in minimized) return
    val target = if (t.id in floating) fit(r) else r
    noteCommanded(t.id, target)
    ShellClient.request("resize", t.id, *rectArgs(target))
}
