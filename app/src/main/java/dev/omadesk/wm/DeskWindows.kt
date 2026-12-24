package dev.omadesk.wm

import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityWindowInfo
import dev.omadesk.config.AppRule
import dev.omadesk.config.Apps
import dev.omadesk.config.FloatMode
import dev.omadesk.config.Prefs
import dev.omadesk.config.Rules
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task

/** Middle-click on a dock icon: close every window of that app. */
fun Desk.closeApp(pkg: String) = tasks.filter { it.pkg == pkg }.forEach(::close)

fun Desk.setPanel(on: Boolean) {
    // Direct SurfaceControl display power only stays in sync with DisplayManager on HyperOS; on stock
    // Android 15 it leaves the phone panel blank/out of the display manager's power state.
    if (!miuiFreeformAvailable) {
        panelOff = false
        toast("Phone screen off is only available on HyperOS")
        return
    }
    ShellClient.request("panel", if (on) 2 else 0) { r ->
        if (!stopped && r != null) panelOff = !on
    }
}

fun Desk.menuFor(e: BarEntry): List<MenuItem> {
    val t = tasks.firstOrNull { it.pkg == e.pkg }
    val items = ArrayList<MenuItem>()
    if (t != null && helper) {
        items += MenuItem(if (isMaximized(t.bounds)) "Restore size" else "Maximize") { toggleMaximize(t) }
        items += MenuItem(if (isMinimized(t)) "Show" else "Minimize") { if (isMinimized(t)) activate(t) else minimize(t) }
        items += MenuItem("New window") { newWindow(e.pkg) }
        items += MenuItem("Move to phone screen") { moveToPhone(t) }
        items += MenuItem("Bring from phone") { openPhonePicker() }
    } else if (t == null) {
        items += MenuItem("Open") { launch(e.pkg) }
    }
    items += MenuItem(if (e.pinned) "Unpin from dock" else "Pin to dock") { togglePin(e.pkg) }
    if (t != null && helper) items += MenuItem("Close", danger = true) { close(t) }
    return items
}

/** Right-click on a title bar: the window's own menu, with every snap layout. */
fun Desk.showWindowMenu(x: Int, y: Int, t: Task) {
    val items = ArrayList<MenuItem>()
    items += MenuItem(if (isMaximized(t.bounds)) "Restore size" else "Maximize") { toggleMaximize(t) }
    items += MenuItem("Full screen") { toggleFullscreen(t) }
    items += MenuItem("Minimize") { minimize(t) }
    if (groupOf[t.id] != null) {
        items += MenuItem("Move out of group") { ungroup(t) }
        items += MenuItem("Next tab") { cycleGroupTab(t = t) }
    } else {
        items += MenuItem("Group with tabs") { toggleGroup(t) }
    }
    if (tilingEnabled) {
        items += MenuItem(if (t.id in floating) "Tile window" else "Float window") { toggleFloating(t) }
        items += MenuItem("Move to next workspace") {
            moveToWorkspace(if (workspaceOf(t) >= wsCount) 1 else workspaceOf(t) + 1, follow = false)
        }
    }
    // Rules only shape how the app's windows open next; the current window follows along.
    val rule = Rules.resolve(t.pkg, Prefs.rules)
    val app = Apps.get(ctx, t.pkg)?.label ?: t.pkg
    items += MenuItem(if (rule?.float == FloatMode.Always) "Always float this app ✓" else "Always float this app") {
        Prefs.setRule(Rules.of(Prefs.rules, t.pkg).copy(float = FloatMode.Always))
        if (t.id !in floating) toggleFloating(t)
        toast("$app always floats")
    }
    items += MenuItem(if (rule?.float == FloatMode.Never) "Never float this app ✓" else "Never float this app") {
        Prefs.setRule(Rules.of(Prefs.rules, t.pkg).copy(float = FloatMode.Never))
        if (t.id in floating) toggleFloating(t)
        toast("$app stays tiled")
    }
    val here = workspaceOf(t)
    items += MenuItem(if (rule?.workspace == here) "Open on workspace $here ✓" else "Open on workspace $here") {
        Prefs.setRule(Rules.of(Prefs.rules, t.pkg).copy(workspace = here))
        toast("$app opens on workspace $here")
    }
    val curMax = (rule?.maxWidth ?: 0).coerceAtLeast(0)
    val maxWLabel = when (curMax) {
        0 -> "Max width: Off"
        420 -> "Max width: Phone (420dp)"
        else -> "Max width: ${curMax}dp"
    }
    items += MenuItem(maxWLabel) {
        val steps = listOf(0, 420, 540, 640, 800, 1000)
        val i = steps.indexOf(curMax)
        val next = steps[(if (i < 0) 0 else i + 1) % steps.size]
        val stored = if (next == 0 && Rules.hasShippedMaxWidth(t.pkg)) -1 else next
        Prefs.setRule(Rules.of(Prefs.rules, t.pkg).copy(maxWidth = stored))
        if (isTiled(t.id)) layoutNow() else applyBounds(t, t.bounds)
        toast(if (next > 0) "$app max width ${next}dp" else "$app max width off")
    }
    val curDpi = rule?.dpi ?: 0
    val dpiLabel = when {
        curDpi < 0 -> "DPI: Phone"
        curDpi > 0 -> "DPI: $curDpi"
        else -> "DPI: Auto"
    }
    items += MenuItem(dpiLabel) {
        val steps = listOf(0, 160, 200, 240, 280, 320, 400, 480, -1)
        val i = steps.indexOf(curDpi)
        val next = steps[(if (i < 0) 0 else i + 1) % steps.size]
        Prefs.setRule(Rules.of(Prefs.rules, t.pkg).copy(dpi = next))
        if (next != 0) dpiApplied.add(t.id) else dpiApplied.remove(t.id)
        ShellClient.request("taskdpi", t.id, next)
        val desc = when {
            next < 0 -> "phone DPI"
            next > 0 -> "$next DPI"
            else -> "monitor DPI"
        }
        toast("$app uses $desc")
    }
    items += MenuItem("New window") { newWindow(t.pkg) }
    items += MenuItem("Move to phone screen") { moveToPhone(t) }
    items += MenuItem("Bring from phone") { openPhonePicker() }
    items += MenuItem("Close", danger = true) { close(t) }
    popupAt(x, y, items)
}

