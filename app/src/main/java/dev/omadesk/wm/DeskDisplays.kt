package dev.omadesk.wm

import android.os.SystemClock
import android.view.Display
import dev.omadesk.config.Apps
import dev.omadesk.shell.DisplayEntry
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task
import dev.omadesk.ui.MenuRow

// ---- the phone screen ----
//
// The phone's display is not a workspace: a window sent there leaves this desk's model, and one
// pulled back is adopted like a new window. The picker is the menu itself, so it works from keys.

internal fun Desk.transiting(id: Int): Boolean {
    val at = inTransit[id] ?: return false
    if (SystemClock.uptimeMillis() - at > 3000) { inTransit.remove(id); return false }
    return true
}

private fun Desk.phoneLabel(t: Task): String = Apps.get(ctx, t.pkg)?.label ?: t.pkg

/** List the phone's app windows in the menu and bring the chosen one back. */
fun Desk.openPhonePicker() {
    if (stopped) return
    if (!helper) { toast("The window helper is offline"); return }
    ShellClient.tasks(Display.DEFAULT_DISPLAY) { list ->
        if (stopped) return@tasks
        if (list == null) { toast("The window helper is offline"); return@tasks }
        val usable = list.filter { it.pkg.isNotEmpty() && !isHome(it.pkg) && it.pkg != ctx.packageName }
        if (usable.isEmpty()) { toast("No app windows on the phone"); return@tasks }
        // After showMenu(): it starts by hiding every menu, which clears the picker.
        showMenu()
        if (!menuOpen) return@tasks
        phoneTasks = usable
        phonePicker = true
        menuIndex = menuSelectable().firstOrNull() ?: 0
    }
}

internal fun Desk.phoneRows(): List<MenuRow> {
    val counts = phoneTasks.groupingBy { it.pkg }.eachCount()
    val seen = HashMap<String, Int>()
    val rows = ArrayList<MenuRow>()
    rows += MenuRow("Phone windows", header = true)
    for (t in phoneTasks) {
        val app = phoneLabel(t)
        val n = (seen[t.pkg] ?: 0) + 1
        seen[t.pkg] = n
        rows += MenuRow("Bring ${if ((counts[t.pkg] ?: 1) > 1) "$app $n" else app} to the monitor") { bringToMonitor(t) }
    }
    return rows
}

fun Desk.bringToMonitor(t: Task) {
    hideMenu()
    if (!helper) { toast("The window helper is offline"); return }
    pullTarget = t.id
    ui.postDelayed({ if (!stopped && pullTarget == t.id) pullTarget = -1 }, 6000)
    ShellClient.request("move", t.id, id) { r ->
        if (stopped) return@request
        if (r == null) {
            pullTarget = -1
            toast("Could not bring the window back")
        } else {
            toast("${phoneLabel(t)} is back on the monitor")
            svc.scheduleRefresh(250)
        }
    }
}

/**
 * Take a window out of this desk's own model before the helper moves it to another display:
 * full screen and scratchpad are desk states, a group loses a member, and a parked window must
 * be put back on screen first or it lands off screen on the other display too.
 */
private fun Desk.detachForMove(t: Task) {
    if (t.id == fullscreenId) exitFullscreen()
    if (t.id == maximizedId) maximizedId = -1
    if (t.id == scratchpadId) scratchpadId = -1
    forgetGroupMember(t.id)
    wsOf.remove(t.id)?.let { ws -> wsOrder[ws]?.remove(t.id) }
    floating.remove(t.id)
    savedFloat.remove(t.id)
    restore.remove(t.id)
    minimized.remove(t.id)?.let { r -> ShellClient.request("resize", t.id, *rectArgs(r)) }
    if (wsParked.remove(t.id)) savedWs.remove(t.id)?.let { r -> ShellClient.request("resize", t.id, *rectArgs(r)) }
    forgetCommanded(t.id)
}

