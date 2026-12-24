package dev.omadesk.wm

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import dev.omadesk.Notif
import dev.omadesk.Notifs
import dev.omadesk.config.Prefs
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.Task
import dev.omadesk.termux.ConsoleRoute
import dev.omadesk.termux.ConsoleText
import dev.omadesk.termux.ShellKind
import dev.omadesk.termux.TermuxBridge
import dev.omadesk.termux.TermuxConsole
import dev.omadesk.termux.TermuxReadiness
import dev.omadesk.termux.TermuxResult
import dev.omadesk.ui.C
import dev.omadesk.ui.Icon
import dev.omadesk.ui.Osd
import dev.omadesk.ui.OsdContent
import dev.omadesk.ui.TipContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---- overview ----

fun Desk.toggleOverview() = if (overviewOpen) hideOverview() else showOverview()

fun Desk.showOverview() {
    if (stopped || overviewOpen) return
    dismissPopup(); hideMenu(); hideQuick(); hideHelp(); hideClipboard(); hideTip(); switchCancel()
    overviewWin.show(
        screen.width(), screen.height(),
        Gravity.TOP or Gravity.LEFT, screen.left, screen.top,
    )
    if (!overviewWin.showing) return
    overviewOpen = true
    overviewBatches = 0
    refreshOverview()
}

fun Desk.hideOverview() {
    if (!overviewOpen) return
    ui.removeCallbacks(captureOverview)
    overviewDragCancel()
    overviewWin.hide()
    overviewOpen = false
    overviewItems = emptyList()
}

/** Rebuild the grid for the current workspace: after a switch the old cards and shots are stale. */
internal fun Desk.refreshOverview() {
    overviewDragCancel()
    val list = overviewTasks()
    overviewItems = list.map { OverviewItem(it) }
    overviewIndex = list.indexOfFirst { it.id == topId }.coerceAtLeast(0)
    scheduleOverviewCapture()
}

/**
 * Thumbnails come in batches of at most 12 (the [captureOverviewShots] budget), captured on a delay
 * so the surfaces have settled. One batch per open plus one per workspace switch, capped at
 * [overviewBatchCap]: a wheel through many workspaces stays cheap, and past the cap the cells keep
 * their app icon and title.
 */
private fun Desk.scheduleOverviewCapture() {
    ui.removeCallbacks(captureOverview)
    ui.postDelayed(captureOverview, 180)
}

/** Wheel or Super+Tab in the overview: step workspaces, wrapping, and stay open. */
fun Desk.overviewWorkspaceStep(dir: Int) {
    if (wsCount < 2) return
    switchWorkspace((workspace - 1 + dir).mod(wsCount) + 1)
}

