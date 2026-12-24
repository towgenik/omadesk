package dev.omadesk.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.omadesk.config.Prefs
import dev.omadesk.termux.TermuxAutoLaunch
import dev.omadesk.termux.TermuxBridge
import dev.omadesk.termux.TermuxResult
import dev.omadesk.ui.C
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val FOREGROUND_REFRESH_MS = 3_000L

// The script only rewrites one small .bashrc block, so 20 s is a generous bound.
private const val APPLY_TIMEOUT_MS = 20_000L

/**
 * Settings card for Termux: bridge status (installed, RUN_COMMAND permission,
 * allow-external-apps), the console-shell preference, and the optional auto-launch command that
 * Omadesk writes as a managed block into Termux's `~/.bashrc`.
 *
 * All state is owned here (like [RemotePlayCard]); the shell toggle and the auto-launch command
 * are persisted through [Prefs], the apply result stays in memory.
 */
@Composable
fun TermuxCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(ctx) { ctx.getSharedPreferences(TermuxUiModel.PREFS_NAME, Context.MODE_PRIVATE) }

    var termuxState by remember { mutableStateOf(TermuxBridge.state(ctx)) }
    var resumeTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resumeTick) { termuxState = TermuxBridge.state(ctx) }
    // Cheap package/permission refresh while the card is visible.
    LaunchedEffect(lifecycleOwner) {
        while (true) {
            delay(FOREGROUND_REFRESH_MS)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                termuxState = TermuxBridge.state(ctx)
            }
        }
    }

    // The shell toggle, auto-launch command and history are shared with the console and the
    // desktop menus; Prefs owns the values and this listener keeps the card in sync.
    var termuxShell by remember { mutableStateOf(Prefs.termuxShell) }
    var autoLaunch by remember { mutableStateOf(Prefs.termuxAutoLaunch) }
    var historyCount by remember { mutableStateOf(Prefs.shellHistory.size) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                TermuxUiModel.PREF_TERMUX_SHELL -> termuxShell = Prefs.termuxShell
                TermuxUiModel.PREF_SHELL_HISTORY -> historyCount = Prefs.shellHistory.size
                TermuxUiModel.PREF_TERMUX_AUTO_LAUNCH -> {
                    // Keep a half-typed command (e.g. a trailing space) instead of resetting the
                    // field to the trimmed stored value on every keystroke.
                    val stored = Prefs.termuxAutoLaunch
                    if (stored != TermuxAutoLaunch.sanitizeCommand(autoLaunch)) autoLaunch = stored
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    var showSetup by remember { mutableStateOf(false) }
    var externalHint by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf("") }
    var copiedSeq by remember { mutableStateOf(0) }
    LaunchedEffect(copiedSeq) {
        if (copiedSeq > 0) {
            delay(1800)
            copied = ""
        }
    }
    var applying by remember { mutableStateOf(false) }
    var applyCopy by remember { mutableStateOf<TermuxApplyCopy?>(null) }

    fun toast(message: String) {
        Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
    }

    fun copy(text: String, tag: String) {
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            toast("Clipboard unavailable")
            return
        }
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("Omadesk Termux", text))
            copied = tag
            copiedSeq++
        } catch (_: Exception) {
            toast("Could not copy")
        }
    }

    fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (ctx !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
            toast("No app can open that link")
        }
    }

    fun startIntent(intent: Intent?, fallback: String) {
        if (intent == null) {
            toast(fallback)
            return
        }
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
            toast(fallback)
        }
    }

    fun openTermux() {
        if (!termuxState.installed) {
            openUrl(TermuxUiModel.FDROID_TERMUX)
            return
        }
        try {
            ctx.startActivity(TermuxBridge.interactiveActivityIntent(ctx))
        } catch (_: Exception) {
            toast("Could not open Termux")
        }
    }

    fun grantPermission() {
        val activity = ctx as? Activity
        if (activity != null) {
            try {
                if (TermuxBridge.requestPermission(activity)) return
                // Already granted (the card was stale): refresh instead of opening settings.
                termuxState = TermuxBridge.state(ctx)
                return
            } catch (_: Exception) {
                // Fall through to the app settings page.
            }
        }
        startIntent(TermuxBridge.permissionSettingsIntent(ctx), "Open app settings to grant the permission")
    }

    fun setTermuxShell(on: Boolean) {
        termuxShell = on
        Prefs.termuxShell = on
    }

    fun setAutoLaunch(raw: String) {
        // Typing filter: drop control characters and cap the length instead of rejecting the
        // whole edit; Prefs stores the same value after its own validation.
        val clean = raw.filter { !it.isISOControl() }.take(TermuxAutoLaunch.MAX_COMMAND_LENGTH)
        // The last apply result describes the old command once the field changes.
        if (clean != autoLaunch) applyCopy = null
        autoLaunch = clean
        Prefs.termuxAutoLaunch = clean
    }

    fun applyAutoLaunch() {
        if (applying) return
        val blocker = TermuxUiModel.applyBlocker(
            termuxState.installed,
            termuxState.permissionGranted,
            termuxState.allowExternalApps,
        )
        if (blocker != null) {
            applyCopy = TermuxApplyCopy(blocker, ok = false)
            return
        }
        val command = TermuxAutoLaunch.sanitizeCommand(autoLaunch)
        applying = true
        applyCopy = null
        scope.launch {
            try {
                val result = TermuxBridge.runAssetScript(
                    ctx,
                    TermuxUiModel.AUTO_LAUNCH_SCRIPT,
                    listOf(command),
                    timeoutMs = APPLY_TIMEOUT_MS,
                )
                applyCopy = TermuxUiModel.autoLaunchCopy(command, result)
                if (applyCopy?.ok == true) {
                    autoLaunch = command
                    Prefs.termuxAutoLaunch = command
                }
                termuxState = TermuxBridge.state(ctx)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                applyCopy = TermuxApplyCopy(e.message ?: "Termux call failed.", ok = false)
            } finally {
                applying = false
            }
        }
    }

    // ---- UI ------------------------------------------------------------------------------

    Card("Termux") {
        Label(
            "Termux is the shell for the desktop console. Install it from F-Droid, not the Play Store. " +
                "Termux must also allow external commands from Omadesk. Nothing is sent off the phone.",
            13.sp, C.dim, maxLines = 4,
        )

        StatusRow(
            "Termux",
            when {
                !termuxState.installed -> "Not installed"
                termuxState.packageName != null -> "Installed · ${termuxState.packageName}"
                else -> "Installed"
            },
            ok = termuxState.installed,
        ) {
            if (termuxState.installed) {
                Pill("Open Termux") { openTermux() }
            } else {
                Pill("Get Termux", accent = true) { openUrl(TermuxUiModel.FDROID_TERMUX) }
            }
        }
        if (!termuxState.installed) {
            Label(
                "Get the F-Droid or GitHub build. The Play Store build is discontinued and cannot run these commands.",
                12.sp, C.dim, maxLines = 3,
            )
        } else if (!termuxState.runCommandServiceAvailable) {
            Label("Termux is out of date · update it in F-Droid to get RUN_COMMAND.", 12.sp, C.danger, maxLines = 2)
        }

        StatusRow(
            "Command permission",
            if (termuxState.permissionGranted) "Granted" else "Not granted",
            ok = termuxState.permissionGranted,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (termuxState.installed && !termuxState.permissionGranted) {
                    Pill("Grant", accent = true) { grantPermission() }
                }
                Pill("Settings") {
                    startIntent(TermuxBridge.permissionSettingsIntent(ctx), "Could not open settings")
                }
            }
        }
        if (!termuxState.permissionGranted) {
            Label(
                "Allow “Run commands in Termux” for Omadesk, or run !pm grant ${ctx.packageName} com.termux.permission.RUN_COMMAND in the console.",
                12.sp, C.dim, maxLines = 3,
            )
        }

        StatusRow(
            "External commands",
            TermuxUiModel.externalCommandsLabel(termuxState.allowExternalApps),
            ok = termuxState.allowExternalApps == true,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (termuxState.installed && termuxState.permissionGranted) {
                    Pill(if (testing) "Testing…" else "Test") {
                        if (!testing) {
                            testing = true
                            scope.launch {
                                try {
                                    val result = TermuxBridge.run(ctx, "echo ok", timeoutMs = 10_000)
                                    termuxState = TermuxBridge.state(ctx)
                                    externalHint = when (result) {
                                        is TermuxResult.Ok -> "Termux accepted the command."
                                        is TermuxResult.Error -> TermuxUiModel.errorCopy(result).text
                                    }
                                } finally {
                                    testing = false
                                }
                            }
                        }
                    }
                }
                Pill("How") {
                    copy(TermuxUiModel.ALLOW_EXTERNAL_APPS_LINE, "allow-external-apps")
                    externalHint = "Copied. Run it in Termux, restart Termux, then tap Refresh."
                    openTermux()
                }
                if (termuxState.allowExternalApps != true) {
                    Pill("Refresh") {
                    val next = TermuxBridge.state(ctx)
                    termuxState = next
                    externalHint = when (next.allowExternalApps) {
                        true -> "Termux now allows commands from Omadesk."
                        false -> "Termux still blocks commands from other apps."
                        null -> if (!next.installed) "Termux is not installed on this phone." else "Status refreshed."
                    }
                }
                }
            }
        }
        when (termuxState.allowExternalApps) {
            false -> Label(
                "Termux blocks commands from other apps. Run the setting line in Termux, then restart Termux.",
                12.sp, C.danger, maxLines = 3,
            )
            null -> Label(
                "Not checked yet: the first command (or Test) tells Omadesk whether Termux allows it.",
                12.sp, C.dim, maxLines = 3,
            )
            true -> Unit
        }
        externalHint?.let { hint ->
            Label(
                hint, 12.sp, C.accent, maxLines = 3,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Pill("Dismiss") { externalHint = null }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(if (showSetup) "Hide setup" else "Setup instructions") { showSetup = !showSetup }
            Pill("Termux settings") {
                startIntent(TermuxBridge.termuxSettingsIntent(ctx), "Termux is not installed")
            }
        }
        if (showSetup) {
            Code(TermuxUiModel.setupInstructions(ctx.packageName))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill("Copy setup") { copy(TermuxUiModel.setupInstructions(ctx.packageName), "setup") }
                Pill("Copy allow-external-apps") { copy(TermuxUiModel.ALLOW_EXTERNAL_APPS_LINE, "allow-external-apps") }
                Pill("Copy grant command") {
                    copy("pm grant ${ctx.packageName} com.termux.permission.RUN_COMMAND", "grant command")
                }
            }
            Label(
                "Android Settings may also list “Run commands in Termux” under Apps → Omadesk → Permissions.",
                12.sp, C.dim, maxLines = 3,
            )
        }
        if (copied.isNotEmpty()) {
            Label(
                "Copied $copied to the clipboard.", 12.sp, C.ok, mono = true, maxLines = 2,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        Box(
            Modifier.semantics(mergeDescendants = true) {
                role = Role.Switch
                // Toggle is a hand-drawn switch: expose the on/off state and the action, not just
                // a click, so TalkBack announces "switch, on/off" and can flip it.
                toggleableState = if (termuxShell) ToggleableState.On else ToggleableState.Off
                stateDescription = if (termuxShell) "On" else "Off"
                onClick(label = if (termuxShell) "Turn off" else "Turn on") {
                    setTermuxShell(!termuxShell)
                    true
                }
            },
        ) {
            Toggle(
                "Use Termux as the console shell",
                if (termuxState.installed) {
                    "The desktop console runs commands in Termux instead of the built-in helper shell."
                } else {
                    "The desktop console runs commands in Termux instead of the built-in helper shell. " +
                        "Termux is not installed, so the console uses helper sh."
                },
                termuxShell,
            ) { on -> setTermuxShell(on) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Terminal") { openTermux() }
            Label("Opens Termux, where the console shell runs.", 12.sp, C.dim, maxLines = 2)
        }

        SubSection("Auto-launch in Termux")
        Label(
            "Runs this command whenever an interactive Termux shell starts (via a managed block in ~/.bashrc). " +
                "Example: fastfetch or opencode.",
            12.sp, C.dim, maxLines = 4,
        )

        Box(
            Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke)
                .padding(horizontal = 10.dp, vertical = 9.dp),
        ) {
            if (autoLaunch.isEmpty()) Label("Command (empty = off)", 13.sp, C.dim, mono = true)
            BasicTextField(
                value = autoLaunch,
                onValueChange = { setAutoLaunch(it) },
                modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = "Auto-launch command, runs at interactive Termux start"
                },
                singleLine = true,
                textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(C.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
            )
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TermuxAutoLaunch.presets.forEach { preset ->
                Pill(preset.label, accent = preset.command == autoLaunch) { setAutoLaunch(preset.command) }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(if (applying) "Applying…" else "Apply to .bashrc", accent = true) {
                if (!applying) applyAutoLaunch()
            }
            Pill("Open Termux to test") { openTermux() }
        }
        val status = applyCopy ?: when {
            autoLaunch.isEmpty() -> TermuxApplyCopy("Auto-launch is off.", ok = true)
            else -> TermuxApplyCopy(
                "Pending: $autoLaunch · tap Apply to write it to ~/.bashrc.",
                ok = true,
            )
        }
        Label(
            status.text, 12.sp, if (status.ok) C.ok else C.danger, mono = true, maxLines = 4,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Label(
            "Apply edits Termux's own ~/.bashrc as Termux, only when you tap it. Clear the field and Apply to remove the block.",
            12.sp, C.dim, maxLines = 3,
        )

        SubSection("Console history")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(
                if (historyCount == 1) "1 command saved" else "$historyCount commands saved",
                12.sp, C.dim, mono = true, maxLines = 1, modifier = Modifier.weight(1f),
            )
            Pill("Clear") {
                Prefs.shellHistory = emptyList()
                historyCount = 0
            }
        }
        Label(
            "Console history stays on this phone and is never exported. Commands that look like they contain a secret are not saved.",
            12.sp, C.dim, maxLines = 3,
        )
    }
}
