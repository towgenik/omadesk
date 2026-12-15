#!/usr/bin/env python3
"""Regenerate app/src/main/java/dev/omadesk/ui/Themes.kt from Omarchy's themes/<id>/colors.toml.

Usage: python3 scripts/gen-themes.py /tmp/opencode/omarchy/themes > app/src/main/java/dev/omadesk/ui/Themes.kt
"""
import os, re, sys

root = sys.argv[1] if len(sys.argv) > 1 else '/tmp/opencode/omarchy/themes'


def load(d):
    vals = {}
    for line in open(os.path.join(d, 'colors.toml')):
        m = re.match(r'\s*(\w+)\s*=\s*"#([0-9a-fA-F]{6})"', line)
        if m:
            vals[m.group(1)] = int(m.group(2), 16)
    return vals


def blend(a, b, k):
    out = 0
    for shift in (16, 8, 0):
        ca = (a >> shift) & 0xFF
        cb = (b >> shift) & 0xFF
        out |= int(round(ca + (cb - ca) * k)) << shift
    return out


def name(tid):
    return ' '.join(w.capitalize() for w in tid.split('-'))


def argb(alpha, rgb):
    return (alpha << 24) | rgb


def k(v):
    return f"0x{v:08X}L"


entries = []
for tid in sorted(os.listdir(root)):
    if not os.path.isdir(os.path.join(root, tid)):
        continue
    c = load(os.path.join(root, tid))
    if 'background' not in c:
        continue
    src = open(os.path.join(root, tid, 'colors.toml')).read()
    dark = 'mode = "dark"' in src
    text = c['bright_foreground'] if dark else c['foreground']
    # Omarchy's "lighter_background" is a surface *away* from the base tone; for a
    # light theme that is a fairly dark grey, too heavy for panels. Keep it for
    # dark themes and pull light ones back toward the background.
    surface = c['lighter_background'] if dark else blend(c['background'], c['lighter_background'], 0.3)
    darker = blend(c['background'], c['darker_background'], 0.5) if not dark else c['darker_background']
    vals = dict(
        bg=argb(0xFF, c['background']), bar=argb(0xFF, c['dark_background']),
        surface=argb(0xFF, surface), card=argb(0xFF, surface),
        code=argb(0xFF, darker), field=argb(0x55, c['selection']),
        hover=argb(0x14, text), active=argb(0x28, text), stroke=argb(0x26, text),
        tip=argb(0xFF, surface), preview=argb(0xFF, darker),
        accent=argb(0xFF, c['accent']), text=argb(0xFF, text), dim=argb(0xFF, c['dark_foreground']),
        danger=argb(0xFF, c['bright_red'] if dark else c['red']), ok=argb(0xFF, c['green']),
    )
    entries.append((tid, name(tid), dark, vals))

print('''package dev.omadesk.ui

import android.content.Context
import android.content.res.Configuration

/**
 * One desktop colour scheme: the Omarchy themes as shipped, plus "Dynamic", which takes
 * Android's Material You palette from the OS.
 *
 * Every colour is ARGB (including alpha) so the palette can be tinted as well as solid.
 */
data class Theme(
    val id: String,
    val name: String,
    val dark: Boolean,
    val bg: Long,
    val bar: Long,
    val surface: Long,
    val card: Long,
    val code: Long,
    val field: Long,
    val hover: Long,
    val active: Long,
    val stroke: Long,
    val tip: Long,
    val preview: Long,
    val accent: Long,
    val text: Long,
    val dim: Long,
    val danger: Long,
    val ok: Long,
)

/**
 * The Omarchy themes, converted from their `themes/<id>/colors.toml` (background, foreground,
 * accent, selection and the semantic colours), plus one that follows the Android OS.
 */
object Themes {
    const val DYNAMIC = "dynamic"
    const val DEFAULT = DYNAMIC
    /** Static palette used before a Context is available to resolve [DYNAMIC]. */
    const val FALLBACK = "tokyo-night"

    val all: List<Theme> = listOf(''')
for tid, nm, dark, v in entries:
    print(f'''        Theme(
            "{tid}", "{nm}", dark = {str(dark).lower()},
            bg = {k(v['bg'])}, bar = {k(v['bar'])}, surface = {k(v['surface'])}, card = {k(v['card'])},
            code = {k(v['code'])}, field = {k(v['field'])}, hover = {k(v['hover'])}, active = {k(v['active'])},
            stroke = {k(v['stroke'])}, tip = {k(v['tip'])}, preview = {k(v['preview'])}, accent = {k(v['accent'])},
            text = {k(v['text'])}, dim = {k(v['dim'])}, danger = {k(v['danger'])}, ok = {k(v['ok'])},
        ),''')
print('''    )

    fun byId(id: String, ctx: Context): Theme =
        if (id == DYNAMIC) dynamic(ctx) else all.firstOrNull { it.id == id } ?: dynamic(ctx)

    /**
     * Android's own palette: the Material You tonal palettes from the framework, in the system's
     * current light or dark mode. Falls back to the default theme on a phone without them.
     */
    fun dynamic(ctx: Context): Theme {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        fun c(id: Int): Int = try { ctx.resources.getColor(id, ctx.theme) } catch (_: Exception) { 0xFF1A1B26.toInt() }
        fun a(alpha: Int, col: Int) = ((alpha shl 24) or (col and 0xFFFFFF)).toLong()
        val n1 = { t: Int -> when (t) {
            0 -> c(android.R.color.system_neutral1_0); 10 -> c(android.R.color.system_neutral1_100)
            20 -> c(android.R.color.system_neutral1_200); 30 -> c(android.R.color.system_neutral1_300)
            50 -> c(android.R.color.system_neutral1_500); 90 -> c(android.R.color.system_neutral1_900)
            95 -> c(android.R.color.system_neutral1_1000); else -> c(android.R.color.system_neutral1_1000)
        } }
        val n2 = { t: Int -> when (t) {
            30 -> c(android.R.color.system_neutral2_300); 90 -> c(android.R.color.system_neutral2_900)
            else -> c(android.R.color.system_neutral2_500)
        } }
        val a1 = { t: Int -> when (t) {
            40 -> c(android.R.color.system_accent1_400); 80 -> c(android.R.color.system_accent1_800)
            else -> c(android.R.color.system_accent1_500)
        } }
        val text = if (night) n1(90) else n1(10)
        return Theme(
            DYNAMIC, "Dynamic", dark = night,
            bg = (if (night) n1(10) else n1(95)).toLong(),
            bar = (if (night) n1(10) else n1(95)).toLong(),
            surface = (if (night) n1(20) else n1(95)).toLong(),
            card = (if (night) n1(20) else n1(95)).toLong(),
            code = (if (night) n1(0) else n2(90)).toLong(),
            field = (if (night) n2(30) else n2(90)).toLong(),
            hover = a(0x14, text), active = a(0x28, text), stroke = a(0x26, text),
            tip = (if (night) n1(20) else n1(95)).toLong(),
            preview = (if (night) n1(20) else n2(90)).toLong(),
            accent = a1(if (night) 80 else 40).toLong(),
            text = text.toLong(),
            dim = n1(50).toLong(),
            danger = (if (night) 0xFFFF7A7AL else 0xFFB3261EL),
            ok = (if (night) 0xFF4ADE80L else 0xFF16A34AL),
        )
    }

    /** A short list for pickers: every theme, then Dynamic. */
    fun pickerList(ctx: Context): List<Theme> = all + dynamic(ctx)
}''')
