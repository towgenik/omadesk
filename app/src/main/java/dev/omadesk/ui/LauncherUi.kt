package dev.omadesk.ui

import dev.omadesk.wm.*

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.config.Apps
import dev.omadesk.wm.Desk
import dev.omadesk.wm.MenuItem
import kotlinx.coroutines.withTimeoutOrNull

/** One row of the Omarchy menu: a section header, a submenu category, or an action. */
class MenuRow(
    val label: String,
    val hint: String = "",
    val header: Boolean = false,
    val submenu: Boolean = false,
    val action: (() -> Unit)? = null,
)

/**
 * Omarchy's menu (omarchy-menu / Walker style): compact, hierarchical, sharp-bordered with the
 * theme's accent, searchable across every action, and driven by keys or the mouse.
 */
@Composable
fun MenuContent(desk: Desk) {
    val visible = desk.menuRows()
    val category = desk.menuCategory
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 460.dp)
            .background(C.bg.copy(alpha = 0.96f))
            .border(2.dp, C.accent)
            .padding(vertical = 8.dp),
    ) {
        if (category != null && desk.menuQuery.isEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .mouseClick { desk.menuBack() }
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label("← $category", 11.sp, C.accent, FontWeight.SemiBold, mono = true)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                .background(C.surface)
                .border(1.dp, C.stroke)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(">", 13.sp, C.accent, FontWeight.Bold, mono = true)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (desk.menuQuery.isEmpty()) {
                    Label(if (category == null) "Omarchy menu…" else "Filter $category…", 13.sp, C.dim, mono = true)
                }
                BasicTextField(
                    desk.menuQuery, { desk.updateMenuQuery(it) }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                    textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(C.accent),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (visible.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                    Label("No matching actions", 12.sp, C.dim, mono = true)
                }
            }
            visible.forEachIndexed { i, row ->
                if (row.header) {
                    Label(row.label.uppercase(), 10.sp, C.dim, FontWeight.SemiBold, Modifier.padding(start = 14.dp, top = 8.dp, bottom = 4.dp), mono = true)
                } else {
                    val selected = i == desk.menuIndex
                    val src = remember { MutableInteractionSource() }
                    val hovered by src.collectIsHoveredAsState()
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (selected) C.active else if (hovered) C.hover else Color.Transparent)
                            .hoverable(src)
                            .mouseClick {
                                if (row.submenu) {
                                    row.action?.invoke()
                                } else {
                                    desk.hideMenu()
                                    row.action?.invoke()
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(3.dp).height(34.dp).background(if (selected) C.accent else Color.Transparent))
                        Row(
                            Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label(
                                row.label, 13.sp,
                                if (selected) C.accent else C.text,
                                if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f), mono = true,
                            )
                            if (row.submenu) {
                                Label("›", 14.sp, if (selected) C.accent else C.dim, mono = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Walker-style Omarchy app launcher (Super+Space): sharp-bordered, centered, single-column
 * searchable app list with instant keyboard navigation (Up/Down/Enter/Esc) and live search results.
 */
@Composable
fun AppLauncherContent(desk: Desk) {
    val apps = desk.filteredApps()
    val extras = desk.launcherExtras()
    val running = remember(desk.entries) { desk.entries.filter { it.running }.map { it.pkg }.toSet() }
    val listState = rememberLazyListState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    LaunchedEffect(desk.appsIndex, apps.size, extras.size) {
        val total = apps.size + extras.size
        if (total > 0) listState.animateScrollToItem(desk.appsIndex.coerceIn(0, total - 1))
    }
    Column(
        Modifier.fillMaxSize()
            .background(C.bg.copy(alpha = 0.96f))
            .border(2.dp, C.accent)
            .padding(vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                .background(C.surface)
                .border(1.dp, C.stroke)
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(">", 14.sp, C.accent, FontWeight.Bold, mono = true)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (desk.appsQuery.isEmpty()) Label("Search apps…", 13.sp, C.dim, mono = true)
                BasicTextField(
                    desk.appsQuery, { desk.updateAppsQuery(it) }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                    textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(C.accent),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        if (apps.isEmpty() && extras.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Label(if (Apps.all.isEmpty()) "Loading apps…" else "No matches for \"${desk.appsQuery}\"", 12.sp, C.dim, mono = true)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
                itemsIndexed(apps, key = { _, a -> a.pkg }) { i, app ->
                    val selected = i == desk.appsIndex
                    val src = remember { MutableInteractionSource() }
                    val hovered by src.collectIsHoveredAsState()
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (selected) C.active else if (hovered) C.hover else Color.Transparent)
                            .hoverable(src)
                            .mouseClick(onSecondary = { desk.togglePin(app.pkg) }, onClick = { desk.launch(app.pkg) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(3.dp).height(40.dp).background(if (selected) C.accent else Color.Transparent))
                        Row(
                            Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Image(app.icon, null, Modifier.size(24.dp))
                            Spacer(Modifier.width(12.dp))
                            Label(
                                app.label, 13.sp,
                                if (selected) C.accent else C.text,
                                if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f), mono = true,
                            )
                            if (app.pkg in running) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(C.accent))
                            }
                        }
                    }
                }
                itemsIndexed(extras) { ei, r ->
                    val idx = apps.size + ei
                    val selected = idx == desk.appsIndex
                    val src = remember { MutableInteractionSource() }
                    val hovered by src.collectIsHoveredAsState()
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (selected) C.active else if (hovered) C.hover else Color.Transparent)
                            .hoverable(src)
                            .mouseClick { desk.hideMenu(); r.action(desk) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(3.dp).height(40.dp).background(if (selected) C.accent else Color.Transparent))
                        Row(
                            Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Glyph(r.icon, if (selected) C.accent else C.dim, 16.dp)
                            Spacer(Modifier.width(12.dp))
                            Label(
                                r.title, 13.sp,
                                if (selected) C.accent else C.text,
                                if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f), mono = true,
                            )
                            Label(r.hint, 11.sp, C.dim, mono = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PopupContent(items: List<MenuItem>, dismiss: () -> Unit) {
    Appear(TransformOrigin(0f, 1f)) {
        Column(Modifier.width(240.dp).background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent).padding(4.dp)) {
            items.forEach { item ->
                val src = remember { MutableInteractionSource() }
                val hovered by src.collectIsHoveredAsState()
                Box(
                    Modifier.fillMaxWidth().background(if (hovered) C.active else Color.Transparent)
                        .hoverable(src).mouseClick { dismiss(); item.action() }.padding(horizontal = 12.dp, vertical = 8.dp),
                ) { Label(item.label, 12.sp, if (item.danger) C.danger else C.text, mono = true) }
            }
        }
    }
}

/**
 * Clean wallpaper right-click surface (active only while the workspace has no open windows).
 */
@Composable
fun DesktopContent(desk: Desk) {
    Box(Modifier.fillMaxSize().desktopMenu(desk))
}

/** Right-click or long-press anywhere in this element, with the press position in the desk's coordinates. */
private fun Modifier.desktopMenu(desk: Desk): Modifier = pointerInput(desk) {
    awaitEachGesture {
        val at = awaitFirstDown(requireUnconsumed = false).position
        val secondary = currentEvent.buttons.isSecondaryPressed
        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
        if (secondary || up == null) desk.showDesktopMenu(at.x.toInt() + desk.deskArea.left, at.y.toInt() + desk.deskArea.top)
    }
}

@Composable
fun SwitcherContent(desk: Desk) {
    Appear(TransformOrigin(0.5f, 0.5f)) {
        Row(
            Modifier.background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            desk.switcher.take(8).forEachIndexed { i, t ->
                val app = Apps.get(desk.ctx, t.pkg)
                val sel = i == desk.switcherIndex
                val ring by animateColorAsState(if (sel) C.accent else C.stroke, tween(110), label = "ring")
                Column(
                    Modifier.width(236.dp).background(if (sel) C.active else C.surface).border(if (sel) 2.dp else 1.dp, ring).padding(8.dp),
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(132.dp).background(C.preview),
                        contentAlignment = Alignment.Center,
                    ) {
                        val p = desk.previews[t.id]
                        if (p != null) Image(p, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        else if (app != null) Image(app.icon, null, Modifier.size(48.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (app != null) Image(app.icon, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Label(app?.label ?: t.pkg, 12.sp, if (sel) C.accent else C.dim, if (sel) FontWeight.SemiBold else FontWeight.Normal, mono = true)
                    }
                }
            }
        }
    }
}
