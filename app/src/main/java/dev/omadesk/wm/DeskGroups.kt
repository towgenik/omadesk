package dev.omadesk.wm

import androidx.compose.ui.graphics.asAndroidBitmap
import dev.omadesk.config.Apps
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task

fun Desk.isGrouped(id: Int) = id in groupOf

/** The tabs of [id]'s group for its title bar, in tab order; empty when it is not grouped. */
fun Desk.groupTabs(id: Int): List<GroupTab> {
    val g = groupOf[id] ?: return emptyList()
    val active = groupActive[g] ?: return emptyList()
    return groupMembers[g].orEmpty().mapNotNull { mid ->
        val t = tasks.firstOrNull { it.id == mid } ?: return@mapNotNull null
        val app = Apps.get(ctx, t.pkg)
        GroupTab(mid, app?.label ?: t.pkg, app?.icon?.asAndroidBitmap(), mid == active)
    }
}

/** Super+G: put the focused window in a group (joining one on this workspace), or toggle it out. */
fun Desk.toggleGroup(t: Task? = null) {
    val w = t ?: focusedTask() ?: return
    if (w.id in sticky) { toast("Unpin the window first"); return }
    if (fullscreenId != -1) exitFullscreen()
    val g = groupOf[w.id]
    if (g != null) {
        if (groupMembers[g].orEmpty().size <= 1) {
            dissolveGroup(g)
            toast("Ungrouped")
        } else {
            forgetGroupMember(w.id)
            toast("Left the group")
        }
        return
    }
    // Join the first group in this workspace's tile order, whatever tab of it is showing.
    val host = wsOrder[workspaceOf(w)].orEmpty().asSequence()
        .filter { it != w.id }
        .mapNotNull { groupOf[it] }
        .firstOrNull()
    val key = host ?: nextGroup++
    groupMembers.getOrPut(key) { ArrayList() }.add(w.id)
    groupOf[w.id] = key
    floating.remove(w.id)
    forceTiled.add(w.id)
    groupActive[key] = w.id
    syncGroupVisibility(key)
    layoutNow()
    svc.scheduleRefresh(60)
    toast(if (host == null) "New group" else "Joined the group")
}

/** Super+Alt+G: take the focused window out of its group. */
fun Desk.ungroup(t: Task? = null) {
    val w = t ?: focusedTask() ?: return
    if (groupOf[w.id] == null) return
    forgetGroupMember(w.id)
    toast("Moved out of the group")
}

/** Super+Alt+Tab: the next tab of the focused window's group. */
fun Desk.cycleGroupTab(dir: Int = 1, t: Task? = null) {
    val w = t ?: focusedTask() ?: return
    val g = groupOf[w.id] ?: return
    val members = groupMembers[g].orEmpty()
    if (members.size <= 1) return
    val i = members.indexOf(groupActive[g]).let { if (it < 0) 0 else it }
    setGroupActive(g, members[(i + dir).mod(members.size)])
}

/** Super+Alt+1…5: the nth tab of the focused window's group. */
fun Desk.jumpGroupTab(n: Int) {
    val w = focusedTask() ?: return
    val g = groupOf[w.id] ?: return
    groupMembers[g]?.getOrNull(n - 1)?.let { setGroupActive(g, it) }
}

/** A tab was clicked: show and focus that member. */
fun Desk.activateTab(id: Int) {
    groupOf[id]?.let { setGroupActive(it, id) }
}

private fun Desk.setGroupActive(g: Int, id: Int) {
    groupActive[g] = id
    syncGroupVisibility(g)
    val t = tasks.firstOrNull { it.id == id } ?: return
    if (workspaceOf(t) == workspace && id !in minimized) ShellClient.request("focus", id)
    layoutNow()
    svc.scheduleRefresh(60)
}

/** Show the active tab of [g] and park the rest; only for a group on the current workspace. */
internal fun Desk.syncGroupVisibility(g: Int) {
    val active = groupActive[g] ?: return
    if (active in sanitizing) return
    val at = tasks.firstOrNull { it.id == active } ?: return
    if (workspaceOf(at) != workspace) return
    for (mid in groupMembers[g].orEmpty()) {
        if (mid in sanitizing) continue
        val m = tasks.firstOrNull { it.id == mid } ?: continue
        if (mid == active) showInGroup(m) else hideInGroup(m)
    }
}

/** Hide a tab behind the active one, the same way a workspace parks its windows. */
private fun Desk.hideInGroup(t: Task) {
    if (!groupHidden.add(t.id)) return
    // A minimized tab is already off screen: parking it would save its off-screen bounds.
    if (t.id !in minimized && t.id !in wsParked) parkWs(t)
}

private fun Desk.showInGroup(t: Task) {
    if (!groupHidden.remove(t.id)) return
    if (t.id !in minimized && t.id in wsParked) unparkWs(t)
}

/** Drop [id] from its group; the next tab takes over when it was the shown one. */
internal fun Desk.forgetGroupMember(id: Int) {
    val g = groupOf.remove(id) ?: return
    groupHidden.remove(id)
    val members = groupMembers[g] ?: return
    members.remove(id)
    if (members.isEmpty()) {
        groupMembers.remove(g)
        groupActive.remove(g)
        return
    }
    if (groupActive[g] == id) {
        groupActive[g] = members.first()
        syncGroupVisibility(g)
    }
    if (members.size == 1) dissolveGroup(g) else layoutNow()
    svc.scheduleRefresh(60)
}

/** A group of one is no group: show the remaining window and forget it. */
private fun Desk.dissolveGroup(g: Int) {
    val members = groupMembers.remove(g) ?: return
    groupActive.remove(g)
    for (mid in members) {
        groupOf.remove(mid)
        tasks.firstOrNull { it.id == mid }?.let(::showInGroup)
    }
    layoutNow()
    svc.scheduleRefresh(60)
}

/** Forget tabs whose windows are gone, and keep every group's active tab valid. */
internal fun Desk.syncGroups() {
    val ids = tasks.map { it.id }.toSet()
    groupHidden.retainAll(ids)
    groupOf.keys.retainAll(ids)
    val it = groupMembers.entries.iterator()
    while (it.hasNext()) {
        val (g, members) = it.next()
        members.retainAll(ids)
        if (members.isEmpty()) {
            it.remove()
            groupActive.remove(g)
        } else if (groupActive[g] !in members) {
            groupActive[g] = members.first()
        }
    }
}