/** Ask the app for another window of itself. Apps that only allow one will just come to the front. */
fun Desk.newWindow(pkg: String) {
    val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
    startOnDesk(intent)
}

/** Start any intent as a window on this monitor. */
fun Desk.startOnDesk(intent: Intent) {
    hideMenu()
    revealDock(false)
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val targetPkg = deskTargetPackage(intent)
    try {
        startWindow(intent, initialBounds(targetPkg))
        if (targetPkg.isNotEmpty()) pendingClean[targetPkg] = SystemClock.uptimeMillis()
    } catch (e: Exception) {
        toast("Nothing on the phone can open that")
    }
    svc.scheduleRefresh(150)
}

/** Resolve an implicit intent's destination package too, so its window rules/bounds and grace period apply. */
private fun Desk.deskTargetPackage(intent: Intent): String {
    intent.`package`?.takeIf { it.isNotEmpty() }?.let { return it }
    intent.component?.packageName?.takeIf { it.isNotEmpty() }?.let { return it }
    return try {
        ctx.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName ?: ""
    } catch (_: Exception) {
        ""
    }
}

/**
 * Every Desk launch goes through here: display id, launch bounds, and the multi-window windowing mode
 * bundle extra together let MIUI reclassify the task before its freeform bookkeeping sees it.
 */
private fun Desk.startWindow(intent: Intent, bounds: Rect) {
    val opts = ActivityOptions.makeBasic()
    opts.launchDisplayId = id
    opts.launchBounds = bounds
    val bundle = opts.toBundle()
    for ((key, value) in LaunchPolicy.windowExtras()) bundle.putInt(key, value)
    svc.startActivity(intent, bundle)
}

fun Desk.isMinimized(t: Task) = t.id in minimized

// ---- state ----

fun Desk.refresh() {
    if (stopped) return
    if (refreshInFlight) {
        refreshQueued = true
        return
    }
    refreshInFlight = true
    ShellClient.tasks(id) { list ->
        try {
            if (stopped) return@tasks
            val hadWindows = workspaceHasWindows(workspace)
            helper = list != null
            if (list == null) {
                tasks = emptyList()
                fallbackPkgs = accessibilityPackages()
            } else {
                val snapshotIds = list.map { it.id }.toSet()
                val mine = list.filter { it.pkg.isNotEmpty() && !isHome(it.pkg) && !transiting(it.id) }
                val ids = mine.map { it.id }.toSet()
                order.retainAll(ids)
                mine.forEach { if (it.id !in order) order.add(it.id) }
                minimized.keys.retainAll(ids)
                // Parked windows are recognised by position, so the state survives a service restart.
                val now = SystemClock.uptimeMillis()
                mine.forEach {
                    val settling = now - (unparkedAt[it.id] ?: 0) < 2500
                    if (it.bounds.top >= displayBounds.height() && it.id !in minimized && it.id !in wsParked &&
                        it.id !in sanitizing && !settling && !guardHoldsAutoMinimize(it, now)) {
                        minimized[it.id] = Prefs.bounds(it.pkg) ?: defaultBounds()
                    }
                }
                normalized.retainAll(ids)
                pruneMigrationState(ids, now)
                migrationBusyRetries.keys.retainAll(ids)
                pendingActivate.retainAll(ids)
                pruneGuardState(snapshotIds, now)
                ruleFullscreenApplied.retainAll(ids)
                firstSeen.keys.retainAll(ids)
                kicks.keys.retainAll(ids)
                mine.forEach { firstSeen.putIfAbsent(it.id, SystemClock.uptimeMillis()) }
                attempts.keys.retainAll(ids)
                restore.keys.retainAll(ids)
                onTop.retainAll(ids)
                dpiApplied.retainAll(ids)
                raiseAgain.retainAll(ids)
                wsFocus.values.removeAll { it !in ids }
                known?.let { k -> fresh.addAll(ids - k) }
                fresh.retainAll(ids)
                known = ids
                // getTasks returns top-most first: the first visible, non-minimized, on-screen window is the active one.
                topId = mine.firstOrNull {
                    it.visible && it.id !in minimized && it.id !in wsParked && it.id !in groupHidden &&
                        it.id !in sanitizing &&
                        it.bounds.left < displayBounds.width() && it.bounds.top < displayBounds.height()
                }?.id ?: topId.takeIf { id ->
                    id in ids && wsOf[id] == workspace && id !in minimized && id !in wsParked &&
                        id !in groupHidden && id !in sanitizing
                } ?: -1
                zOrder = mine.map { it.id }
                if (maximizedId != -1 && maximizedId !in ids) maximizedId = -1
                if (fullscreenId != -1) {
                    val settled = SystemClock.uptimeMillis() - fullscreenSince > 1500
                    if (fullscreenId !in ids || (settled && topId != fullscreenId)) exitFullscreen()
                }
                tasks = mine.sortedBy { order.indexOf(it.id) }
                prunePreviews(ids)
                // Workspace membership first, so adoption can target the window's tile.
                syncWorkspaces()
                syncGroups()
                tasks.forEach(::adopt)
                settleWorkspaces()
                for (g in groupMembers.keys.toList()) syncGroupVisibility(g)
                reconcileGuard()
                checkSizes()
                if (pullTarget != -1) tasks.firstOrNull { it.id == pullTarget }?.let { t -> pullTarget = -1; activate(t) }
            }
            decor.update(
                tasks.filter { it.visible && it.id !in minimized && it.id !in sanitizing && it.bounds.top < displayBounds.height() }
                    .sortedBy { zOrder.indexOf(it.id) },
            )
            val nextEntries = computeEntries()
            if (nextEntries != entries) entries = nextEntries
            // When the first window opens on an empty workspace, drop any lingering dock reveal so it auto-hides.
            if (!hadWindows && workspaceHasWindows(workspace)) {
                dockRevealed = false
                ui.removeCallbacks(hideDock)
            }
            updateDock()
            updateDesktop()
        } finally {
            refreshInFlight = false
            if (refreshQueued && !stopped) {
                refreshQueued = false
                ui.post { refresh() }
            }
        }
    }
}

