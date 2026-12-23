package dev.omadesk.remote

import dev.omadesk.ui.Theme
import java.util.Locale

/**
 * Builds `GET /theme.css` for the Remote Play browser client from the currently selected Omadesk
 * desktop theme, so the controller follows the app palette (including Dynamic / light themes)
 * instead of hard-coding Tokyo Night.
 *
 * Only theme colors are exposed; no ticket, session or host data is ever included. The CSS is
 * served for the local controller page only and is regenerated per request (theme changes show up
 * on the next poll without restarting Remote Play).
 */
object RemoteThemeCss {
    /** Accent-on-color contrast switch, matching `C.onAccent` in UiTheme.kt. */
    const val ON_ACCENT_LUMA_THRESHOLD = 0.6f

    fun build(theme: Theme): String {
        val accentInk = if (luma(theme.accent) > ON_ACCENT_LUMA_THRESHOLD) "#000000" else "#ffffff"
        val ar = channel(theme.accent, 16)
        val ag = channel(theme.accent, 8)
        val ab = channel(theme.accent, 0)
        val dr = channel(theme.danger, 16)
        val dg = channel(theme.danger, 8)
        val db = channel(theme.danger, 0)
        val or = channel(theme.ok, 16)
        val og = channel(theme.ok, 8)
        val ob = channel(theme.ok, 0)
        val tr = channel(theme.text, 16)
        val tg = channel(theme.text, 8)
        val tb = channel(theme.text, 0)
        val sr = channel(theme.stroke, 16)
        val sg = channel(theme.stroke, 8)
        val sb = channel(theme.stroke, 0)
        val strokeA = channel(theme.stroke, 24) / 255f
        val strokeHiA = (strokeA * 2.2f).coerceIn(0.25f, 0.55f)
        val activeMix = if (theme.dark) 0.22f else 0.12f
        val activeRgb = mix(ar, ag, ab, if (theme.dark) 255 else 0, activeMix)
        val scrim = if (theme.dark) "rgba(0, 0, 0, 0.62)" else "rgba(0, 0, 0, 0.38)"
        val scheme = if (theme.dark) "dark" else "light"
        return buildString {
            append("/* Generated from the active Omadesk theme: ${cssEscape(theme.id)} */\n")
            append(":root {\n")
            append("  color-scheme: ").append(scheme).append(";\n")
            append("  --bg: ").append(hex(theme.bg)).append(";\n")
            append("  --bar: ").append(hex(theme.bar)).append(";\n")
            append("  --surface: ").append(hex(theme.surface)).append(";\n")
            append("  --card: ").append(hex(theme.card)).append(";\n")
            append("  --code: ").append(hex(theme.code)).append(";\n")
            append("  --field: ").append(rgba(theme.field)).append(";\n")
            append("  --stroke: ").append(rgba(theme.stroke)).append(";\n")
            append("  --stroke-hi: rgba(").append(sr).append(", ").append(sg).append(", ").append(sb).append(", ").append(f(strokeHiA)).append(");\n")
            append("  --text: ").append(hex(theme.text)).append(";\n")
            append("  --dim: ").append(hex(theme.dim)).append(";\n")
            append("  --muted: rgba(").append(tr).append(", ").append(tg).append(", ").append(tb).append(", 0.74);\n")
            append("  --accent: ").append(hex(theme.accent)).append(";\n")
            append("  --accent-ink: ").append(accentInk).append(";\n")
            append("  --accent-hi: rgb(").append(activeRgb[0]).append(", ").append(activeRgb[1]).append(", ").append(activeRgb[2]).append(");\n")
            append("  --accent-soft: rgba(").append(ar).append(", ").append(ag).append(", ").append(ab).append(", 0.10);\n")
            append("  --accent-line: rgba(").append(ar).append(", ").append(ag).append(", ").append(ab).append(", 0.45);\n")
            append("  --danger: ").append(hex(theme.danger)).append(";\n")
            append("  --danger-soft: rgba(").append(dr).append(", ").append(dg).append(", ").append(db).append(", 0.08);\n")
            append("  --danger-line: rgba(").append(dr).append(", ").append(dg).append(", ").append(db).append(", 0.45);\n")
            append("  --ok: ").append(hex(theme.ok)).append(";\n")
            append("  --ok-line: rgba(").append(or).append(", ").append(og).append(", ").append(ob).append(", 0.45);\n")
            append("  --a: ").append(hex(theme.ok)).append(";\n")
            append("  --b: ").append(hex(theme.danger)).append(";\n")
            append("  --x: ").append(hex(theme.accent)).append(";\n")
            append("  --y: ").append(hex(theme.text)).append(";\n")
            append("  --scrim: ").append(scrim).append(";\n")
            append("}\n")
        }
    }

    private fun cssEscape(id: String): String = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(48)

    private fun channel(argb: Long, shift: Int): Int = ((argb ushr shift) and 0xFFL).toInt()

    private fun hex(argb: Long): String =
        String.format(Locale.US, "#%02x%02x%02x", channel(argb, 16), channel(argb, 8), channel(argb, 0))

    private fun rgba(argb: Long): String {
        val a = channel(argb, 24)
        val r = channel(argb, 16)
        val g = channel(argb, 8)
        val b = channel(argb, 0)
        if (a == 255) return String.format(Locale.US, "#%02x%02x%02x", r, g, b)
        return "rgba($r, $g, $b, ${f(a / 255f)})"
    }

    private fun f(v: Float): String = String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')

    private fun luma(argb: Long): Float =
        (0.299f * channel(argb, 16) + 0.587f * channel(argb, 8) + 0.114f * channel(argb, 0)) / 255f

    private fun mix(r: Int, g: Int, b: Int, toward: Int, k: Float): IntArray = intArrayOf(
        Math.round(r + (toward - r) * k),
        Math.round(g + (toward - g) * k),
        Math.round(b + (toward - b) * k),
    )
}