fun Desk.moveToPhone(t: Task) {
    if (stopped) return
    if (!helper) { toast("The window helper is offline"); return }
    detachForMove(t)
    inTransit[t.id] = SystemClock.uptimeMillis()
    layoutNow()
    updateDock()
    updateDesktop()
    ShellClient.request("move", t.id, Display.DEFAULT_DISPLAY) { r ->
        if (stopped) return@request
        if (r == null) {
            inTransit.remove(t.id)
            toast("Could not move the window to the phone")
            svc.scheduleRefresh(80)
        } else {
            // The task leaves the monitor's list: keep it out of the model until the system settles.
            ui.postDelayed({ inTransit.remove(t.id) }, 3000)
            toast("Sent to the phone screen")
            svc.scheduleRefresh(150)
        }
    }
}

// ---- displays ----
//
// The helper reports every display the system knows; this desk manages exactly one of them.
// Workspaces belong to the desk, not to a display (Prefs keys carry no display), so there is
// no "move workspace to display" - docs/DESKTOP.md 11.4 describes it as a later phase.
// Extended displays are the only move targets: a mirrored display shows the phone's content
// and would swallow a window, and the phone is never a workspace.

fun Desk.refreshDisplays(cb: ((List<DisplayEntry>?) -> Unit)? = null) {
    ShellClient.displays { list ->
        if (stopped) return@displays
        if (list != null) displays = list
        cb?.invoke(list)
    }
}

/** External displays that can take a window: switched on, non-private, not this desk's. */
private fun Desk.moveTargets(list: List<DisplayEntry>): List<DisplayEntry> = list
    .filter { it.id != Display.DEFAULT_DISPLAY && it.id != id && it.id != captureId }
    .filter { (it.flags and Display.FLAG_PRIVATE) == 0 && it.state == Display.STATE_ON }
    .sortedBy { it.id }

private fun Desk.displayLabel(d: DisplayEntry) = d.name.ifEmpty { "display ${d.id}" }

/**
 * Move the focused window to the next (or previous) external display, wrapping. The list is
 * asked again right before the move: a display unplugged since the last refresh is simply
 * absent, and one unplugged a moment later makes the helper's move fail into a toast.
 */
fun Desk.moveToNextDisplay(step: Int = 1) {
    val t = focusedTask() ?: return
    if (!helper) { toast("The window helper is offline"); return }
    ShellClient.displays { list ->
        if (stopped) return@displays
        if (list == null) { toast("The window helper is offline"); return@displays }
        val targets = moveTargets(list)
        if (targets.isEmpty()) {
            val others = list.filter { it.id != Display.DEFAULT_DISPLAY && it.id != id }
            toast(if (others.isNotEmpty()) "No extended display to move to" else "Only one display")
            return@displays
        }
        val target = targets[displayCursor.mod(targets.size)]
        displayCursor = (displayCursor + step).mod(targets.size)
        sendToDisplay(t, target)
    }
}

/** Debug hook: move the focused window to one display id, checked against the live list. */
internal fun Desk.moveToDisplay(displayId: Int?) {
    if (displayId == null) { toast("display <id>"); return }
    val t = focusedTask() ?: return
    if (!helper) { toast("The window helper is offline"); return }
    ShellClient.displays { list ->
        if (stopped || list == null) return@displays
        val target = list.firstOrNull { it.id == displayId && it.id != Display.DEFAULT_DISPLAY && it.id != id }
        if (target == null) { toast("No display $displayId"); return@displays }
        sendToDisplay(t, target)
    }
}

/** Move [t] to [target], keeping it out of this desk's model until the system settles. */
private fun Desk.sendToDisplay(t: Task, target: DisplayEntry) {
    val live = tasks.firstOrNull { it.id == t.id } ?: return
    detachForMove(live)
    inTransit[live.id] = SystemClock.uptimeMillis()
    layoutNow()
    updateDock()
    updateDesktop()
    ShellClient.request("move", live.id, target.id) { r ->
        if (stopped) return@request
        if (r == null) {
            inTransit.remove(live.id)
            toast("Could not move the window to ${displayLabel(target)}")
            svc.scheduleRefresh(80)
        } else {
            ui.postDelayed({ inTransit.remove(live.id) }, 3000)
            toast("Sent to ${displayLabel(target)}")
            svc.scheduleRefresh(150)
        }
    }
}
