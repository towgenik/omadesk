package dev.omadesk.wm

/**
 * Pure JVM policy for putting windows on the external desktop:
 * - the ActivityOptions bundle extra that asks the system for managed multi-window mode up front,
 * - recognising tasks that MIUI's freeform mode may be tracking,
 * - bounding attempts to migrate an existing task, and
 * - deciding when a clean relaunch is safe (the task is sitting on the app's launcher root).
 *
 * Kept free of Android imports so it can be covered by plain JVM unit tests.
 */
object LaunchPolicy {
    /** `WINDOWING_MODE_MULTI_WINDOW`; MIUI's freeform mode is 5. */
    const val WINDOW_MODE = 6
    const val FREEFORM_MODE = 5

    /** ActivityOptions is parceled from this hidden key; the method that writes it is blacklisted, the key is not. */
    const val WINDOWING_MODE_KEY = "android.activity.windowingMode"

    /** Extra pair(s) every Desk ActivityOptions bundle must carry. */
    fun windowExtras(): Map<String, Int> = mapOf(WINDOWING_MODE_KEY to WINDOW_MODE)

    /** MIUI/HyperOS freeform bookkeeping class; absent on stock AOSP. */
    const val MIUI_FREEFORM_CLASS = "miui.app.MiuiFreeFormManager"

    /**
     * Class presence check without running the class's static initializer. Defaults to the caller's
     * class loader so boot-classpath system/MIUI classes are visible from the app process.
     */
    fun hasClass(className: String, classLoader: ClassLoader? = LaunchPolicy::class.java.classLoader): Boolean =
        try {
            Class.forName(className, false, classLoader)
            true
        } catch (_: Throwable) {
            false
        }

    /** True when MIUI/HyperOS freeform bookkeeping exists in this process; false on stock AOSP. */
    fun miuiFreeformAvailable(): Boolean = hasClass(MIUI_FREEFORM_CLASS)

    /**
     * Manufacturer fallback for HyperOS builds where hidden MIUI classes are not visible to the app
     * process (Redmi/POCO/Xiaomi all report Xiaomi as the manufacturer).
     */
    fun isXiaomiManufacturer(manufacturer: String?): Boolean =
        manufacturer?.trim()?.equals("Xiaomi", ignoreCase = true) == true

    /**
     * True when a task may be in MIUI's freeform bookkeeping. [ffmode] is MIUI's freeform stack
     * window state (-1 when system_server does not expose one; only MIUI builds expose it). Mode 5
     * is stock AOSP's ordinary FREEFORM windowing mode, so it only counts as tracked when
     * [miuiFreeformAvailable] is true. MIUI/WMShell can keep a stale task id after a task's
     * windowing mode has changed to 6 and its stack info has disappeared, so [remembered] keeps a
     * task flagged for the rest of its life once we have seen it tracked.
     */
    fun isFreeformTracked(
        mode: Int,
        ffmode: Int,
        remembered: Boolean,
        miuiFreeformAvailable: Boolean,
    ): Boolean = remembered || ffmode >= 0 || (miuiFreeformAvailable && mode == FREEFORM_MODE)

    /** A task that is already in mode 6 and not remembered as tracked. */
    fun isCleanManaged(
        mode: Int,
        ffmode: Int,
        remembered: Boolean,
        miuiFreeformAvailable: Boolean,
    ): Boolean = mode == WINDOW_MODE && !isFreeformTracked(mode, ffmode, remembered, miuiFreeformAvailable)

    /**
     * Whether a non-clean existing task found by launch should take the MIUI migration path instead
     * of plain activation + adoption. MIUI keeps its previous behavior for every existing task;
     * stock AOSP only migrates on direct MIUI evidence, so an ordinary mode-5 freeform task is
     * activated and adopted into managed mode 6 without sanitize/relaunch.
     */
    fun shouldMigrateOnLaunch(
        mode: Int,
        ffmode: Int,
        remembered: Boolean,
        miuiFreeformAvailable: Boolean,
    ): Boolean = miuiFreeformAvailable || isFreeformTracked(mode, ffmode, remembered, miuiFreeformAvailable)

    /**
     * Normalised class names by which the launcher root of [pkg] can be identified in task info:
     * the resolved launcher component (which may be an activity-alias) and, when it is an alias,
     * the activity it targets. Dynamic aliases are resolved by the caller on every call.
     */
    fun launcherClassNames(pkg: String, launchClass: String?, targetClass: String? = null): Set<String> {
        val out = LinkedHashSet<String>()
        normaliseClass(pkg, launchClass)?.let(out::add)
        normaliseClass(pkg, targetClass)?.let(out::add)
        return out
    }