/**
 * Forget migration state only after a task has been absent from consecutive snapshots for a couple of
 * seconds; one transient miss must not drop its legacy flag or budget. In-flight sanitizing ids are
 * owned by their helper callback and never pruned from a snapshot.
 */
private fun Desk.pruneMigrationState(ids: Set<Int>, now: Long) {
    val tracked = HashSet<Int>()
    tracked.addAll(legacyFreeform)
    tracked.addAll(migrationAttempted)
    tracked.addAll(migrationBudget.activeTaskIds())
    for (id in tracked) {
        if (id in ids) {
            migrationAbsentSince.remove(id)
            continue
        }
        if (id in sanitizing) continue
        val since = migrationAbsentSince.getOrPut(id) { now }
        if (now - since >= 2000) {
            legacyFreeform.remove(id)
            migrationAttempted.remove(id)
            migrationBudget.forgetTask(id)
            migrationAbsentSince.remove(id)
            migrationBusyRetries.remove(id)
        }
    }
    migrationAbsentSince.keys.removeAll { it in ids }
}

/**
 * Put [t] into managed multi-window mode at [target], applying its rule DPI once like adoption does.
 * Shared by adopt and the recovery guard so both normalize bounds/mode identically.
 */
internal fun Desk.applyManagedWindow(t: Task, target: Rect, guardRecovery: Boolean = false) {
    if (guardRecovery) recordCommanded(t.id, target) else noteCommanded(t.id, target)
    val ruleDpi = Rules.resolve(t.pkg, Prefs.rules)?.dpi ?: 0
    if (ruleDpi != 0 && dpiApplied.add(t.id)) {
        ShellClient.request("wmode", t.id, Desk.MODE_WINDOW, *rectArgs(target), ruleDpi)
    } else {
        ShellClient.request("wmode", t.id, Desk.MODE_WINDOW, *rectArgs(target))
    }
}

/**
 * Xiaomi's floating-window mode draws its own frame and scales content unpredictably, so every window
 * on the monitor is moved into plain multi-window mode, where it is exactly the rectangle we set.
 */
