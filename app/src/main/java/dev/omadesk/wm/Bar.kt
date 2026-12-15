package dev.omadesk.wm

import dev.omadesk.config.Prefs

/** Where the bar sits on the monitor. */
enum class BarEdge { TOP, BOTTOM }

/** The bar's three Omarchy-style sections. */
enum class BarSection { LEFT, CENTER, RIGHT }

/**
 * One movable piece of the bar. A widget's [section] is fixed: a drag reorders it among the widgets of
 * its own section only.
 */
enum class BarWidget(val section: BarSection, val label: String) {
    MENU(BarSection.LEFT, "Menu"),
    WORKSPACES(BarSection.LEFT, "Workspaces"),
    APPS(BarSection.LEFT, "Running apps"),
    CLOCK(BarSection.CENTER, "Clock"),
    MIRROR(BarSection.RIGHT, "Mirror badge"),
    HELPER(BarSection.RIGHT, "Helper badge"),
    GEAR(BarSection.RIGHT, "Quick settings"),
}

/**
 * The widget order, stored in [Prefs.barOrder] as sections separated by ';' and widgets by ','
 * ("menu,workspaces,apps;clock;mirror,helper,gear"). An empty string is the default order.
 */
object BarLayout {
    fun defaults(): Map<BarSection, List<BarWidget>> =
        BarSection.entries.associateWith { s -> BarWidget.entries.filter { it.section == s } }

    fun defaultOrder(section: BarSection): List<BarWidget> = defaults().getValue(section)

    /** The saved order with unknown ids dropped and missing widgets appended in their default place. */
    fun parse(raw: String): Map<BarSection, List<BarWidget>> {
        val out = defaults().toMutableMap()
        if (raw.isBlank()) return out
        for (part in raw.split(';')) {
            val ids = part.split(',').mapNotNull { id -> BarWidget.entries.firstOrNull { it.name.equals(id.trim(), true) } }
            val section = ids.firstOrNull()?.section ?: continue
            val known = ids.filter { it.section == section }.distinct()
            out[section] = known + out.getValue(section).filter { it !in known }
        }
        return out
    }

    fun encode(order: Map<BarSection, List<BarWidget>>): String {
        if (order == defaults()) return ""
        return BarSection.entries.joinToString(";") { s -> order[s].orEmpty().joinToString(",") { it.name.lowercase() } }
    }

    fun move(order: Map<BarSection, List<BarWidget>>, section: BarSection, from: Int, to: Int): Map<BarSection, List<BarWidget>> {
        val list = order[section].orEmpty().toMutableList()
        if (from !in list.indices || to !in list.indices || from == to) return order
        list.add(to, list.removeAt(from))
        return order + (section to list)
    }
}