    private fun normaliseClass(pkg: String, name: String?): String? {
        if (name.isNullOrBlank()) return null
        val n = name.trim()
        return when {
            n.startsWith(".") -> if (pkg.isEmpty()) n else pkg + n
            '.' in n -> n
            pkg.isEmpty() -> n
            else -> "$pkg.$n"
        }
    }

    /**
     * True when [topClass] is the app's launcher root (or the target of the enabled launcher alias).
     * Only then can a clean relaunch recreate the window without losing a deep page/session.
     */
    fun isLauncherRoot(topClass: String, launcherClasses: Set<String>): Boolean =
        topClass.isNotBlank() && topClass in launcherClasses

    /**
     * Whether a clean relaunch of a task is safe: [topClass] must be the actual top activity (callers
     * pass the stale-free `topCls` field, never a base-activity fallback) and must resolve to the app's
     * enabled launcher component or its alias target.
     */
    fun canCleanRelaunch(topClass: String?, pkg: String, launchClass: String?, targetClass: String?): Boolean =
        !topClass.isNullOrBlank() && isLauncherRoot(topClass, launcherClassNames(pkg, launchClass, targetClass))

    enum class SanitizeResult { OK, GONE, BUSY, FAILED }

    /**
     * Parse the helper's `sanitize` reply payload. Only explicit task-gone or completed cleanup may
     * clear migration state; busy/timeout/error stay flagged and retry/fallback without killing state.
     */
    fun parseSanitize(reply: String?): SanitizeResult {
        val head = reply?.trim()?.substringBefore('\t') ?: return SanitizeResult.FAILED
        return when (head) {
            "ok" -> SanitizeResult.OK
            "gone" -> SanitizeResult.GONE
            "busy" -> SanitizeResult.BUSY
            "timeout", "timeout-nofs", "error" -> SanitizeResult.FAILED
            else -> SanitizeResult.FAILED
        }
    }

    /** ShellServer's `close` reply is the literal boolean string of ActivityTaskManager.removeTask. */
    fun closeRemovedTask(reply: String?): Boolean = reply == "true"

    /**
     * In-place sanitize briefly makes the task fullscreen, so it is only allowed for a task that is
     * already visible on the active workspace in normal/floating state. Hidden, parked, fullscreen,
     * maximized or off-workspace tasks keep their state and rely on explicit activation/recovery.
     */
    fun inPlaceMigrationAllowed(
        minimized: Boolean,
        parked: Boolean,
        groupHidden: Boolean,
        fullscreen: Boolean,
        maximized: Boolean,
        activeWorkspace: Boolean,
        onScreen: Boolean,
    ): Boolean = !minimized && !parked && !groupHidden && !fullscreen && !maximized &&
        activeWorkspace && onScreen

    /**
     * Idempotency/bounds for migrating externally-started tasks: at most one in-place transition per
     * task id and at most one clean relaunch per package per service session. Task ids are never reused,
     * and package-level relaunch counts stay for the session so a misbehaving app cannot bounce us in a loop.
     */
    class MigrationBudget(
        private val maxInPlace: Int = 1,
        private val maxRelaunchPerPkg: Int = 1,
    ) {
        private val inPlaceAttempts = HashMap<Int, Int>()
        private val relaunches = HashMap<String, Int>()

        fun claimInPlace(taskId: Int): Boolean {
            val n = inPlaceAttempts[taskId] ?: 0
            if (n >= maxInPlace) return false
            inPlaceAttempts[taskId] = n + 1
            return true
        }

        fun claimRelaunch(pkg: String): Boolean {
            if (pkg.isEmpty()) return false
            val n = relaunches[pkg] ?: 0
            if (n >= maxRelaunchPerPkg) return false
            relaunches[pkg] = n + 1
            return true
        }

        /** Return an in-place attempt that could not start (for example, helper replied busy). */
        fun releaseInPlace(taskId: Int) {
            val n = inPlaceAttempts[taskId] ?: return
            if (n <= 1) inPlaceAttempts.remove(taskId) else inPlaceAttempts[taskId] = n - 1
        }

        fun forgetTask(taskId: Int) {
            inPlaceAttempts.remove(taskId)
        }

        fun activeTaskIds(): Set<Int> = inPlaceAttempts.keys.toSet()

        /** Drop per-task entries whose tasks have gone away; package relaunch counts last for the session. */
        fun retain(activeTaskIds: Set<Int>) {
            inPlaceAttempts.keys.retainAll(activeTaskIds)
        }

        fun reset() {
            inPlaceAttempts.clear()
            relaunches.clear()
        }
    }
}