private fun Desk.adopt(t: Task) {
    // Hidden tabs stay parked until they are the active one.
    if (t.id in minimized || t.id in groupHidden) return
    if (t.id in sanitizing) return
    val tracked = LaunchPolicy.isFreeformTracked(t.mode, t.ffmode, t.id in legacyFreeform, miuiFreeformAvailable)
    if (tracked) {
        legacyFreeform.add(t.id)
        // MIUI/WMShell keeps a stale freeform task id after Desk sets mode 6, because its task-info
        // handler skips mode-6 tasks before cleanup. Try one bounded fullscreen->mode-6 transition in
        // place; a launcher-root task falls back to a clean relaunch, deeper tasks keep their state and
        // stay flagged for the recovery layer instead of being killed.
        if (t.id !in migrationAttempted && shouldAutoMigrate(t)) {
            migrationAttempted.add(t.id)
            migrateTask(t, activateAfter = false)
            return
        }
    }
    // First sighting (or not yet in window mode): window mode, a sane rectangle, and kept above the home screen.
    if (t.mode != Desk.MODE_WINDOW || t.id !in onTop) {
        normalized.remove(t.id)
        val n = (attempts[t.id] ?: 0) + 1
        attempts[t.id] = n
        if (n > 8) return
        val keep = t.mode == Desk.MODE_WINDOW && onScreen(t.bounds) && t.id !in fresh && t.id !in raiseAgain
        val rule = Rules.resolve(t.pkg, Prefs.rules)
        val byRule = rule?.takeIf { it.float == FloatMode.Always }
        val tile = if (tilingEnabled && t.id !in floating && t.id !in minimized && byRule == null) tileFor(t) else null
        // A previously managed window whose mode/stacking drifted keeps its own intended rectangle
        // (including dragged floating bounds or a user-exited fullscreen), not a fresh launch guess.
        val preserved = if (t.id in commandedBounds) intendedTargetFor(t, guardFrames()) else null
        val ruleFullscreen = rule?.fullscreen == true && t.id in fresh && t.id !in ruleFullscreenApplied
        val raw = preserved ?: when {
            ruleFullscreen -> Rect(screen)
            keep -> t.bounds
            tile != null -> tile
            rule?.maximize == true -> workArea
            byRule != null -> ruleBounds(byRule)
            Prefs.maximized(t.pkg) -> workArea
            else -> fit(Prefs.bounds(t.pkg) ?: defaultBounds())
        }
        // Fullscreen is the whole display even when the app also has a max-width rule.
        val target = if (t.id == fullscreenId || ruleFullscreen) raw else clampMaxWidth(raw, t.pkg)
        applyManagedWindow(t, target)
        if (t.mode == Desk.MODE_WINDOW) onTop.add(t.id)
        if (ruleFullscreen && ruleFullscreenApplied.add(t.id)) {
            enterFullscreen(t)
        }
        if (t.id in fresh || t.id in raiseAgain) kicks.putIfAbsent(t.id, 0)
        if (fresh.remove(t.id) || t.id in raiseAgain) {
            // Raise it now, and once more after the mode switch has landed.
            ShellClient.request("focus", t.id)
            if (!raiseAgain.remove(t.id)) raiseAgain.add(t.id)
        }
        svc.scheduleRefresh(120)
        return
    }
    normalized.add(t.id)
    attempts.remove(t.id)
    kicks[t.id]?.let { done ->
        // A freshly launched/converted window on HyperOS keeps the surface crop and layout of its
        // initial launch size until its bounds really change after the launch animation settles.
        // Nudge it by two pixels and back: once early, once after the launch animation finishes.
        if (fullscreenId == t.id) {
            kicks.remove(t.id)
            return@let
        }
        val age = SystemClock.uptimeMillis() - (firstSeen.getOrPut(t.id) { SystemClock.uptimeMillis() })
        val due = if (done == 0) 250 else 1100
        if (decor.owns(t.id) || !onScreen(t.bounds)) return@let
        if (age >= due) {
            val b = (if (tilingEnabled && t.id !in floating) tileFor(t) else null) ?: Rect(t.bounds)
            ShellClient.request("resize", t.id, b.left, b.top, b.right + 2, b.bottom)
            ui.postDelayed({
                if (stopped) return@postDelayed
                val live = tasks.firstOrNull { it.id == t.id } ?: return@postDelayed
                if (live.id in minimized || live.id in wsParked || live.id in sanitizing || decor.owns(live.id)) return@postDelayed
                val target = (if (tilingEnabled && live.id !in floating) tileFor(live) else null) ?: b
                ShellClient.request("resize", live.id, target.left, target.top, target.right, target.bottom)
            }, 90)
            if (done >= 1) kicks.remove(t.id) else kicks[t.id] = done + 1
        }
        svc.scheduleRefresh(200)
    }
    if (t.bounds.left >= displayBounds.width() && !decor.owns(t.id)) {
        // Left parked off-screen by an interrupted transition: bring it back (the active guard
        // reconciles to the snapshotted target in this same refresh instead).
        if (guardTracker.active(SystemClock.uptimeMillis())) return
        val target = (if (t.id in commandedBounds) intendedTargetFor(t, guardFrames()) else null)
            ?: fit(Prefs.bounds(t.pkg) ?: defaultBounds())
        noteCommanded(t.id, target)
        ShellClient.request("resize", t.id, *rectArgs(target))
        svc.scheduleRefresh(120)
        return
    }
}

/** False for windows parked off-screen (minimized, or mid-transition). */
internal fun Desk.onScreen(b: Rect) = b.left < displayBounds.width() && b.right > 0 && b.top < workArea.bottom

internal fun Desk.isHome(pkg: String) = pkg == "com.miui.home" || pkg == homePkg

/** A sane opening rectangle: fully inside the work area, and never a stale near-full-screen one. */
internal fun Desk.fit(r: Rect): Rect {
    val wa = workArea
    if (r.width() >= wa.width() * 0.95f && r.height() >= wa.height() * 0.95f) return defaultBounds()
    val w = minOf(r.width(), wa.width())
    val h = minOf(r.height(), wa.height())
    val l = r.left.coerceIn(wa.left, wa.right - w)
    val t = r.top.coerceIn(wa.top, wa.bottom - h)
    return Rect(l, t, l + w, t + h)
}

private fun Desk.accessibilityPackages(): List<String> = try {
    val windows = svc.windowsOnAllDisplays.get(id) ?: emptyList()
    windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { it.root?.packageName?.toString() }
        .filter { it != "com.miui.home" && it != ctx.packageName }.distinct()
} catch (e: Exception) { emptyList() }

