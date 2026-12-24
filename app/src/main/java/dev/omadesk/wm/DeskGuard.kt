package dev.omadesk.wm

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task

internal fun Rect.toBox() = Box(left, top, right, bottom)
internal fun Box.toRect() = Rect(left, top, right, bottom)

/** Record bounds Desk deliberately commanded [id] to occupy. Never called from a raw observation. */
internal fun Desk.recordCommanded(id: Int, r: Rect) {
    commandedBounds[id] = Rect(r)
    commandedAt[id] = SystemClock.uptimeMillis()
}

/** Desk's own action moved/resized [id]: remember its target and forget stale drift sightings. */
internal fun Desk.noteCommanded(id: Int, r: Rect) {
    recordCommanded(id, r)
    guardTracker.noteDeskCommand(id)
}

/** [id] is hidden, parked or leaving the desk: there is no active intended rectangle to guard. */
internal fun Desk.forgetCommanded(id: Int) {
    commandedBounds.remove(id)
    commandedAt.remove(id)
    guardSnapshotTargets.remove(id)
    guardTracker.resetTask(id)
}

internal fun Desk.clearGuardPasses() {
    for (r in guardPasses) ui.removeCallbacks(r)
    guardPasses.clear()
}

/**
 * Forget guard state only after a task has been absent from snapshots for a grace period. A single
 * transient omission (or an id currently in transit/sanitizing/protected) must not drop its targets,
 * retry budgets or protection state.
 */
internal fun Desk.pruneGuardState(liveIds: Set<Int>, now: Long) {
    val tracked = HashSet<Int>()
    tracked.addAll(commandedBounds.keys)
    tracked.addAll(commandedAt.keys)
    tracked.addAll(guardSnapshotTargets.keys)
    tracked.addAll(guardTracker.trackedIds())
    val absent = tracked.filterTo(HashSet()) { it !in liveIds }
    for (id in absent) {
        if (id in sanitizing || id in inTransit || transiting(id) ||
            guardTracker.active(now) || guardTracker.isProtected(id, now)
        ) continue
        val since = guardAbsentSince.getOrPut(id) { now }
        if (now - since >= DeskGuardPolicy.ABSENT_GRACE_MS) {
            commandedBounds.remove(id)
            commandedAt.remove(id)
            guardSnapshotTargets.remove(id)
            guardTracker.resetTask(id)
            guardAbsentSince.remove(id)
        }
    }
    guardAbsentSince.keys.removeAll { it in liveIds || it !in absent }
}

internal fun Desk.guardFrames(): Map<Int, Rect> {
    if (!tilingEnabled) return emptyMap()
    val map = HashMap<Int, Rect>()
    for ((t, r) in layoutFrames()) map[t.id] = r
    return map
}

/**
 * The rectangle Desk intends [t] to occupy, computed only from Desk's own state: fullscreen area,
 * maximized/tiled layout frames, or the last rectangle Desk commanded for a floating/non-tiled window.
 * Never copied from the task's reported bounds (which MIUI may have just rewritten).
 */
internal fun Desk.intendedTargetFor(t: Task, frames: Map<Int, Rect>): Rect? {
    if (t.id == fullscreenId) return Rect(0, 0, screen.width(), screen.height())
    if (tilingEnabled) {
        if (t.id == maximizedId) return Rect(deskArea)
        frames[t.id]?.let { f ->
            // A window the platform refuses to shrink accepts its own current bounds; treat the
            // remembered accepted rectangle as authoritative so the guard cannot loop against it.
            if (refused[t.id] == f) return commandedBounds[t.id]?.let { Rect(it) }
            return Rect(f)
        }
    }
    commandedBounds[t.id]?.let { return Rect(it) }
    guardSnapshotTargets[t.id]?.let { return Rect(it) }
    return null
}

private fun Desk.guardEligible(t: Task, now: Long): Boolean {
    if (t.pkg.isEmpty() || isHome(t.pkg)) return false
    // Never fight the launch/migration layer's in-place mode-1 fullscreen cleanup or a clean relaunch.
    if (t.id in sanitizing) return false
    // Normalized tasks are the usual case. A previously commanded task whose windowing mode drifted
    // also stays eligible so the guard can re-apply wmode(intended) if adopt's own bounded retries run out.
    val modeDrift = t.mode != Desk.MODE_WINDOW && t.id in commandedBounds
    if (t.id !in normalized && !modeDrift) return false
    if (t.id in minimized || t.id in wsParked || t.id in groupHidden) return false
    if (t.id in inTransit || transiting(t.id)) return false
    if (t.id in kicks) return false
    if (!t.visible) return false
    if (decor.owns(t.id)) return false
    if (layoutPending) return false
    val at = commandedAt[t.id] ?: 0L
    if (at != 0L && now - at < 80L) return false
    return true
}