/** The windows the overview offers: this workspace's, sticky ones and the scratchpad included, in tile order. */
private fun Desk.overviewTasks(): List<Task> {
    val order = wsOrder[workspace] ?: emptyList()
    return tasks.filter { (workspaceOf(it) == workspace || it.id in sticky || it.id == scratchpadId) && it.id !in groupHidden }
        .sortedBy { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
}

internal fun Desk.captureOverviewShots() {
    if (stopped || !helper || overviewBatches >= overviewBatchCap || overviewItems.isEmpty()) return
    overviewBatches++
    // The thumbnail budget: past this the cells keep the icon and title.
    for (item in overviewItems.take(12)) {
        // Decor owns a window while it moves it: its snapshot would be half a frame.
        if (decor.owns(item.task.id)) continue
        ShellClient.snapshot(item.task.id) { bmp ->
            if (stopped || !overviewOpen || bmp == null) return@snapshot
            val shot = downscale(bmp).asImageBitmap()
            overviewItems = overviewItems.map { if (it.task.id == item.task.id) it.copy(shot = shot) else it }
        }
    }
}

/**
 * A smaller copy for the grid. The helper hands back hardware bitmaps, which cannot be drawn on a
 * software canvas, so the rescale is best effort: the cell scales whatever comes back anyway.
 */
private fun Desk.downscale(b: Bitmap): Bitmap {
    val max = dp(320)
    if (b.width <= max) return b
    val h = (b.height.toLong() * max / b.width).toInt().coerceAtLeast(1)
    return try {
        Bitmap.createScaledBitmap(b, max, h, true)
    } catch (_: Exception) {
        b
    }
}

fun Desk.overviewCols(): Int = when {
    overviewItems.size <= 1 -> 1
    overviewItems.size <= 4 -> 2
    overviewItems.size <= 9 -> 3
    else -> 4
}

fun Desk.overviewMove(dx: Int, dy: Int) {
    if (overviewItems.isEmpty()) return
    val step = if (dx != 0) dx else dy * overviewCols()
    overviewIndex = (overviewIndex + step).coerceIn(0, overviewItems.size - 1)
}

fun Desk.overviewFocusSelected() {
    overviewItems.getOrNull(overviewIndex)?.let { overviewActivate(it.task) }
}

fun Desk.overviewCloseSelected() {
    overviewItems.getOrNull(overviewIndex)?.let { overviewClose(it.task) }
}

fun Desk.overviewActivate(t: Task) {
    if (tasks.none { it.id == t.id }) { removeOverview(t.id); return }
    hideOverview()
    activate(t)
}

fun Desk.overviewClose(t: Task) {
    removeOverview(t.id)
    close(t)
}

private fun Desk.removeOverview(id: Int) {
    overviewItems = overviewItems.filterNot { it.task.id == id }
    overviewIndex = overviewIndex.coerceIn(0, maxOf(0, overviewItems.size - 1))
}

/**
 * A strip click switches in place: [switchWorkspace] rebuilds the grid for the new workspace, so
 * the overview stays up like it does for a wheel step.
 */
fun Desk.overviewToWorkspace(n: Int) = switchWorkspace(n)

fun Desk.overviewDragStart(item: OverviewItem) {
    overviewDrag = item
    overviewDropWs = 0
}

fun Desk.overviewDragTo(at: Offset, target: Int) {
    overviewDragAt = at
    overviewDropWs = target
}

/** A drop keeps the overview open: the card leaves the grid, so no new thumbnail batch is needed. */
fun Desk.overviewDrop() {
    val item = overviewDrag
    val target = overviewDropWs
    overviewDragCancel()
    if (item == null || target == 0 || target == workspace || tasks.none { it.id == item.task.id }) return
    // Sticky and scratchpad windows follow every workspace: moving them would only change their home.
    if (item.task.id in sticky || item.task.id == scratchpadId) return
    moveToWorkspace(target, follow = false, task = item.task)
    removeOverview(item.task.id)
}

fun Desk.overviewDragCancel() {
    overviewDrag = null
    overviewDropWs = 0
}

// ---- Quake console ----

private const val TERMUX_URL = "https://f-droid.org/packages/com.termux/"
private const val TERMUX_PROPERTIES_FIX =
    "echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings"

fun Desk.toggleQuake() {
    if (consumeOutsideDismiss(OutsideChannel.QUAKE)) { hideQuake(); return }
    if (quakeOpen) hideQuake() else showQuake()
}

/** Open the console; with [command], also run it as if typed (menu/launcher entry points). */
fun Desk.showQuake(command: String? = null) {
    if (stopped) return
    outsideGuard.clear()
    dismissPopup(); hideMenu(); hideQuick(); hideHelp(); hideThemePicker(); hideOverview(); hideClipboard(); switchCancel()
    val topY = if (barTop && !barHidden) barH else 0
    quakeWin.show(
        screen.width(), (screen.height() * 0.45f).toInt(),
        Gravity.TOP or Gravity.LEFT, screen.left, screen.top + topY,
    )
    quakeOpen = quakeWin.showing
    quakeRevision++ // a reopened console re-reads readiness: the user may have changed it elsewhere
    if (!Prefs.termuxTipSeen && quakeLines.isEmpty()) {
        val ready = TermuxBridge.isInstalled(ctx) && effectiveShell() == ShellKind.TERMUX
        if (ready) {
            quakeAppend(
                listOf(
                    QuakeLine("· Console shell: Termux", QuakeKind.Meta),
                    QuakeLine("· type a command · CLI tools like opencode open in a Termux window", QuakeKind.Meta),
                    QuakeLine("· Auto-launch (fastfetch, opencode, …) lives in Settings → Termux", QuakeKind.Meta),
                ),
            )
        } else {
            val why = if (!TermuxBridge.isInstalled(ctx)) "Termux not installed" else "Termux not ready"
            quakeAppend(
                listOf(
                    QuakeLine("· Console shell: helper sh ($why)", QuakeKind.Meta),
                    QuakeLine("· Install Termux from F-Droid to run CLI tools · Get Termux in the banner", QuakeKind.Meta),
                ),
            )
        }
        Prefs.termuxTipSeen = true
    }
    if (command != null && quakeOpen) {
        quakeInput = command
        if (!quakeRunning) quakeSubmit()
    }
}

fun Desk.hideQuake() {
    quakeWin.hide()
    quakeOpen = false
}

fun Desk.updateQuakeInput(s: String) {
    quakeInput = s
    quakeHistoryIndex = -1
}

/** Up (-1) and down (1) through the persisted commands; past the newest is an empty line. */
fun Desk.quakeHistory(dir: Int) {
    val h = Prefs.shellHistory
    if (h.isEmpty()) return
    val i = if (quakeHistoryIndex < 0) {
        if (dir > 0) return
        h.size - 1
    } else {
        (quakeHistoryIndex + dir).let { if (it >= h.size) -1 else it.coerceAtLeast(-1) }
    }
    quakeHistoryIndex = i
    quakeInput = if (i < 0) "" else h[i]
}

fun Desk.quakeClear() {
    quakeLines = emptyList()
}

/** Keep only the tail: a chatty command must not grow the console's memory without bound. */
internal fun Desk.quakeAppend(lines: List<QuakeLine>) {
    quakeLines = (quakeLines + lines).takeLast(Desk.QUAKE_MAX_LINES)
}

/**
 * Append output with the console caps, and one Meta note when the 500-line window dropped lines:
 * the note itself stays at the tail so it is the last thing the user sees.
 */
internal fun Desk.quakeAppendOutput(lines: List<QuakeLine>) {
    val next = quakeLines + lines
    quakeLines = if (next.size > Desk.QUAKE_MAX_LINES) {
        next.takeLast(Desk.QUAKE_MAX_LINES - 1) + QuakeLine("· showing the last ${Desk.QUAKE_MAX_LINES} lines", QuakeKind.Meta)
    } else {
        next
    }
}

// ---- Termux state ----

/** The readiness value the console, banner and menu share (UX doc §2.1). */
fun Desk.termuxReadiness(): TermuxReadiness = TermuxConsole.readiness(TermuxBridge.state(ctx))

/**
 * Re-read Termux readiness (package, permission, external commands) in the open console. The bridge
 * state is not Compose state, so the console calls this on a timer while it is visible and after a
 * setup action; the banner and identity chip then follow what the user changed in Settings/Termux.
 */
fun Desk.refreshTermuxState() {
    quakeRevision++
}

fun readinessLabel(r: TermuxReadiness): String = when (r) {
    TermuxReadiness.NOT_INSTALLED -> "NOT INSTALLED"
    TermuxReadiness.OLD_TERMUX -> "UPDATE NEEDED"
    TermuxReadiness.PERMISSION_MISSING -> "PERMISSION MISSING"
    TermuxReadiness.EXTERNAL_APPS_BLOCKED -> "EXTERNAL COMMANDS BLOCKED"
    TermuxReadiness.UNKNOWN_EXTERNAL_APPS -> "NOT CHECKED"
    TermuxReadiness.READY -> "READY"
}

/** `m:ss` for the console header's running clock. */
fun elapsedLabel(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000).toInt()
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/** Which shell runs the next command: the session override, else the preference + readiness. */
fun Desk.effectiveShell(): ShellKind =
    TermuxConsole.effectiveShell(Prefs.termuxShell, termuxReadiness(), quakeShellOverride)

/**
 * The header's identity chip: never a uid, never a bare "shell". [readiness] is passed by the
 * console so it can cache one package-manager read instead of querying it on every keystroke.
 */
fun Desk.quakeChip(readiness: TermuxReadiness = termuxReadiness()): String =
    if (TermuxConsole.effectiveShell(Prefs.termuxShell, readiness, quakeShellOverride) == ShellKind.TERMUX) "TERMUX" else "HELPER SH"

/** One setup banner line with its one action, shown under the console header. */
class QuakeBanner(val text: String, val action: String, val run: () -> Unit)

fun Desk.quakeBanner(readiness: TermuxReadiness = termuxReadiness()): QuakeBanner? {
    quakeRevision // read the revision so a shell-choice action recomposes the banner
    val shell = TermuxConsole.effectiveShell(Prefs.termuxShell, readiness, quakeShellOverride)
    if (readiness == TermuxReadiness.READY) {
        return if (shell == ShellKind.HELPER) {
            QuakeBanner("Helper shell selected · Termux is available", "Use Termux") { useTermux() }
        } else {
            null
        }
    }
    if (readiness == TermuxReadiness.UNKNOWN_EXTERNAL_APPS) return null
    // A setup problem is shown even when a session override asks for Termux: it cannot fix it.
    val note = when {
        shell == ShellKind.HELPER && ShellClient.connected -> "using helper sh"
        shell == ShellKind.HELPER -> "helper shell offline"
        else -> "Termux is not ready"
    }
    return when (readiness) {
        TermuxReadiness.NOT_INSTALLED ->
            QuakeBanner("Termux not installed · $note", "Get Termux") { openTermuxPage() }
        TermuxReadiness.OLD_TERMUX ->
            QuakeBanner("Termux is out of date · $note", "Update") { openTermuxPage(update = true) }
        TermuxReadiness.PERMISSION_MISSING ->
            QuakeBanner("Termux permission missing · $note", "Grant") { termuxPermissionAction() }
        TermuxReadiness.EXTERNAL_APPS_BLOCKED ->
            QuakeBanner("Termux blocks external commands · $note", "Fix") { termuxExternalAppsAction() }
        TermuxReadiness.UNKNOWN_EXTERNAL_APPS, TermuxReadiness.READY -> null
    }
}

fun Desk.useTermux() {
    quakeShellOverride = null
    Prefs.termuxShell = true
    quakeRevision++
}

/** Open the Termux download page in a desk browser window. */
fun Desk.openTermuxPage(update: Boolean = false) {
    try {
        startOnDesk(Intent(Intent.ACTION_VIEW, Uri.parse(TERMUX_URL)))
    } catch (_: Exception) {
        toast("No browser on the phone")
        return
    }
    // The console overlay would sit on top of the browser: put it away, its lines stay for later.
    hideQuake()
    if (update) quakeAppend(listOf(QuakeLine("· update Termux in F-Droid", QuakeKind.Meta)))
}

/** Desktop cannot show the runtime permission dialog (no Activity): send the user to app settings. */
fun Desk.termuxPermissionAction() {
    quakeRevision++
    try {
        svc.startActivity(TermuxBridge.permissionSettingsIntent(ctx))
        // Settings is now in front: the console overlay would cover it. Keep the hint in the log.
        hideQuake()
        quakeAppend(listOf(QuakeLine("· grant “Run commands in Termux” for Omadesk, or run !pm grant dev.omadesk com.termux.permission.RUN_COMMAND", QuakeKind.Meta)))
    } catch (_: Exception) {
        quakeAppend(listOf(QuakeLine("· run !pm grant dev.omadesk com.termux.permission.RUN_COMMAND", QuakeKind.Meta)))
    }
}

fun Desk.termuxExternalAppsAction() {
    quakeRevision++
    val copied = setClipboard(TERMUX_PROPERTIES_FIX)
    quakeAppend(
        listOf(
            if (copied) {
                QuakeLine("· copied the Termux setting · paste it in Termux and restart Termux", QuakeKind.Meta)
            } else {
                QuakeLine("· run in Termux: $TERMUX_PROPERTIES_FIX", QuakeKind.Meta)
            },
        ),
    )
    quakeAppend(listOf(QuakeLine("· then run: shell termux · forces the next command through Termux", QuakeKind.Meta)))
    startTermuxActivity()
}

private fun Desk.setClipboard(text: String): Boolean = try {
    clipboard.setPrimaryClip(ClipData.newPlainText("Termux", text))
    true
} catch (_: Exception) {
    // Android hides the clipboard from unfocused apps; the caller prints the text as a Meta line.
    false
}

// ---- Termux launch ----

/** Start TermuxActivity as a tiled desk window (on the phone if this desk's display is gone). */
fun Desk.startTermuxActivity(): Boolean {
    if (stopped || !TermuxBridge.isInstalled(ctx)) return false
    val intent = TermuxBridge.interactiveActivityIntent(ctx)
    if (!display.isValid) {
        // The desk display disappeared mid-action: open Termux on the phone rather than nothing.
        return try {
            svc.startActivity(intent)
            hideQuake()
            true
        } catch (_: Exception) {
            false
        }
    }
    startOnDesk(intent)
    scheduleTermuxOnDeskCheck()
    // The console is an overlay above app windows: put it away (its lines stay) so Termux shows.
    hideQuake()
    return true
}

/**
 * TermuxActivity is `singleTask`: when an instance already lives on the phone display, the launch
 * display hint can be ignored. One short delay later, move that task to the desk once (never a loop).
 */
private fun Desk.scheduleTermuxOnDeskCheck() {
    val deskDisplay = id
    if (deskDisplay == 0 || !ShellClient.connected) return
    val pkg = TermuxBridge.installedPackage(ctx) ?: return
    quakeScope.launch {
        delay(1500)
        if (stopped) return@launch
        ShellClient.tasks(0) { list ->
            if (stopped) return@tasks
            val task = list?.firstOrNull { it.pkg == pkg } ?: return@tasks
            ShellClient.request("move", task.id, deskDisplay)
        }
    }
}

/**
 * Run [command] in a new interactive Termux session and bring the terminal to the desk.
 * T-bridge builds the foreground RUN_COMMAND session; Omadesk launches TermuxActivity through
 * [startOnDesk] so the window tiles on the monitor instead of opening on the phone.
 */
fun Desk.startTermuxSession(command: String?): Boolean {
    if (!TermuxBridge.isInstalled(ctx)) return false
    var dispatched = true
    if (command != null) {
        val intent = TermuxBridge.interactiveSessionIntent(ctx, command) ?: return false
        dispatched = try {
            ctx.startService(intent)
            true
        } catch (_: Exception) {
            try {
                ctx.startForegroundService(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
    startTermuxActivity()
    return dispatched
}

/** Super+Enter / System → Terminal: an interactive Termux window on the desk. */
fun Desk.openTermuxTerminal() {
    if (!TermuxBridge.isInstalled(ctx)) {
        showQuake()
        quakeAppend(listOf(QuakeLine("· Termux is not installed", QuakeKind.Meta)))
        return
    }
    if (!startTermuxActivity()) {
        showQuake()
        quakeAppend(listOf(QuakeLine("· could not open Termux", QuakeKind.Error)))
        return
    }
    val r = termuxReadiness()
    if (r != TermuxReadiness.READY && r != TermuxReadiness.UNKNOWN_EXTERNAL_APPS) {
        // Termux is already in front: keep the hint in the console log and say the short version.
        quakeAppend(listOf(QuakeLine("· ${readinessHint(r)}", QuakeKind.Meta)))
        toast(readinessHint(r))
    }
}

private fun readinessHint(r: TermuxReadiness): String = when (r) {
    TermuxReadiness.NOT_INSTALLED -> "Termux is not installed · Get Termux in the banner"
    TermuxReadiness.OLD_TERMUX -> "Termux is out of date · update it in F-Droid"
    TermuxReadiness.PERMISSION_MISSING -> "grant “Run commands in Termux” for Omadesk · termux for the command"
    TermuxReadiness.EXTERNAL_APPS_BLOCKED -> "run the allow-external-apps line in Termux · termux for the command"
    TermuxReadiness.UNKNOWN_EXTERNAL_APPS -> "external commands are not checked yet · run a command to find out"
    TermuxReadiness.READY -> "Termux is ready"
}

/**
 * Open a CLI tool interactively in a Termux window on the desk. The command is a plain Termux
 * command: there is no catalog and no installer, only the fixed list the launcher and console share.
 */
fun Desk.openHarness(command: String) {
    val cmd = command.trim()
    if (cmd.isEmpty()) {
        openTermuxTerminal()
        return
    }
    if (!TermuxBridge.isInstalled(ctx)) {
        showQuake()
        quakeAppend(
            listOf(
                QuakeLine("· Termux is required to run $cmd", QuakeKind.Meta),
                QuakeLine("· install Termux from F-Droid, then run termux", QuakeKind.Meta),
            ),
        )
        return
    }
    when (termuxReadiness()) {
        TermuxReadiness.NOT_INSTALLED -> {
            showQuake()
            quakeAppend(listOf(QuakeLine("· Termux is required to run $cmd", QuakeKind.Meta)))
        }
        TermuxReadiness.PERMISSION_MISSING,
        TermuxReadiness.EXTERNAL_APPS_BLOCKED,
        TermuxReadiness.OLD_TERMUX,
        -> {
            // Termux opens (and the console goes away, its lines kept): the command is copied so
            // the user can paste it there. Only fall back to showing the console if it did not open.
            val opened = startTermuxActivity()
            val copied = setClipboard(cmd)
            quakeAppend(
                listOf(
                    QuakeLine(
                        if (copied) "· $cmd · copied, paste it in Termux" else "· run in Termux: $cmd",
                        QuakeKind.Meta,
                    ),
                ),
            )
            if (!opened) showQuake() else toast(if (copied) "$cmd copied" else "Run $cmd in Termux")
        }
        TermuxReadiness.UNKNOWN_EXTERNAL_APPS,
        TermuxReadiness.READY,
        -> {
            if (!startTermuxSession(cmd)) {
                setClipboard(cmd)
                toast("Could not start $cmd · command copied")
                // Termux may already be in front: keep the detail in the log instead of covering it.
                quakeAppend(listOf(QuakeLine("· could not start the Termux session · run \"$cmd\" in the Termux window", QuakeKind.Meta)))
            }
        }
    }
}

/** The `>` rows and menus land here: a command opens in Termux, no command opens the terminal. */
fun Desk.openTerminal(command: String? = null) {
    val cmd = command?.trim().orEmpty()
    if (cmd.isEmpty()) openTermuxTerminal() else openHarness(cmd)
}

// ---- console submit ----

/** Runs one console command through the pure route model, then executes its route. */
fun Desk.quakeSubmit() {
    if (quakeRunning) return
    val raw = quakeInput.replace('\n', ' ').trim()
    if (raw.isEmpty()) return
    quakeInput = ""
    quakeHistoryIndex = -1
    val forced = raw.startsWith("!")
    quakeAppend(listOf(QuakeLine((if (forced) "! $ " else "$ ") + raw.removePrefix("!").trim(), QuakeKind.Input)))
    saveHistory(raw)
    val route = TermuxConsole.route(raw, termuxReadiness(), Prefs.termuxShell, quakeShellOverride)
    when (route) {
        is ConsoleRoute.Builtin -> quakeBuiltin(route)
        is ConsoleRoute.OpenTermux -> {
            if (route.command.isEmpty()) {
                openTermuxTerminal()
            } else {
                quakeAppend(listOf(QuakeLine("· opening ${route.command} in Termux…", QuakeKind.Meta)))
                // openHarness owns the readiness fallbacks (copy the command when Termux cannot run it).
                openHarness(route.command)
            }
        }
        is ConsoleRoute.Run -> {
            route.note?.let { quakeAppend(listOf(QuakeLine(it, QuakeKind.Meta))) }
            if (route.shell == ShellKind.TERMUX && TermuxConsole.isInteractiveCommand(route.command)) {
                // A TUI captured by RUN_COMMAND would print escape garbage: hand it to Termux instead.
                quakeAppend(listOf(QuakeLine("· ${route.command} is interactive · opening Termux…", QuakeKind.Meta)))
                if (!startTermuxSession(route.command)) {
                    toast("Could not start the Termux session")
                    quakeAppend(listOf(QuakeLine("· could not start the Termux session · run it in the Termux window", QuakeKind.Error)))
                }
            } else if (route.shell == ShellKind.TERMUX) {
                runTermux(route.command)
            } else {
                runHelper(route.command)
            }
        }
        is ConsoleRoute.Hint -> quakeAppend(route.lines.map { QuakeLine(it, QuakeKind.Meta) })
    }
}

/** Persist the command, unless it looks like it carries a secret. */
private fun Desk.saveHistory(cmd: String) {
    if (TermuxConsole.isSecretLike(cmd) || EXTRA_SECRET.containsMatchIn(cmd)) {
        quakeAppend(listOf(QuakeLine("· not saved to history (looks like a secret)", QuakeKind.Meta)))
        return
    }
    val h = Prefs.shellHistory
    if (h.lastOrNull() != cmd) Prefs.shellHistory = (h + cmd).takeLast(Desk.QUAKE_HISTORY)
}

/** Common credential forms the shared model does not cover yet (Authorization headers, --password). */
private val EXTRA_SECRET = Regex("(?i)(authorization\\s*[=:]\\s*\\S+|--(password|secret)\\s+\\S+)")

private fun Desk.quakeBuiltin(b: ConsoleRoute.Builtin) {
    when (b.name) {
        "clear" -> quakeClear()
        "history" -> {
            Prefs.shellHistory = emptyList()
            quakeHistoryIndex = -1
            quakeAppend(listOf(QuakeLine("· console history cleared", QuakeKind.Meta)))
        }
        "shell" -> shellBuiltin(b.arg)
        "termux" -> termuxBuiltin()
        "help" -> consoleHelp()
    }
}

private fun Desk.shellBuiltin(rawArg: String) {
    val arg = rawArg.trim().ifEmpty { null }
    when (arg) {
        null -> quakeAppend(
            listOf(
                QuakeLine("shell: ${if (effectiveShell() == ShellKind.TERMUX) "termux" else "helper"}", QuakeKind.Meta),
                QuakeLine("· shell ${when (quakeShellOverride) { null -> "auto"; ShellKind.TERMUX -> "termux"; ShellKind.HELPER -> "helper" }}", QuakeKind.Meta),
            ),
        )
        "termux" -> { quakeShellOverride = ShellKind.TERMUX; quakeAppend(listOf(QuakeLine("· shell termux", QuakeKind.Meta))) }
        "helper" -> { quakeShellOverride = ShellKind.HELPER; quakeAppend(listOf(QuakeLine("· shell helper", QuakeKind.Meta))) }
        "auto" -> { quakeShellOverride = null; quakeAppend(listOf(QuakeLine("· shell auto", QuakeKind.Meta))) }
        else -> quakeAppend(listOf(QuakeLine("· usage: shell [termux|helper|auto] (not $arg)", QuakeKind.Meta)))
    }
    quakeRevision++
}

private fun Desk.termuxBuiltin() {
    val r = termuxReadiness()
    val s = TermuxBridge.state(ctx)
    val lines = ArrayList<QuakeLine>()
    lines += QuakeLine("Termux · ${readinessLabel(r)}", QuakeKind.Meta)
    lines += QuakeLine("· package: ${s.packageName ?: "none"}", QuakeKind.Meta)
    lines += QuakeLine("· permission: ${if (s.permissionGranted) "granted" else "missing"}", QuakeKind.Meta)
    lines += QuakeLine("· external commands: ${when (s.allowExternalApps) { true -> "allowed"; false -> "blocked"; null -> "not checked yet" }}", QuakeKind.Meta)
    lines += QuakeLine("· next: ${readinessHint(r)}", QuakeKind.Meta)
    lines += QuakeLine(
        "· console shell: ${if (Prefs.termuxShell) "Termux preferred" else "helper"}" +
            (quakeShellOverride?.let { " (session ${if (it == ShellKind.TERMUX) "termux" else "helper"})" } ?: ""),
        QuakeKind.Meta,
    )
    lines += QuakeLine("· $TERMUX_PROPERTIES_FIX", QuakeKind.Meta)
    lines += QuakeLine("· !pm grant dev.omadesk com.termux.permission.RUN_COMMAND", QuakeKind.Meta)
    lines += QuakeLine("· terminal opens the Termux window · shell termux switches the console", QuakeKind.Meta)
    lines += QuakeLine("· Auto-launch (Settings → Termux) starts a command whenever Termux opens", QuakeKind.Meta)
    quakeAppend(lines)
}

private fun Desk.consoleHelp() {
    quakeAppend(
        listOf(
            QuakeLine("· clear · history clear · shell [termux|helper|auto] · termux · terminal · help", QuakeKind.Meta),
            QuakeLine("· CLI tools: ${TermuxConsole.INTERACTIVE_COMMANDS.joinToString(" ")} · a bare command opens Termux", QuakeKind.Meta),
            QuakeLine("· install tools yourself in Termux · Auto-launch lives in Settings → Termux", QuakeKind.Meta),
            QuakeLine("· !cmd forces the helper shell for one command", QuakeKind.Meta),
            QuakeLine("· keys: Enter runs · Up/Down history · Ctrl+L clears · Ctrl+C stops waiting · Esc closes", QuakeKind.Meta),
        ),
    )
}

// ---- jobs ----

/**
 * Run one console job with a generation guard: only the current job may reset [quakeRunning] or the
 * header state, so a late completion/cancellation can never unlock or relabel a newer job. The
 * wait is cancellable; the Termux process behind it is not.
 */
private fun Desk.launchQuakeJob(kind: QuakeJob, stopMessage: String?, block: suspend () -> Unit) {
    quakeRunning = true
    quakeJob = kind
    quakeStartedAt = SystemClock.elapsedRealtime()
    quakeStopWaiting = null
    val generation = ++quakeGeneration
    var job: kotlinx.coroutines.Job? = null
    job = quakeScope.launch {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation == quakeGeneration) {
                quakeAppend(listOf(QuakeLine("error: ${e.message ?: e.javaClass.simpleName}", QuakeKind.Error)))
            }
        } finally {
            if (generation == quakeGeneration) {
                quakeGeneration++
                quakeRunning = false
                quakeJob = QuakeJob.None
                quakeStopWaiting = null
                // A result may have taught the bridge allow-external-apps: re-read the chip/banner.
                quakeRevision++
            }
        }
    }
    // Main.immediate may have run the job to completion before this assignment: do not leave a
    // stop pill for a finished job.
    if (generation == quakeGeneration) {
        quakeStopWaiting = {
            job?.cancel()
            if (generation == quakeGeneration) {
                quakeGeneration++
                quakeRunning = false
                quakeJob = QuakeJob.None
                if (stopMessage != null) quakeAppend(listOf(QuakeLine(stopMessage, QuakeKind.Meta)))
            }
            quakeStopWaiting = null
        }
    }
}

/** Run in Termux through RUN_COMMAND; only the wait is cancellable, never the Termux process. */
private fun Desk.runTermux(cmd: String) {
    launchQuakeJob(QuakeJob.Termux, "· stopped waiting · the command may still be running in Termux") {
        val result = TermuxBridge.run(ctx, cmd, Desk.QUAKE_TERMUX_TIMEOUT_MS)
        if (!stopped) quakeShowTermuxResult(result)
    }
}

/** Ctrl+C / the Stop waiting pill: cancel the wait, never pretend to kill the Termux command. */
fun Desk.quakeStopOrHint() {
    val stop = quakeStopWaiting
    if (stop != null) {
        stop()
        return
    }
    if (quakeRunning) {
        quakeAppend(listOf(QuakeLine("· the helper stops after 15s", QuakeKind.Meta)))
    } else {
        quakeAppend(listOf(QuakeLine("· nothing is running", QuakeKind.Meta)))
    }
}

/** The helper path: one-shot, 15 s and 256 KB in ShellServer, no cancellation. */
private fun Desk.runHelper(cmd: String) {
    if (!ShellClient.connected) {
        quakeAppend(listOf(QuakeLine("helper offline: no shell is connected", QuakeKind.Error)))
        return
    }
    quakeRunning = true
    quakeJob = QuakeJob.Helper
    quakeStartedAt = SystemClock.elapsedRealtime()
    ShellClient.request("sh", cmd) { out ->
        if (stopped) return@request
        quakeRunning = false
        quakeJob = QuakeJob.None
        if (out == null) quakeAppend(listOf(QuakeLine("error: the helper did not answer", QuakeKind.Error)))
        else if (out.isNotEmpty()) quakeAppendCommandOutput(out, QuakeKind.Output)
    }
}

// ---- result rendering ----

private fun Desk.quakeShowTermuxResult(
    result: TermuxResult,
    timeoutMs: Long = Desk.QUAKE_TERMUX_TIMEOUT_MS,
) {
    val seconds = ((SystemClock.elapsedRealtime() - quakeStartedAt) / 1000.0)
    val secs = if (seconds < 10) "%.1fs".format(seconds) else "${seconds.toInt()}s"
    when (result) {
        is TermuxResult.Ok -> {
            val exit = result.exitCode
            val failed = exit != null && exit != 0
            // One stream, stdout first; stderr is only styled as an error when the command failed
            // (npm and pkg write progress to stderr on success).
            if (result.stdout.isNotEmpty()) quakeAppendCommandOutput(result.stdout, QuakeKind.Output)
            if (result.stderr.isNotEmpty()) {
                quakeAppendCommandOutput(result.stderr, if (failed) QuakeKind.Error else QuakeKind.Output)
            }
            quakeAppend(
                listOf(
                    QuakeLine(
                        "· termux · exit ${exit?.toString() ?: "?"} · $secs",
                        QuakeKind.Meta,
                    ),
                ),
            )
            if (result.truncated) quakeAppend(listOf(QuakeLine("· output truncated by Termux (100 KB limit)", QuakeKind.Meta)))
        }
        is TermuxResult.Error -> {
            if (result.stdout.isNotEmpty()) quakeAppendCommandOutput(result.stdout, QuakeKind.Output)
            if (result.stderr.isNotEmpty()) quakeAppendCommandOutput(result.stderr, QuakeKind.Error)
            val timeout = result.message.contains("Timed out", ignoreCase = true)
            val text = if (timeout) {
                "error: Termux did not answer in ${timeoutMs / 1000}s"
            } else {
                "error: ${result.message}"
            }
            quakeAppend(listOf(QuakeLine(text, QuakeKind.Error)))
            when {
                timeout -> quakeAppend(listOf(QuakeLine("· the command may still be running in Termux", QuakeKind.Meta)))
                result.needInstall -> quakeAppend(listOf(QuakeLine("· Get Termux in the banner · or use helper sh", QuakeKind.Meta)))
                result.needPermission -> quakeAppend(listOf(QuakeLine("· Grant the permission in Settings → Termux (or !pm grant dev.omadesk com.termux.permission.RUN_COMMAND)", QuakeKind.Meta)))
                result.needAllowExternalApps -> quakeAppend(listOf(QuakeLine("· run termux for the exact fix", QuakeKind.Meta)))
                result.message.contains("background", ignoreCase = true) || result.message.contains("foreground", ignoreCase = true) ->
                    quakeAppend(listOf(QuakeLine("· open Termux once, then retry", QuakeKind.Meta)))
            }
        }
    }
}

// ---- output formatting ----

/**
 * Append one command's output through the shared console cleanup (ANSI, tabs, line/char caps) and
 * note when the 500-line window dropped lines.
 */
internal fun Desk.quakeAppendCommandOutput(text: String, kind: QuakeKind) {
    val tail = ConsoleText.normalize(text)
    quakeAppendOutput(tail.lines.map { QuakeLine(it, kind) })
    if (tail.truncated) {
        quakeAppend(listOf(QuakeLine("· showing the last ${ConsoleText.MAX_LINES} lines", QuakeKind.Meta)))
    }
}

// ---- notifications ----

fun Desk.showCall(n: Notif) {
    if (!Prefs.notifications || stopped) return
    ui.post {
        if (stopped) return@post
        callNotif = n
        callWin.show(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL, centerXOffset, topInset(dp(12)),
        )
        if (!callWin.showing) callNotif = null
    }
}

/** Takes the banner down, unless [key] names a different call than the one on screen (the newest wins). */
fun Desk.hideCall(key: String? = null) {
    if (stopped) return
    if (key != null && callNotif?.key != key) return
    ui.post {
        if (stopped) return@post
        if (key != null && callNotif?.key != key) return@post
        callWin.hide()
        callNotif = null
    }
}

fun Desk.callAction(a: Notif.Action) {
    if (!Notifs.send(svc, a.intent, id)) toast("The call app did not answer")
}

/** A banner without actions opens the call app itself, without cancelling the call notification. */
fun Desk.openCall(n: Notif) {
    hideCall(n.key)
    if (!Notifs.open(svc, n, id)) launch(n.pkg)
    svc.scheduleRefresh(200)
}

fun Desk.showNotification(n: Notif) {
    if (!Prefs.notifications || stopped) return
    ui.post {
        if (stopped) return@post
        toastNotif = n
        notifWin.show(
            dp(380), WindowManager.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.RIGHT, systemBarInsets.right + dp(16), topInset(dp(16)),
        )
        if (!notifWin.showing) { toastNotif = null; return@post }
        ui.removeCallbacks(hideNotif)
        ui.postDelayed(hideNotif, 5500)
    }
}

fun Desk.dismissNotifToast() {
    ui.removeCallbacks(hideNotif)
    hideNotif.run()
}

fun Desk.openNotification(n: Notif) {
    dismissNotifToast()
    hideQuick()
    if (!Notifs.open(svc, n, id)) launch(n.pkg)
    Notifs.dismiss(n)
    svc.scheduleRefresh(200)
}

// ---- window previews ----

/** Fetch fresh pictures of the given windows for the switcher and taskbar hover cards. */
internal fun Desk.loadPreviews(list: List<Task>) {
    for (t in list) ShellClient.snapshot(t.id) { bmp ->
        if (stopped) { bmp?.recycle(); return@snapshot }
        if (bmp != null) previews = previews + (t.id to bmp.asImageBitmap())
    }
}

internal fun Desk.prunePreviews(ids: Set<Int>) {
    if (previews.keys.all { it in ids }) return
    previews = previews.filterKeys { it in ids }
}

fun Desk.toggleNightLight() {
    Prefs.nightLight = !nightLight
    applyNightLight()
    showOsd(if (nightLight) "Night light on" else "Night light off", icon = Icon.Moon)
}

/** Show or drop the monitor's warm tint. The overlay is built on this desk's display context, never the phone. */
internal fun Desk.applyNightLight() {
    nightLight = Prefs.nightLight
    if (nightLight) {
        nightWin.show(
            screen.width(), screen.height(),
            Gravity.TOP or Gravity.LEFT, screen.left, screen.top,
        )
    } else {
        nightWin.hide()
    }
}

fun Desk.toggleQuick() {
    // GEAR/CLOCK pressed while the quick panel is open: the outside touch already closed it.
    if (consumeOutsideDismiss(OutsideChannel.QUICK)) {
        hideQuick()
        return
    }
    if (quickOpen) {
        hideQuick()
        return
    }
    if (stopped) return
    outsideGuard.clear()
    dismissPopup(); hideMenu(); hideHelp(); hideClipboard()
    quickWin.show(
        dp(340), WindowManager.LayoutParams.WRAP_CONTENT, barGravity(Gravity.RIGHT),
        dp(12) + systemBarInsets.right, barH + dp(12) + (if (barTop) systemBarInsets.top else systemBarInsets.bottom),
    )
    quickOpen = quickWin.showing
}

fun Desk.hideQuick() {
    quickWin.hide()
    quickOpen = false
}

// ---- clipboard ----

fun Desk.toggleClipboard() {
    if (consumeOutsideDismiss(OutsideChannel.CLIPBOARD)) { hideClipboard(); return }
    if (clipboardOpen) hideClipboard() else showClipboard()
}

fun Desk.showClipboard() {
    if (stopped || clipboardOpen) return
    outsideGuard.clear()
    dismissPopup(); hideQuick(); hideHelp(); hideMenu(); hideQuake(); hideThemePicker(); hideOverview(); switchCancel()
    clipIndex = 0
    clipboardWin.show(dp(480), minOf(dp(560), deskArea.height() - dp(40)), Gravity.CENTER, centerXOffset, centerYOffset)
    if (!clipboardWin.showing) return
    clipboardOpen = true
    if (!clipboardListening) {
        try {
            clipboard.addPrimaryClipChangedListener(clipListener)
            clipboardListening = true
        } catch (_: Exception) {}
    }
    // The window takes focus a moment after it is added, and Android shares the clipboard with the
    // focused app only.
    ui.postDelayed({ if (!stopped && clipboardOpen) captureClipboard() }, 150)
    ui.removeCallbacks(clipPoll)
    ui.post(clipPoll)
}

fun Desk.hideClipboard() {
    ui.removeCallbacks(clipPoll)
    clipboardWin.hide()
    clipboardOpen = false
    if (clipboardListening) {
        try {
            clipboard.removePrimaryClipChangedListener(clipListener)
            clipboardListening = false
        } catch (_: Exception) {}
    }
}

/** Remember text from either source, newest first; an unchanged clipboard leaves the list (and the selection) alone. */
internal fun Desk.rememberClip(text: String) {
    if (text.isEmpty() || clipHistory.firstOrNull() == text) return
    clipHistory = (listOf(text) + clipHistory.filter { it != text }).take(Desk.MAX_CLIP)
    clipIndex = 0
}

/** The clipboard's text, or null when Android does not hand it over (no focus, or no text item). */
private fun Desk.readClipboard(): String? {
    return try {
        val clip = clipboard.primaryClip ?: return null
        (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }
            .joinToString("\n").ifEmpty { null }
    } catch (_: Exception) {
        null
    }
}

/** Remember the clipboard's text, newest first. In memory only: clipboard text can be passwords. */
fun Desk.captureClipboard() {
    val text = readClipboard()
    // Android 10+ hides the clipboard from apps without focus: "unavailable" is the expected answer
    // whenever no Omadesk overlay has it, and what a device check should look for.
    Log.i("Omadesk", "clipboard capture: ${text?.let { "${it.length} chars" } ?: "unavailable"}")
    if (text != null) rememberClip(text)
}

fun Desk.clipMove(dir: Int) {
    if (clipHistory.isEmpty()) return
    clipIndex = (clipIndex + dir).mod(clipHistory.size)
}

fun Desk.clipDelete(index: Int = clipIndex) {
    if (index !in clipHistory.indices) return
    clipHistory = clipHistory.filterIndexed { i, _ -> i != index }
    clipIndex = clipIndex.coerceAtMost(clipHistory.size - 1).coerceAtLeast(0)
}

fun Desk.clipClear() {
    clipHistory = emptyList()
    clipIndex = 0
}

/** Paste an entry: it becomes the clipboard, then the app gets Ctrl+V (an accessibility paste without the helper). */
fun Desk.clipPaste(index: Int = clipIndex) {
    val text = clipHistory.getOrNull(index) ?: return
    hideClipboard()
    try { clipboard.setPrimaryClip(ClipData.newPlainText("Omadesk", text)) } catch (_: Exception) {}
    if (helper) sendKey(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON) else svc.pasteOn(id, text)
}

/** Send a Ctrl shortcut to the focused app; an open clipboard panel would take the keys itself. */
internal fun Desk.ctrlKey(code: Int) {
    hideClipboard()
    sendKey(code, KeyEvent.META_CTRL_ON)
}

// ---- toast, OSD & tooltip ----

fun Desk.toast(text: String) {
    if (stopped) return
    toastText = text
    toastWin.show(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        Gravity.TOP or Gravity.CENTER_HORIZONTAL, centerXOffset, topInset(dp(12)),
    )
    ui.removeCallbacks(hideToast)
    ui.postDelayed(hideToast, 2200)
}

/**
 * Flash a state change in the OSD. A second call replaces the pill and restarts its timer, so a burst
 * of changes (Super+3, Super+L) never leaves stale content behind. An [action] makes the pill
 * clickable and keeps it up longer: it is the one-time hint's way to offer a rule.
 */
fun Desk.showOsd(
    text: String, icon: Icon? = null, badge: String? = null, level: Float? = null, tint: Color = C.accent,
    action: String? = null, onAction: (() -> Unit)? = null,
) {
    if (stopped) return
    osd = Osd(text, icon, badge, level, tint, action)
    osdAction = onAction
    val touchable = action != null
    if (osdWin == null || osdTouchable != touchable) {
        osdWin?.hide()
        osdWin = OverlayWindow(this, focusable = false, touchable = touchable) { OsdContent(osd) { runOsdAction() } }
        osdTouchable = touchable
    }
    // Bottom centre, clear of the dock and of a bottom bar: the top of the monitor belongs to the
    // bar, toasts and notification banners, and the bottom is where a media/volume-style OSD is expected.
    osdWin?.show(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, centerXOffset,
        dp(72) + (if (barTop) 0 else barH) + systemBarInsets.bottom,
    )
    ui.removeCallbacks(hideOsd)
    ui.postDelayed(hideOsd, if (action != null) Desk.OSD_ACTION_MS else Desk.OSD_MS)
}

private fun Desk.runOsdAction() {
    val action = osdAction ?: return
    ui.removeCallbacks(hideOsd)
    hideOsd.run()
    action()
}

fun Desk.showTip(anchorX: Int, text: String, pkg: String? = null, fromBottom: Boolean = false) {
    if (stopped) return
    hideTip()
    if (popup != null || menuOpen || appsOpen) return
    tipText = text
    val t = pkg?.let { p -> tasks.filter { it.pkg == p }.minByOrNull { zOrder.indexOf(it.id) } }
    tipTask = t?.id ?: -1
    if (t != null) loadPreviews(listOf(t))
    val w = OverlayWindow(this, focusable = false, touchable = false) { TipContent(tipText, previews[tipTask]) }
    if (fromBottom) {
        // Just above the dock, which sits above a bottom bar.
        w.show(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, centerXOffset,
            dp(62) + (if (barTop) 0 else barH) + systemBarInsets.bottom,
        )
    } else {
        w.show(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            barGravity(Gravity.LEFT), screen.left + maxOf(dp(4), anchorX - dp(8)),
            barH + dp(6) + (if (barTop) systemBarInsets.top else systemBarInsets.bottom),
        )
    }
    tipWin = w
}

fun Desk.hideTip() {
    tipWin?.hide()
    tipWin = null
}