/** Taskbar entries: pinned apps first, then other running apps. */
internal fun Desk.computeEntries(): List<BarEntry> {
    val running = if (helper) tasks.map { it.pkg }.distinct() else fallbackPkgs
    val pinned = Prefs.pinned.filter { Apps.get(ctx, it) != null }
    return (pinned + running.filter { it !in pinned }).map { pkg ->
        val t = tasks.filter { it.pkg == pkg }
        BarEntry(pkg, pkg in running, t.any { it.id == topId }, pkg in pinned)
    }
}

// ---- geometry ----

internal fun Desk.rectArgs(r: Rect): Array<Any> = arrayOf(r.left, r.top, r.right, r.bottom)

/** True for maximized rectangles, which are states rather than sizes worth remembering. */
private fun Desk.isLayout(r: Rect) = isMaximized(r)

internal fun Desk.defaultBounds(): Rect {
    val wa = workArea
    val h = (wa.height() * 0.82f).toInt()
    val w = minOf((wa.width() * 0.62f).toInt(), (h * 1.6f).toInt())
    val step = dp(36) * (launches++ % 6)
    val l = wa.left + (wa.width() - w) / 2 - dp(90) + step
    val t = maxOf(wa.top, wa.top + (wa.height() - h) / 2 - dp(40) + step)
    return Rect(l, t, l + w, t + h)
}

/** A centred window over the work area: the opening shape for apps a rule floats. */
private fun Desk.centerBounds(frac: Float = 0.7f): Rect {
    val wa = workArea
    val w = (wa.width() * frac).toInt()
    val h = (wa.height() * frac).toInt()
    val l = wa.left + (wa.width() - w) / 2
    val t = wa.top + (wa.height() - h) / 2
    return Rect(l, t, l + w, t + h)
}

/** Where a rule-floated window opens: its remembered size, or centred. */
private fun Desk.ruleBounds(rule: AppRule): Rect =
    fit((if (rule.remember) Prefs.bounds(rule.pkg) else null) ?: centerBounds())

internal fun Desk.maxWidthPx(pkg: String): Int {
    val maxDp = Rules.resolve(pkg, Prefs.rules)?.maxWidth ?: 0
    return if (maxDp > 0) dp(maxDp) else 0
}

/** Predict the tile rectangle a newly launched window will receive on the active workspace. */
internal fun Desk.nextTileBounds(pkg: String): Rect? {
    if (!tilingEnabled) return null
    val kind = LayoutKind.of(Prefs.wsLayout(workspace))
    if (kind == LayoutKind.Floating) return null
    val current = layoutFrames()
    val frames = LayoutEngine.layout(
        kind, Box(deskArea.left, deskArea.top, deskArea.right, deskArea.bottom),
        current.size + 1, ratio = wsRatio[workspace] ?: Prefs.wsRatio(workspace), masterCount = 1,
        gap = if (gapsEnabled) dp(5) else 0, outerGap = if (gapsEnabled) dp(6) else 0,
        maxWidths = current.map { maxWidthPx(it.first.pkg) } + maxWidthPx(pkg),
    )
    val f = frames.lastOrNull() ?: return null
    return Rect(f.left, f.top, f.right, f.bottom)
}

/** Center [r] horizontally within itself if [pkg] has a max-width rule narrower than [r]. */
internal fun Desk.clampMaxWidth(r: Rect, pkg: String): Rect {
    val maxPx = maxWidthPx(pkg)
    if (maxPx <= 0 || r.width() <= maxPx) return r
    val l = r.left + (r.width() - maxPx) / 2
    return Rect(l, r.top, l + maxPx, r.bottom)
}

/** Where a new window of [pkg] opens, before adoption refines it. */
private fun Desk.initialBounds(pkg: String): Rect {
    val rule = Rules.resolve(pkg, Prefs.rules)
    val r = when {
        rule?.fullscreen == true -> Rect(screen)
        rule?.maximize == true -> workArea
        rule?.float == FloatMode.Always -> ruleBounds(rule)
        tilingEnabled -> nextTileBounds(pkg) ?: fit(Prefs.bounds(pkg) ?: defaultBounds())
        else -> fit(Prefs.bounds(pkg) ?: defaultBounds())
    }
    return if (rule?.fullscreen == true) r else clampMaxWidth(r, pkg)
}

fun Desk.resizeFocused(dx: Int, dy: Int) {
    val t = focusedTask() ?: return
    if (t.id == fullscreenId || t.id == maximizedId) return
    val b = t.bounds
    val area = workArea
    val minW = dp(220)
    val minH = dp(160)
    val left = b.left.coerceIn(area.left, (area.right - minW).coerceAtLeast(area.left))
    val top = b.top.coerceIn(area.top, (area.bottom - minH).coerceAtLeast(area.top))
    val right = (b.right + dx).coerceIn(left + minW, area.right)
    val bottom = (b.bottom + dy).coerceIn(top + minH, area.bottom)
    val r = clampMaxWidth(Rect(left, top, right, bottom), t.pkg)
    noteCommanded(t.id, r)
    ShellClient.request("resize", t.id, *rectArgs(r))
    svc.scheduleRefresh(40)
}

// ---- actions ----

/** Covers the whole work area (our maximize) or the whole display (Xiaomi's own fullscreen). */
fun Desk.isMaximized(b: Rect) = workArea.let { b.left <= it.left && b.top <= it.top && b.right >= it.right && b.bottom >= it.bottom }

