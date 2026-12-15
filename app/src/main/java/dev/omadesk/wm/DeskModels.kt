package dev.omadesk.wm

import java.util.Locale

data class BarEntry(val pkg: String, val running: Boolean, val focused: Boolean, val pinned: Boolean)

/** `#RRGGBB` for an ARGB colour int. */
fun colourHex(c: Int) = String.format(Locale.US, "#%06X", c and 0xFFFFFF)

class MenuItem(val label: String, val danger: Boolean = false, val action: () -> Unit)

/** One line in the Quake console; [kind] picks its colour. */
class QuakeLine(val text: String, val kind: QuakeKind = QuakeKind.Output)

enum class QuakeKind { Input, Output, Error }
