package dev.omadesk.wm

import kotlin.math.abs
import kotlin.math.min

/** What the freeform guard should ask the helper to do for one drifted task. */
enum class RecoveryAction { NONE, RESIZE, WINDOW_MODE }

/**
 * One active desktop task as seen by the guard during a refresh. [intended] is computed from Desk's
 * own model (layout frames, fullscreen/maximized areas, or the last bounds Desk commanded) and is
 * never copied from a possibly MIUI-corrupted observation.
 */
data class GuardTask(
    val id: Int,
    val bounds: Box,
    val mode: Int,
    val intended: Box?,
    /** Active, normalized, visible, on this workspace, not in transit/decor/kicks. */
    val eligible: Boolean,
    /** No recent Desk command: ready for the slower passive drift watchdog. */
    val settled: Boolean,
)

data class GuardCommand(val id: Int, val action: RecoveryAction, val target: Box)

data class GuardPlan(
    val commands: List<GuardCommand> = emptyList(),
    /** A first sighting was recorded; probe once more shortly to confirm a persistent rewrite. */
    val confirmSoon: Boolean = false,
)

/**
 * A display's configuration snapshot, pure so DeskService's change classification can be unit-tested
 * without Android framework objects.
 */
data class DisplaySig(
    val id: Int,
    val width: Int,
    val height: Int,
    val density: Int,
    val rotation: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRate: Float,
) {
    fun sameMetrics(o: DisplaySig): Boolean =
        id == o.id && width == o.width && height == o.height && density == o.density &&
            rotation == o.rotation && physicalWidth == o.physicalWidth && physicalHeight == o.physicalHeight &&
            abs(refreshRate - o.refreshRate) < 0.01f

    /** True on display-0 rotation, the trigger for MIUI's freeform bounds rewrite. */
    fun phoneRotationFrom(prev: DisplaySig?): Boolean =
        id == 0 && prev != null && prev.id == 0 && rotation != prev.rotation

    /** Any display-0 configuration change that can cause MIUI to adjust secondary-display tasks. */
    fun phoneConfigChangedFrom(prev: DisplaySig?): Boolean =
        id == 0 && prev != null && prev.id == 0 &&
            (rotation != prev.rotation || width != prev.width || height != prev.height || density != prev.density)

    /**
     * True when a non-default display's geometry/orientation/density changed and the desk/bridge needs
     * to relayout/resize. A refresh-rate-only change returns false.
     */
    fun geometryChangedFrom(prev: DisplaySig?): Boolean =
        prev != null && prev.id == id &&
            (width != prev.width || height != prev.height || density != prev.density ||
                rotation != prev.rotation || physicalWidth != prev.physicalWidth || physicalHeight != prev.physicalHeight)

    fun rotationChangedFrom(prev: DisplaySig?): Boolean =
        prev != null && prev.id == id && rotation != prev.rotation
}

/** Stateless thresholds and drift math for the recovery guard. */
object DeskGuardPolicy {
    const val MODE_WINDOW = 6
    const val DEFAULT_SLOP_PX = 4
    const val MAX_ROTATION_ATTEMPTS = 3
    const val MAX_WATCHDOG_ATTEMPTS = 3
    const val RECOVERY_WINDOW_MS = 3_000L
    const val MIN_RETRY_GAP_MS = 200L
    const val SETTLE_MS = 900L
    const val WATCHDOG_SIGHTINGS = 2
    const val WATCHDOG_MIN_GAP_MS = 100L
    const val WATCHDOG_BASE_COOLDOWN_MS = 1_500L
    const val WATCHDOG_MAX_COOLDOWN_MS = 12_000L
    const val PROTECT_MS = 2_000L
    /** Grace before a missing task's guard state is forgotten. */
    const val ABSENT_GRACE_MS = 2_000L
    /** Bounded window after a Desk command during which an off-screen sighting may be MIUI corruption. */
    const val AUTO_MINIMIZE_GRACE_MS = 2_000L

    /** Debounced, bounded verification probes after a phone display/config change. */
    val RECOVERY_PASS_DELAYS_MS = longArrayOf(120L, 520L, 1_100L)

    fun drifted(observed: Box, intended: Box, slop: Int): Boolean =
        abs(observed.left - intended.left) > slop ||
            abs(observed.top - intended.top) > slop ||
            abs(observed.right - intended.right) > slop ||
            abs(observed.bottom - intended.bottom) > slop

    fun action(observed: Box, mode: Int, intended: Box?, slop: Int = DEFAULT_SLOP_PX): RecoveryAction {
        if (intended == null) return RecoveryAction.NONE
        if (mode != MODE_WINDOW) return RecoveryAction.WINDOW_MODE
        return if (drifted(observed, intended, slop)) RecoveryAction.RESIZE else RecoveryAction.NONE
    }