fun Desk.focusedTask(): Task? = tasks.firstOrNull { it.id == topId }

/** The size a maximized or snapped window returns to, if it is currently in one of those states. */
fun Desk.normalSizeFor(t: Task): Rect? {
    val b = t.bounds
    if (!isLayout(b)) return null
    return restore[t.id] ?: Prefs.bounds(t.pkg) ?: defaultBounds()
}

fun Desk.rememberNormal(t: Task, r: Rect) {
    if (!isLayout(r)) restore[t.id] = Rect(r)
}

/** Put the window there now, with no transition (used by drags, which draw their own). */
fun Desk.applyBounds(t: Task, r: Rect) {
    val target = if (t.id == fullscreenId) r else clampMaxWidth(r, t.pkg)
    minimized.remove(t.id)
    if (!isLayout(target) && onScreen(target) && target.top >= workArea.top) Prefs.saveBounds(t.pkg, target)
    Prefs.setMaximized(t.pkg, isMaximized(target))
    noteCommanded(t.id, target)
    ShellClient.request("resize", t.id, *rectArgs(target))
    if (t.id != topId) ShellClient.request("focus", t.id)
    svc.scheduleRefresh(60)
}

fun Desk.launch(pkg: String) {
    hideMenu()
    revealDock(false)
    val existing = tasks.filter { it.pkg == pkg }
    val clean = existing.firstOrNull { LaunchPolicy.isCleanManaged(it.mode, it.ffmode, it.id in legacyFreeform, miuiFreeformAvailable) }
    if (clean != null) {
        activate(clean)
        return
    }
    val legacy = existing.firstOrNull()
    if (legacy != null) {
        // Existing task came from outside Desk (or is already flagged): on MIUI try to clean its
        // freeform tracking instead of just focusing it, which would keep the stale tracked id alive.
        // On stock AOSP activate it normally; adopt converts a mode-5 freeform window to mode 6 + bounds.
        if (LaunchPolicy.shouldMigrateOnLaunch(legacy.mode, legacy.ffmode, legacy.id in legacyFreeform, miuiFreeformAvailable)) {
            migrateTask(legacy, activateAfter = true)
        } else {
            activate(legacy)
        }
        return
    }
    launchFresh(pkg)
}

/** Resolve the enabled launcher alias fresh every time, launch clean, and give migration a short grace period. */
private fun Desk.launchFresh(pkg: String) {
    val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        startWindow(intent, initialBounds(pkg))
        pendingClean[pkg] = SystemClock.uptimeMillis()
    } catch (e: Exception) {
        Log.w("Omadesk", "launch $pkg failed", e)
    }
    svc.scheduleRefresh(150)
}

private fun Desk.recentlyLaunchedClean(pkg: String): Boolean {
    val at = pendingClean[pkg] ?: return false
    if (SystemClock.uptimeMillis() - at > 1500) {
        pendingClean.remove(pkg)
        return false
    }
    return true
}

private fun Desk.inPlaceMigrationAllowedNow(t: Task): Boolean = LaunchPolicy.inPlaceMigrationAllowed(
    minimized = t.id in minimized,
    parked = t.id in wsParked,
    groupHidden = t.id in groupHidden,
    fullscreen = t.id == fullscreenId,
    maximized = t.id == maximizedId,
    activeWorkspace = workspaceOf(t) == workspace,
    onScreen = t.visible && onScreen(t.bounds),
)

internal fun Desk.shouldAutoMigrate(t: Task): Boolean =
    !stopped && helper && inPlaceMigrationAllowedNow(t) && !recentlyLaunchedClean(t.pkg)

/** Logical on-screen target for the temporary mode-6 bounds after the mode-1 cleanup pass. */
private fun Desk.migrationBounds(t: Task): Rect {
    val desired = intendedTargetFor(t, guardFrames()) ?: when {
        t.id in minimized -> minimized[t.id]
        t.id in wsParked -> savedWs[t.id]
        t.id == fullscreenId -> Rect(screen)
        t.id == maximizedId -> deskArea
        t.id in floating || t.id == scratchpadId ->
            if (onScreen(t.bounds)) t.bounds else savedFloat[t.id] ?: Prefs.bounds(t.pkg)
        tilingEnabled -> tileFor(t) ?: nextTileBounds(t.pkg) ?: Prefs.bounds(t.pkg)
        else -> if (onScreen(t.bounds)) t.bounds else Prefs.bounds(t.pkg)
    }
    val safe = desired?.takeIf { it.width() > 0 && it.height() > 0 && onScreen(it) } ?: initialBounds(t.pkg)
    return clampMaxWidth(safe, t.pkg)
}

/**
 * Move a legacy MIUI-freeform task into managed multi-window mode. First try ShellServer's in-place
 * sanitize (mode 1 lets WMShell clean its freeform bookkeeping, then mode 6 + bounds); if that fails or
 * is unavailable, only a task sitting on its launcher root is safely relaunched through Desk's clean
 * options. Hidden/parked/fullscreen/maximized tasks are never passed through the fullscreen cleanup;
 * an explicit launch activates them normally and keeps them flagged for defensive recovery.
 */