internal fun Desk.guardObservation(t: Task, frames: Map<Int, Rect>, now: Long): GuardTask {
    val target = intendedTargetFor(t, frames)
    val eligible = guardEligible(t, now)
    val at = commandedAt[t.id]
    val settled = at == null || now - at >= DeskGuardPolicy.SETTLE_MS
    return GuardTask(t.id, t.bounds.toBox(), t.mode, target?.toBox(), eligible, settled)
}

/** Called inside [refresh] after adoption/workspace settling and before [checkSizes]. */
internal fun Desk.reconcileGuard() {
    if (stopped) return
    val now = SystemClock.uptimeMillis()
    val rotating = guardTracker.active(now)
    val frames = guardFrames()
    // Sanitizing tasks are mid-migration: keep them out of planner state and logs entirely.
    val observations = tasks.filter { it.id !in sanitizing }.map { guardObservation(it, frames, now) }
    val plan = if (rotating) guardTracker.planRotation(now, observations)
    else guardTracker.planWatchdog(now, observations)
    if (plan.commands.isEmpty()) {
        if (plan.confirmSoon && !rotating) svc.scheduleRefresh(300)
        return
    }
    val resizes = ArrayList<Pair<Int, Rect>>()
    val applied = ArrayList<String>()
    for (c in plan.commands) {
        if (c.id in sanitizing) continue
        val r = c.target.toRect()
        when (c.action) {
            RecoveryAction.RESIZE -> {
                resizes.add(c.id to r)
                recordCommanded(c.id, r)
                applied.add("${c.id}:${c.action}")
            }
            RecoveryAction.WINDOW_MODE -> {
                val t = tasks.firstOrNull { it.id == c.id } ?: continue
                if (LaunchPolicy.isFreeformTracked(t.mode, t.ffmode, t.id in legacyFreeform, miuiFreeformAvailable)) {
                    legacyFreeform.add(t.id)
                    if (t.id !in migrationAttempted && shouldAutoMigrate(t)) {
                        migrationAttempted.add(t.id)
                        migrateTask(t, activateAfter = false)
                        applied.add("${c.id}:MIGRATE")
                        continue
                    }
                }
                normalized.remove(c.id)
                applyManagedWindow(t, r, guardRecovery = true)
                onTop.add(c.id)
                applied.add("${c.id}:${c.action}")
            }
            RecoveryAction.NONE -> {}
        }
    }
    if (resizes.isNotEmpty()) ShellClient.resizeBatch(resizes)
    if (applied.isNotEmpty()) {
        val mode = if (rotating) "rotation" else "watchdog"
        Log.i("Omadesk", "desk guard: $mode restored ${applied.joinToString(",")}")
    }
    svc.scheduleRefresh(180)
}

/**
 * A display-0 rotation or configuration change was observed. Snapshot the intended targets from
 * Desk's model before MIUI can rewrite anything, start a new bounded recovery epoch, and schedule a
 * short debounced probe burst. No focus, preferences, animations or display teardown are touched.
 */
fun Desk.onPhoneDisplayRotated() {
    if (stopped) return
    val now = SystemClock.uptimeMillis()
    val frames = guardFrames()
    val targets = HashMap<Int, Rect>()
    for (t in tasks) {
        if (t.pkg.isEmpty() || isHome(t.pkg)) continue
        // A task in the launch layer's sanitize/relaunch path is mid-transition; its own callback
        // restores the target bounds, so snapshotting it would only risk a competing recovery pass.
        if (t.id in sanitizing) continue
        intendedTargetFor(t, frames)?.let { targets[t.id] = it }
    }
    guardSnapshotTargets.clear()
    guardSnapshotTargets.putAll(targets)
    val epoch = guardTracker.beginRotation(now, targets.keys)
    clearGuardPasses()
    for (delay in DeskGuardPolicy.RECOVERY_PASS_DELAYS_MS) {
        lateinit var r: Runnable
        r = Runnable {
            guardPasses.remove(r)
            if (stopped || guardTracker.epoch != epoch) return@Runnable
            refresh()
        }
        guardPasses.add(r)
        ui.postDelayed(r, delay)
    }
    Log.i("Omadesk", "desk guard: phone display changed; guarding ${targets.size} target(s) epoch=$epoch")
}

/** True while a task's off-screen appearance may be external corruption rather than a minimize. */
internal fun Desk.guardHoldsAutoMinimize(t: Task, now: Long): Boolean {
    val target = commandedBounds[t.id] ?: guardSnapshotTargets[t.id]
    return DeskGuardPolicy.holdsAutoMinimize(
        trackerActive = guardTracker.active(now),
        protectedTask = guardTracker.isProtected(t.id, now),
        suspectTask = guardTracker.isSuspect(t.id),
        commandedAt = commandedAt[t.id] ?: 0L,
        now = now,
        targetTop = target?.top,
        screenHeight = screen.height(),
        targetOnScreen = target != null && onScreen(target),
    )
}

/** True while sizing heuristics (offTile/auto-float) must not judge a possibly rewritten task. */
internal fun Desk.guardSuppressesSizes(t: Task, now: Long): Boolean =
    guardTracker.active(now) || guardTracker.isProtected(t.id, now) || guardTracker.isSuspect(t.id)
