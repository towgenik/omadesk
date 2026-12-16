package dev.omadesk.config

/** What a rule does with an app's windows: nothing in particular, always float, or never float. */
enum class FloatMode { Default, Always, Never }

/**
 * One per-app window rule. Each action is an opinion only when it is set ([FloatMode.Default],
 * workspace 0, false); [Rules.resolve] takes each action from the first rule that has one.
 */
data class AppRule(
    val pkg: String,
    val float: FloatMode = FloatMode.Default,
    val workspace: Int = 0,
    val remember: Boolean = false,
    val maximize: Boolean = false,
    /** Per-app density DPI override: 0 = monitor default, -1 = match phone (Display 0) DPI, >0 = explicit DPI. */
    val dpi: Int = 0,
    /** Maximum width in dp: 0 = default/inherit, -1 = explicitly off/unlimited (overrides shipped), > 0 = max width in dp. */
    val maxWidth: Int = 0,
    /** Open new windows in full screen (whole display, hiding the bar). */
    val fullscreen: Boolean = false,
) {
    val isEmpty get() = float == FloatMode.Default && workspace == 0 && !remember && !maximize && dpi == 0 && maxWidth == 0 && !fullscreen
}

/**
 * Matching and precedence for window rules, kept free of Android types so it can be unit-tested.
 * User rules beat the shipped defaults; within each list the first rule with an opinion wins.
 */
object Rules {
    /** The shipped rules: system settings, installers, and permission prompts float automatically. */
    val shipped = listOf(
        AppRule("com.android.settings", float = FloatMode.Always),
        AppRule("com.android.packageinstaller", float = FloatMode.Always),
        AppRule("com.google.android.packageinstaller", float = FloatMode.Always),
        AppRule("com.miui.packageinstaller", float = FloatMode.Always),
        AppRule("com.android.permissioncontroller", float = FloatMode.Always),
    )

    /**
     * The actions for [pkg]: the user's rules first (in order), then [defaults], each action taken
     * from the first rule that sets it. Null when no rule matches.
     */
    fun resolve(pkg: String, user: List<AppRule>, defaults: List<AppRule> = shipped): AppRule? {
        val matching = user.filter { it.pkg == pkg } + defaults.filter { it.pkg == pkg }
        if (matching.isEmpty()) return null
        var float = FloatMode.Default
        var workspace = 0
        var remember = false
        var maximize = false
        var dpi = 0
        var maxWidth = 0
        var fullscreen = false
        for (r in matching) {
            if (float == FloatMode.Default) float = r.float
            if (workspace == 0) workspace = r.workspace
            remember = remember || r.remember
            maximize = maximize || r.maximize
            if (dpi == 0) dpi = r.dpi
            if (maxWidth == 0) maxWidth = r.maxWidth
            fullscreen = fullscreen || r.fullscreen
        }
        return AppRule(pkg, float, workspace, remember, maximize, dpi, maxWidth, fullscreen)
    }

    /** The user's rule for [pkg], or an empty one to start editing from. */
    fun of(user: List<AppRule>, pkg: String): AppRule = user.firstOrNull { it.pkg == pkg } ?: AppRule(pkg)

    /** Replace the rule for its package, or drop it when it has no actions left. */
    fun put(user: List<AppRule>, rule: AppRule): List<AppRule> =
        user.filter { it.pkg != rule.pkg } + listOfNotNull(rule.takeUnless { it.isEmpty })

    fun remove(user: List<AppRule>, pkg: String): List<AppRule> = user.filter { it.pkg != pkg }

    fun hasShippedMaxWidth(pkg: String, defaults: List<AppRule> = shipped): Boolean =
        defaults.any { it.pkg == pkg && it.maxWidth > 0 }

    /** One line for the settings list. */
    fun summary(r: AppRule): String {
        val parts = ArrayList<String>()
        when (r.float) {
            FloatMode.Always -> parts += "floats"
            FloatMode.Never -> parts += "never floats"
            FloatMode.Default -> {}
        }
        if (r.workspace > 0) parts += "opens on workspace ${r.workspace}"
        if (r.remember) parts += "remembers its size"
        if (r.maximize) parts += "maximizes"
        if (r.fullscreen) parts += "full screen"
        if (r.dpi < 0) parts += "phone DPI"
        else if (r.dpi > 0) parts += "${r.dpi} DPI"
        if (r.maxWidth < 0) parts += "no max width"
        else if (r.maxWidth > 0) parts += "max ${r.maxWidth}dp wide"
        return if (parts.isEmpty()) "no actions" else parts.joinToString(" · ")
    }
}