internal fun Desk.migrateTask(t: Task, activateAfter: Boolean) {
    if (stopped) return
    if (t.id in sanitizing) {
        // The user clicked an app whose migration is still in flight: remember to raise it when done.
        if (activateAfter) pendingActivate.add(t.id)
        svc.scheduleRefresh(120)
        return
    }
    val wantActivate = activateAfter || pendingActivate.remove(t.id)
    if (!helper || !inPlaceMigrationAllowedNow(t)) {
        if (wantActivate) tasks.firstOrNull { it.id == t.id }?.let(::activate)
        svc.scheduleRefresh(150)
        return
    }
    if (migrationBudget.claimInPlace(t.id)) {
        // Compute the target before marking sanitizing so layoutFrames/tileFor still see this task's
        // normal tile; then record it on success so the next refresh/adopt keeps the same rectangle.
        val bounds = migrationBounds(t)
        sanitizing.add(t.id)
        ShellClient.requestSlow("sanitize", t.id, *rectArgs(bounds)) { r ->
            if (stopped) return@requestSlow
            sanitizing.remove(t.id)
            val activate = activateAfter || pendingActivate.remove(t.id)
            when (LaunchPolicy.parseSanitize(r)) {
                LaunchPolicy.SanitizeResult.OK -> {
                    legacyFreeform.remove(t.id)
                    migrationBusyRetries.remove(t.id)
                    recordCommanded(t.id, bounds)
                    if (activate) tasks.firstOrNull { it.id == t.id }?.let(::activate)
                    svc.scheduleRefresh(80)
                }
                LaunchPolicy.SanitizeResult.GONE -> {
                    legacyFreeform.remove(t.id)
                    migrationBusyRetries.remove(t.id)
                    if (activate) tasks.firstOrNull { it.id == t.id }?.let(::activate)
                    svc.scheduleRefresh(80)
                }
                LaunchPolicy.SanitizeResult.BUSY -> onSanitizeBusy(t, activate)
                LaunchPolicy.SanitizeResult.FAILED -> {
                    Log.w("Omadesk", "freeform migration failed for task ${t.id} (${t.pkg}): $r")
                    fallbackMigration(t, activate)
                }
            }
        }
        return
    }
    fallbackMigration(t, wantActivate)
}

private const val MAX_MIGRATION_BUSY_RETRIES = 3

private fun Desk.onSanitizeBusy(t: Task, activateAfter: Boolean) {
    migrationBudget.releaseInPlace(t.id)
    val tries = (migrationBusyRetries[t.id] ?: 0) + 1
    migrationBusyRetries[t.id] = tries
    if (tries > MAX_MIGRATION_BUSY_RETRIES) {
        migrationAttempted.add(t.id)
        if (activateAfter) tasks.firstOrNull { it.id == t.id }?.let(::activate)
        svc.scheduleRefresh(150)
        return
    }
    // Another task's sanitize owns the helper lock: try again shortly without consuming the budget.
    migrationAttempted.remove(t.id)
    if (activateAfter) tasks.firstOrNull { it.id == t.id }?.let(::activate)
    svc.scheduleRefresh(180)
}

private fun Desk.fallbackMigration(t: Task, activateAfter: Boolean) {
    if (stopped) return
    if (helper && canCleanRelaunch(t) && migrationBudget.claimRelaunch(t.pkg)) {
        closeAndRelaunchClean(t, activateAfter)
        return
    }
    if (activateAfter) tasks.firstOrNull { it.id == t.id }?.let(::activate)
    svc.scheduleRefresh(120)
}

private fun Desk.canCleanRelaunch(t: Task): Boolean {
    if (t.pkg.isEmpty() || isHome(t.pkg)) return false
    val intent = ctx.packageManager.getLaunchIntentForPackage(t.pkg) ?: return false
    val comp = intent.component ?: return false
    val pkg = comp.packageName.ifEmpty { t.pkg }
    val target = try {
        ctx.packageManager.getActivityInfo(comp, 0).targetActivity
    } catch (_: Exception) {
        null
    }
    return LaunchPolicy.canCleanRelaunch(t.topCls, pkg, comp.className, target)
}

private fun Desk.closeAndRelaunchClean(t: Task, activateAfter: Boolean) {
    // The old task must really be gone before the clean launch, or a singleTask launcher would simply
    // reuse it and keep its stale MIUI bookkeeping. Keep legacyFreeform until it leaves the task list.
    ShellClient.request("close", t.id) { r ->
        if (stopped) return@request
        if (!LaunchPolicy.closeRemovedTask(r)) {
            Log.w("Omadesk", "could not close legacy task ${t.id} for clean relaunch (reply=$r)")
            abortRelaunch(t, activateAfter)
            return@request
        }
        awaitTaskGone(t.id, SystemClock.uptimeMillis() + 750) { gone ->
            if (stopped) return@awaitTaskGone
            if (!gone) {
                Log.w("Omadesk", "legacy task ${t.id} still present after close; aborting clean relaunch")
                abortRelaunch(t, activateAfter)
            } else {
                launchFresh(t.pkg)
            }
        }
    }
}

private fun Desk.abortRelaunch(t: Task, activateAfter: Boolean) {
    if (activateAfter) tasks.firstOrNull { it.id == t.id }?.let(::activate)
    svc.scheduleRefresh(150)
}