    /**
     * True while an off-screen sighting may be MIUI rewriting bounds rather than a real minimize.
     * Holds during an active recovery/protection/suspect window, or briefly after Desk commanded the
     * task; after that grace, legitimate off-screen/minimized behavior must work again.
     */
    fun holdsAutoMinimize(
        trackerActive: Boolean,
        protectedTask: Boolean,
        suspectTask: Boolean,
        commandedAt: Long,
        now: Long,
        targetTop: Int?,
        screenHeight: Int,
        targetOnScreen: Boolean,
        graceMs: Long = AUTO_MINIMIZE_GRACE_MS,
    ): Boolean {
        if (trackerActive || protectedTask || suspectTask) return true
        if (targetTop == null || !targetOnScreen) return false
        if (commandedAt <= 0L || now < commandedAt || now - commandedAt > graceMs) return false
        return targetTop < screenHeight
    }
}

/**
 * Pure, clock-injected state machine for the guarded recovery pass.
 *
 * - [beginRotation] starts a debounced recovery epoch for phone display-0 rotation/config changes.
 *   [planRotation] re-applies drifted targets immediately (bounded by [maxRotationAttempts] and a
 *   retry gap) and protects those tasks from auto-minimize/auto-float misinterpretation.
 * - Outside that window, [planWatchdog] catches rewrites that did not produce a rotation event. It
 *   requires [watchdogSightings] stable mismatching refreshes and backs off after each attempt, so
 *   transient launch/animation/frame differences never become resize loops.
 */