/** Poll bounded for the old task id to disappear before starting its replacement. */
private fun Desk.awaitTaskGone(taskId: Int, deadline: Long, onDone: (Boolean) -> Unit) {
    ShellClient.tasks(id) { list ->
        if (stopped) return@tasks
        if (list != null && list.none { it.id == taskId }) {
            onDone(true)
            return@tasks
        }
        if (SystemClock.uptimeMillis() >= deadline) {
            onDone(false)
            return@tasks
        }
        ui.postDelayed({ if (!stopped) awaitTaskGone(taskId, deadline, onDone) }, 80)
    }
}

/** Taskbar click: open the app, bring it forward, step through its windows, or minimize it if it is already in front. */
fun Desk.onBarClick(pkg: String) {
    val mine = tasks.filter { it.pkg == pkg }
    val top = mine.firstOrNull { it.id == topId }
    when {
        mine.isEmpty() -> launch(pkg)
        top == null -> activate(mine.minByOrNull { zOrder.indexOf(it.id) } ?: mine.first())
        mine.size > 1 -> activate(mine[(mine.indexOf(top) + 1) % mine.size])
        else -> minimize(top)
    }
}

fun Desk.activate(t: Task) {
    revealDock(false)
    if (workspaceOf(t) != workspace) switchWorkspace(workspaceOf(t))
    // A tab clicked in the taskbar, dock or overview becomes its group's shown tab.
    groupOf[t.id]?.let { g -> groupActive[g] = t.id; syncGroupVisibility(g) }
    wsParked.remove(t.id)
    savedWs.remove(t.id)
    minimized.remove(t.id)?.let { r ->
        val target = fit(r)
        noteCommanded(t.id, target)
        ShellClient.request("resize", t.id, *rectArgs(target))
    }
    ShellClient.request("focus", t.id)
    svc.scheduleRefresh(60)
    requestLayout()
}

fun Desk.minimize(t: Task) {
    if (t.id in minimized) return
    val b = t.bounds
    val toward = Rect(b.centerX() - dp(60), deskArea.bottom - dp(8), b.centerX() + dp(60), deskArea.bottom + dp(40))
    decor.vanish(t, toward) {
        minimized[t.id] = Rect(b)
        forgetCommanded(t.id)
        val y = displayBounds.height() + dp(200)
        ShellClient.request("resize", t.id, b.left, y, b.right, y + b.height())
        tasks.firstOrNull { it.id != t.id && it.id !in minimized && it.id !in groupHidden && it.visible }?.let { ShellClient.request("focus", it.id) }
        svc.scheduleRefresh(60)
        requestLayout()
    }
}

fun Desk.close(t: Task) {
    decor.vanish(t, null) {
        ShellClient.request("close", t.id)
        forgetCommanded(t.id)
        forgetGroupMember(t.id)
        svc.scheduleRefresh(80)
    }
}

internal fun Desk.place(t: Task, r: Rect) {
    val target = clampMaxWidth(r, t.pkg)
    if (t.id in minimized) applyBounds(t, target) else decor.animateTo(t, target)
}

fun Desk.toggleMaximize(t: Task) {
    if (tilingEnabled && t.id !in floating) {
        if (maximizedId == t.id) {
            maximizedId = -1
            layoutNow()
        } else {
            maximizedId = t.id
            place(t, deskArea)
        }
        return
    }
    if (isMaximized(t.bounds)) {
        place(t, restore.remove(t.id) ?: Prefs.bounds(t.pkg) ?: defaultBounds())
    } else {
        rememberNormal(t, t.bounds)
        place(t, workArea)
    }
}

fun Desk.restoreSize(t: Task) = place(t, restore.remove(t.id) ?: Prefs.bounds(t.pkg) ?: defaultBounds())

fun Desk.showDesktop() {
    hideMenu(); hideQuick(); hideHelp(); hideThemePicker(); hideClipboard(); hideOverview(); dismissPopup(); hideTip()
    if (fullscreenId != -1) exitFullscreen()
    val here = tasks.filter { workspaceOf(it) == workspace && it.id !in wsParked && it.id !in groupHidden }
    val open = here.filter { it.id !in minimized }
    if (open.isEmpty()) {
        here.forEach(::activate)
        if (here.isNotEmpty()) showOsd("Restored windows")
    } else {
        open.forEach(::minimize)
        showOsd("Desktop")
    }
}

fun Desk.navigateBack() {
    when {
        quakeOpen -> hideQuake()
        switcherOpen -> switchCancel()
        pickerOpen -> closePicker()
        regionOpen -> closeRegion()
        overviewOpen -> hideOverview()
        helpOpen -> hideHelp()
        menuOpen -> if (!menuBack()) hideMenu()
        appsOpen -> hideMenu()
        quickOpen -> hideQuick()
        themeOpen -> hideThemePicker()
        clipboardOpen -> hideClipboard()
        else -> sendKey(KeyEvent.KEYCODE_BACK)
    }
}

fun Desk.back() = navigateBack()

fun Desk.togglePin(pkg: String) {
    val p = Prefs.pinned
    Prefs.pinned = if (pkg in p) p - pkg else p + pkg
    entries = computeEntries()
}

/** Drag-to-reorder in the dock: [order] is the visible pinned apps in their new order. */
fun Desk.reorderPinned(order: List<String>) {
    val p = Prefs.pinned
    var i = 0
    val merged = p.map { if (it in order && i < order.size) order[i++] else it }
    if (merged == p) return
    Prefs.pinned = merged
    entries = computeEntries()
}