class GuardTracker(
    private val slopPx: Int = DeskGuardPolicy.DEFAULT_SLOP_PX,
    private val maxRotationAttempts: Int = DeskGuardPolicy.MAX_ROTATION_ATTEMPTS,
    private val maxWatchdogAttempts: Int = DeskGuardPolicy.MAX_WATCHDOG_ATTEMPTS,
    private val rotationWindowMs: Long = DeskGuardPolicy.RECOVERY_WINDOW_MS,
    private val minRetryGapMs: Long = DeskGuardPolicy.MIN_RETRY_GAP_MS,
    private val watchdogSightings: Int = DeskGuardPolicy.WATCHDOG_SIGHTINGS,
    private val watchdogMinGapMs: Long = DeskGuardPolicy.WATCHDOG_MIN_GAP_MS,
    private val watchdogBaseCooldownMs: Long = DeskGuardPolicy.WATCHDOG_BASE_COOLDOWN_MS,
    private val watchdogMaxCooldownMs: Long = DeskGuardPolicy.WATCHDOG_MAX_COOLDOWN_MS,
    private val protectMs: Long = DeskGuardPolicy.PROTECT_MS,
) {
    private data class Attempt(val target: Box, val count: Int, val lastAt: Long)
    private data class Watch(val target: Box, val observed: Box, val count: Int, val lastSeenAt: Long)

    var epoch: Long = 0L
        private set

    private var activeUntil = Long.MIN_VALUE
    private val rotationIds = HashSet<Int>()
    private val rotationAttempts = HashMap<Int, Attempt>()
    private val guardCommands = HashMap<Int, Long>()
    private val watch = HashMap<Int, Watch>()
    private val watchdogAttempts = HashMap<Int, Int>()
    private val lastWatchdogAt = HashMap<Int, Long>()

    /** Start a new guarded recovery epoch and return its token. Cancels budget/state from older epochs. */
    fun beginRotation(now: Long, targetIds: Set<Int>): Long {
        epoch++
        activeUntil = now + rotationWindowMs
        rotationIds.clear()
        rotationIds.addAll(targetIds)
        rotationAttempts.clear()
        guardCommands.clear()
        watch.clear()
        watchdogAttempts.clear()
        lastWatchdogAt.clear()
        return epoch
    }

    fun active(now: Long): Boolean = now <= activeUntil

    /** True for snapshot tasks during an active rotation window, and briefly after a guard command. */
    fun isProtected(id: Int, now: Long): Boolean {
        if (now <= activeUntil && id in rotationIds) return true
        val at = guardCommands[id] ?: return false
        return now >= at && now - at <= protectMs
    }

    /** A persistent mismatch has been observed and is waiting for confirmation or retry. */
    fun isSuspect(id: Int): Boolean = watch.containsKey(id)

    /** Desk itself moved/resized [id]: forget stale watchdog sightings and retry budget. */
    fun noteDeskCommand(id: Int) {
        watch.remove(id)
        watchdogAttempts.remove(id)
        lastWatchdogAt.remove(id)
    }

    /** Desk, the user, or workspace visibility removed [id]: drop all guard state for it. */
    fun resetTask(id: Int) {
        watch.remove(id)
        watchdogAttempts.remove(id)
        lastWatchdogAt.remove(id)
        rotationAttempts.remove(id)
        guardCommands.remove(id)
        rotationIds.remove(id)
    }

    fun retainTasks(ids: Set<Int>) {
        rotationIds.retainAll(ids)
        rotationAttempts.keys.retainAll(ids)
        guardCommands.keys.retainAll(ids)
        watch.keys.retainAll(ids)
        watchdogAttempts.keys.retainAll(ids)
        lastWatchdogAt.keys.retainAll(ids)
    }

    /** Every task id currently holding any rotation/watchdog tracking state. */
    fun trackedIds(): Set<Int> = HashSet<Int>().apply {
        addAll(rotationIds)
        addAll(rotationAttempts.keys)
        addAll(guardCommands.keys)
        addAll(watch.keys)
        addAll(watchdogAttempts.keys)
        addAll(lastWatchdogAt.keys)
    }

    fun stop() {
        activeUntil = Long.MIN_VALUE
        rotationIds.clear()
        rotationAttempts.clear()
        guardCommands.clear()
        watch.clear()
        watchdogAttempts.clear()
        lastWatchdogAt.clear()
    }

    /** Plan one debounced rotation-recovery pass. */
    fun planRotation(now: Long, tasks: List<GuardTask>): GuardPlan {
        val commands = ArrayList<GuardCommand>()
        for (t in tasks) {
            if (!t.eligible) continue
            val intended = t.intended ?: continue
            val action = DeskGuardPolicy.action(t.bounds, t.mode, intended, slopPx)
            if (action == RecoveryAction.NONE) continue
            rotationIds.add(t.id)
            val prev = rotationAttempts[t.id]
            val attempt = if (prev != null && prev.target == intended) prev else Attempt(intended, 0, Long.MIN_VALUE)
            if (attempt.count >= maxRotationAttempts) continue
            if (attempt.lastAt != Long.MIN_VALUE && now - attempt.lastAt < minRetryGapMs) continue
            commands.add(GuardCommand(t.id, action, intended))
            rotationAttempts[t.id] = Attempt(intended, attempt.count + 1, now)
            guardCommands[t.id] = now
        }
        return GuardPlan(commands)
    }

    /** Plan one passive drift-probe pass after the rotation window has ended. */
    fun planWatchdog(now: Long, tasks: List<GuardTask>): GuardPlan {
        if (active(now)) return GuardPlan()
        val commands = ArrayList<GuardCommand>()
        var confirmSoon = false
        val seen = HashSet<Int>(tasks.size)
        for (t in tasks) {
            seen.add(t.id)
            val intended = t.intended
            if (!t.eligible || !t.settled || intended == null) {
                watch.remove(t.id)
                continue
            }
            val action = DeskGuardPolicy.action(t.bounds, t.mode, intended, slopPx)
            if (action == RecoveryAction.NONE) {
                watch.remove(t.id)
                watchdogAttempts.remove(t.id)
                lastWatchdogAt.remove(t.id)
                continue
            }
            val attempts = watchdogAttempts[t.id] ?: 0
            if (attempts >= maxWatchdogAttempts) {
                watch.remove(t.id)
                continue
            }
            val prev = watch[t.id]
            val state = if (prev != null && prev.target == intended &&
                !DeskGuardPolicy.drifted(prev.observed, t.bounds, slopPx)
            ) {
                if (now - prev.lastSeenAt >= watchdogMinGapMs) {
                    Watch(prev.target, prev.observed, prev.count + 1, now)
                } else {
                    prev
                }
            } else {
                Watch(intended, t.bounds, 1, now)
            }
            watch[t.id] = state
            val lastAt = lastWatchdogAt[t.id] ?: Long.MIN_VALUE
            if (lastAt != Long.MIN_VALUE && now - lastAt < cooldownFor(attempts)) continue
            if (state.count >= watchdogSightings) {
                commands.add(GuardCommand(t.id, action, intended))
                watchdogAttempts[t.id] = attempts + 1
                lastWatchdogAt[t.id] = now
                guardCommands[t.id] = now
                watch.remove(t.id)
            } else {
                confirmSoon = true
            }
        }
        watch.keys.retainAll(seen)
        watchdogAttempts.keys.retainAll(seen)
        lastWatchdogAt.keys.retainAll(seen)
        return GuardPlan(commands, confirmSoon)
    }

    private fun cooldownFor(attempts: Int): Long {
        if (attempts <= 0) return 0L
        val shift = (attempts - 1).coerceAtMost(10)
        return min(watchdogBaseCooldownMs shl shift, watchdogMaxCooldownMs)
    }
}
