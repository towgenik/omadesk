package dev.omadesk.settings

import dev.omadesk.wm.*

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.SharedPreferences
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.BuildConfig
import dev.omadesk.DeskService
import dev.omadesk.PairingService
import dev.omadesk.TouchpadActivity
import dev.omadesk.adb.Adb
import dev.omadesk.adb.AdbTransport
import dev.omadesk.adb.ShizukuBridge
import dev.omadesk.config.AppIcon
import dev.omadesk.config.AppRule
import dev.omadesk.config.Apps
import dev.omadesk.config.FloatMode
import dev.omadesk.config.Prefs
import dev.omadesk.config.Rules
import dev.omadesk.config.Sys
import dev.omadesk.shell.ShellClient
import dev.omadesk.touchpad.DeckMode
import dev.omadesk.touchpad.MotionControls
import dev.omadesk.touchpad.TouchpadMath
import dev.omadesk.ui.C
import dev.omadesk.ui.HoverBox
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import dev.omadesk.ui.ThemePicker
import dev.omadesk.ui.mouseClick
import dev.omadesk.wallpaper.LiveStyle
import dev.omadesk.wallpaper.OmadeskWallpaperService
import dev.omadesk.we.WeStore
import dev.omadesk.we.WeWallpaper
import dev.omadesk.wm.BarEdge
import dev.omadesk.wm.Wallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    foreground: Boolean,
    configVersion: Int,
    configStatus: String,
    photoVersion: Int,
    showPair: Boolean,
    onTogglePair: () -> Unit,
    onStartPairing: () -> Unit,
    onPickWallpaper: () -> Unit,
    onExportConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onApplySystemBars: () -> Unit,
    onOpenGuide: () -> Unit,
    onOpenKeymap: () -> Unit,
    weStatus: String = "",
    weBusy: Boolean = false,
    onImportWeFile: () -> Unit = {},
    onImportWeFolder: () -> Unit = {},
    onRemoveWe: (String) -> Unit = {},
    onFavoriteWe: (WeWallpaper) -> Unit = {},
    onCleanupWeLegacy: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var flags by remember { mutableStateOf(Sys.flagsOn(ctx)) }
    var service by remember { mutableStateOf(Sys.serviceOn(ctx)) }
    var helper by remember { mutableStateOf(ShellClient.connected) }
    var running by remember { mutableStateOf(DeskService.instance != null) }
    var monitor by remember { mutableStateOf<String?>(null) }
    var autoMouse by remember(configVersion) { mutableStateOf(Prefs.autoMouse) }
    var panelOff by remember(configVersion) { mutableStateOf(Prefs.panelOff) }
    var wallpaper by remember(configVersion, photoVersion) { mutableStateOf(Prefs.wallpaper) }
    var liveWallpaper by remember(configVersion) { mutableStateOf(Prefs.liveWallpaper) }
    var liveStyle by remember(configVersion) { mutableStateOf(Prefs.liveStyle) }
    var weSelected by remember(configVersion) { mutableStateOf(Prefs.weWallpaper) }
    var weRevision by remember { mutableStateOf(Prefs.weRevision) }
    var iconMode by remember(configVersion) { mutableStateOf(Prefs.iconMode) }
    var themeId by remember(configVersion) { mutableStateOf(Prefs.themeName) }
    var tiling by remember(configVersion) { mutableStateOf(Prefs.tiling) }
    var reduceMotion by remember(configVersion) { mutableStateOf(Prefs.reduceMotion) }
    var resumeTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Keep the Look controls in sync if the desktop menu changes these prefs while Settings stays open.
    DisposableEffect(ctx) {
        val prefs = ctx.getSharedPreferences("omadesk", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "wallpaper" -> wallpaper = Prefs.wallpaper
                "liveWallpaper" -> liveWallpaper = Prefs.liveWallpaper
                "liveStyle" -> liveStyle = Prefs.liveStyle
                "weWallpaper" -> weSelected = Prefs.weWallpaper
                "weRevision" -> weRevision = Prefs.weRevision
                "reduceMotion" -> reduceMotion = Prefs.reduceMotion
                "themeName" -> themeId = Prefs.themeName
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var dockMode by remember(configVersion) { mutableStateOf(Prefs.dockMode) }
    var barEdge by remember(configVersion) { mutableStateOf(Prefs.barEdge) }
    var scale by remember(configVersion) { mutableStateOf(Prefs.scale) }
    var dockDnd by remember(configVersion) { mutableStateOf(Prefs.dockDnd) }
    val photoPreview = remember(photoVersion, configVersion, C.dark) {
        if (Wallpaper.photo.exists()) Wallpaper.render(480, 200, -1).asImageBitmap() else null
    }
    var autoTouchpad by remember(configVersion) { mutableStateOf(Prefs.autoTouchpad) }
    var touchpadStartOrientation by remember(configVersion) { mutableStateOf(Prefs.touchpadStartOrientation) }
    var touchpadLandscapeDeck by remember(configVersion) { mutableStateOf(Prefs.touchpadLandscapeDeck) }
    var touchpadPortraitDeck by remember(configVersion) { mutableStateOf(Prefs.touchpadPortraitDeck) }
    var touchpadSensitivity by remember(configVersion) { mutableStateOf(Prefs.touchpadSensitivity) }
    var touchpadScrollSpeed by remember(configVersion) { mutableStateOf(Prefs.touchpadScrollSpeed) }
    var touchpadAccel by remember(configVersion) { mutableStateOf(Prefs.touchpadAccel) }
    var touchpadNaturalScroll by remember(configVersion) { mutableStateOf(Prefs.touchpadNaturalScroll) }
    var touchpadInertia by remember(configVersion) { mutableStateOf(Prefs.touchpadInertia) }
    var touchpadTapClick by remember(configVersion) { mutableStateOf(Prefs.touchpadTapClick) }
    var touchpadThreeFingerDrag by remember(configVersion) { mutableStateOf(Prefs.touchpadThreeFingerDrag) }
    var touchpadHaptics by remember(configVersion) { mutableStateOf(Prefs.touchpadHaptics) }
    var gamepadPreset by remember(configVersion) { mutableStateOf(Prefs.gamepadPreset) }
    var gamepadMiniPad by remember(configVersion) { mutableStateOf(Prefs.gamepadMiniPad) }
    var gamepadMiniPadMode by remember(configVersion) { mutableStateOf(Prefs.gamepadMiniPadMode) }
    var gamepadAnalogTrackpad by remember(configVersion) { mutableStateOf(Prefs.gamepadAnalogTrackpad) }
    var gamepadRumble by remember(configVersion) { mutableStateOf(Prefs.gamepadRumble) }
    var gamepadGyroAim by remember(configVersion) { mutableStateOf(Prefs.gamepadGyroAim) }
    var gamepadGyroSensitivity by remember(configVersion) { mutableStateOf(Prefs.gamepadGyroSensitivity) }
    var gamepadGyroInvertY by remember(configVersion) { mutableStateOf(Prefs.gamepadGyroInvertY) }
    var gamepadTiltSteer by remember(configVersion) { mutableStateOf(Prefs.gamepadTiltSteer) }
    var gamepadTiltSensitivity by remember(configVersion) { mutableStateOf(Prefs.gamepadTiltSensitivity) }
    var gamepadTiltDeadzone by remember(configVersion) { mutableStateOf(Prefs.gamepadTiltDeadzone) }
    var touchpadDefaultOled by remember(configVersion) { mutableStateOf(Prefs.touchpadDefaultOled) }
    var touchpadDimBrightness by remember(configVersion) { mutableStateOf(Prefs.touchpadDimBrightness) }
    var touchpadIdleBlackout by remember(configVersion) { mutableStateOf(Prefs.touchpadIdleBlackout) }
    var touchpadTouchGlow by remember(configVersion) { mutableStateOf(Prefs.touchpadTouchGlow) }
    var touchpadKeepAwake by remember(configVersion) { mutableStateOf(Prefs.touchpadKeepAwake) }
    var touchpadPinchZoom by remember(configVersion) { mutableStateOf(Prefs.touchpadPinchZoom) }
    var touchpadEdgeSwipes by remember(configVersion) { mutableStateOf(Prefs.touchpadEdgeSwipes) }
    var autoKeyboard by remember(configVersion) { mutableStateOf(Prefs.autoKeyboard) }
    var notifications by remember(configVersion) { mutableStateOf(Prefs.notifications) }
    var userRules by remember(configVersion) { mutableStateOf(Prefs.rules) }
    var ruleEdit by remember { mutableStateOf<String?>(null) }
    var rulePick by remember { mutableStateOf(false) }
    var ruleQuery by remember { mutableStateOf("") }
    var installed by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var code by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var hideDevOptions by remember(configVersion) { mutableStateOf(Prefs.hideDevOptions) }
    val canWrite = Sys.canWrite(ctx)

    LaunchedEffect(foreground) {
        if (!foreground) return@LaunchedEffect
        while (true) {
            flags = Sys.flagsOn(ctx)
            service = Sys.serviceOn(ctx)
            monitor = Sys.monitor(ctx)?.let { d -> "${d.name} · ${d.mode.physicalWidth}×${d.mode.physicalHeight}" }
            helper = ShellClient.connected
            running = DeskService.instance != null
            delay(2500)
        }
    }
    // Android picks a new pairing port every time its pairing dialog opens; pre-fill it for manual fallback.
    LaunchedEffect(Adb.pairingPort) { if (Adb.pairingPort > 0) port = Adb.pairingPort.toString() }
    LaunchedEffect(rulePick) {
        if (!rulePick || installed.isNotEmpty()) return@LaunchedEffect
        installed = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.getInstalledApplications(0)
                .filter { it.packageName != ctx.packageName }
                .map { it.packageName to pm.getApplicationLabel(it).toString() }
                .sortedBy { it.second.lowercase() }
        }
    }

    Box(Modifier.fillMaxSize().background(C.bg).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label("Omadesk", 22.sp, C.text, FontWeight.Bold, mono = true)
                    Label("A desktop on your external monitor", 12.sp, C.dim)
                }
                Pill("Setup guide") { onOpenGuide() }
                Spacer(Modifier.width(8.dp))
                val ready = monitor != null && flags && service && running && helper
                Box(
                    Modifier.background(if (ready) C.code else C.field)
                        .border(1.dp, if (ready) C.ok else C.stroke)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) { Label(if (ready) "Running" else if (monitor == null) "No monitor" else "Setup needed", 11.sp, if (ready) C.ok else C.dim, FontWeight.Medium, mono = true) }
            }

            Card("Status") {
                StatusRow("Monitor", monitor ?: "Not connected", monitor != null)
                StatusRow("Desktop mode", if (flags) "On" else "Off", flags) {
                    if (!flags && canWrite) Pill("Turn on", accent = true) { Sys.enableFlags(ctx); flags = Sys.flagsOn(ctx) }
                }
                // "On" in Android's settings is not the same as actually running: check the live service too.
                val live = service && running
                StatusRow("Desktop service", if (live) "Running" else if (service) "Switched on but not running" else "Off", live) {
                    if (!live) Pill(if (service && canWrite) "Restart" else if (canWrite) "Turn on" else "Open settings", accent = true) {
                        when {
                            service && canWrite -> Sys.ensureServiceBound(ctx)
                            canWrite -> Sys.enableService(ctx)
                            else -> ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    }
                }
                val helperLabel = when {
                    helper && Adb.transport != AdbTransport.NONE -> "Connected · ${Adb.transport.label}"
                    helper -> "Connected"
                    Adb.working -> "Starting…"
                    else -> "Not running"
                }
                StatusRow("Window helper", helperLabel, helper) {
                    if (!helper && !Adb.working) Pill("Start", accent = true) { Adb.start(ctx) }
                }
                if (ShizukuBridge.available) {
                    val shizukuGranted = ShizukuBridge.granted
                    StatusRow(
                        "Shizuku",
                        if (shizukuGranted) "Ready (uid ${ShizukuBridge.uid})" else "Permission needed",
                        shizukuGranted,
                    ) {
                        if (!shizukuGranted) {
                            Pill("Authorize", accent = true) {
                                ShizukuBridge.requestPermission { ok ->
                                    if (ok && !ShellClient.connected) Adb.start(ctx)
                                }
                            }
                        }
                    }
                }
                if (!helper) {
                    Label(
                        "The helper moves, resizes and closes windows and keeps the mouse on the monitor. Omadesk starts it through " +
                            "Shizuku or the phone's own Wireless debugging, so no computer is needed.",
                        13.sp, C.dim, maxLines = 5,
                    )
                }
                if (Adb.needsRestrictedSettings && !live) {
                    Label(
                        "Android blocked the accessibility service (restricted settings). Open App info → ⋮ → Allow restricted settings, then finish setup.",
                        12.sp, C.accent, maxLines = 4,
                    )
                    Pill("Open App info") { Sys.openAppInfo(ctx) }
                }
                if (Adb.status.isNotEmpty() && !helper) Label(Adb.status, 13.sp, C.accent, maxLines = 4)
                if (!helper) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill(
                            if (PairingService.running) "Open Wireless debugging" else "Pair with Wireless debugging",
                            accent = !Prefs.paired && !ShizukuBridge.ready,
                        ) { onStartPairing() }
                        if (PairingService.running) {
                            Pill("Stop") { PairingService.stop(ctx) }
                        }
                    }
                    if (PairingService.running) {
                        Label("Searching for pairing dialog… Tap “Pair device with pairing code” and type the 6 digits in the popup notification.", 12.sp, C.dim, maxLines = 3)
                    }
                    if (!PairingService.notificationsEnabled(ctx)) {
                        Label("Notifications are off — enable them so the pairing prompt can pop up over Wireless debugging.", 12.sp, C.accent, maxLines = 3)
                        Pill("Enable notifications") { Sys.openNotificationSettings(ctx) }
                    }
                    HoverBox(Modifier.height(30.dp), onClick = onTogglePair) {
                        Label(if (showPair) "Hide manual entry" else "Type code manually", 12.sp, C.dim, modifier = Modifier.padding(horizontal = 6.dp))
                    }
                }
                if (!helper && showPair) {
                    Column(
                        Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Label("Manual pairing", 14.sp, C.text, FontWeight.Medium)
                        Label(
                            "1. Open Wireless debugging → Pair device with pairing code (keep the dialog visible).\n" +
                                "2. Type the six-digit code here. The port fills in by itself.",
                            13.sp, C.dim, maxLines = 5,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Field(code, "Pairing code", Modifier.weight(1f)) { code = it.filter(Char::isDigit).take(6) }
                            Field(port, "Port", Modifier.width(110.dp)) { port = it.filter(Char::isDigit).take(5) }
                            Pill("Pair", accent = code.length == 6 && port.isNotEmpty()) {
                                val p = port.toIntOrNull()
                                if (code.length == 6 && p != null) Adb.pair(ctx, p, code, Adb.pairingHost)
                            }
                        }
                        Pill("Open Wireless debugging") { Sys.openWirelessDebugging(ctx) }
                    }
                }
                val incomplete = !canWrite || !flags || !(service && running) || !helper
                if (incomplete && (Prefs.paired || ShizukuBridge.ready) && !Adb.working) {
                    Pill("Finish setup", accent = true) { Adb.provision(ctx) }
                } else if (!canWrite && !Prefs.paired && !ShizukuBridge.ready) {
                    Label("Omadesk has not been set up yet. The setup guide gets you running in under a minute, without a computer.", 13.sp, C.dim, maxLines = 3)
                    Pill("Open setup guide", accent = true) { onOpenGuide() }
                }
            }

            Card("Display") {
                Label("Interface size on the monitor", 15.sp, C.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (v in listOf(85, 100, 115, 130, 150)) {
                        Pill("$v%", accent = scale == v) {
                            scale = v
                            Prefs.scale = v
                            DeskService.instance?.desk?.applyScale()
                        }
                    }
                }
                Label("Larger sizes make text and controls bigger in every app on the monitor. Needs the window helper.", 13.sp, C.dim, maxLines = 3)
                Toggle("Tiling windows", "Arrange windows to fill the monitor instead of letting them overlap. Super+T floats one, Super+L cycles layouts.", tiling) {
                    tiling = it
                    Prefs.tiling = it
                    DeskService.instance?.desk?.setTiling(it)
                }
                Toggle("Reduce motion", "No window animations or desktop live wallpaper motion on the monitor: new windows and maximize or minimize changes appear at once.", reduceMotion) {
                    reduceMotion = it
                    Prefs.reduceMotion = it
                    DeskService.instance?.desk?.decor?.reloadWallpaper()
                }
                Label("Dock", 15.sp, C.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((i, name) in listOf("Auto-hide", "Always", "Off").withIndex()) {
                        Pill(name, accent = dockMode == i) {
                            dockMode = i
                            Prefs.dockMode = i
                            DeskService.instance?.desk?.applyDockMode(i)
                        }
                    }
                }
                Label(
                    "The bar at the bottom of the monitor with the apps button, pinned and running apps. Auto-hide " +
                        "leaves it out while the workspace has windows; the bottom edge brings it back. Super+Shift+D cycles it.",
                    13.sp, C.dim, maxLines = 4,
                )
                Label("Bar", 15.sp, C.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (edge in BarEdge.entries) {
                        Pill(if (edge == BarEdge.TOP) "Top" else "Bottom", accent = barEdge == edge) {
                            barEdge = edge
                            Prefs.barEdge = edge
                            DeskService.instance?.desk?.applyBarEdge(edge)
                        }
                    }
                }
                Pill("Reset bar widget order") {
                    Prefs.barOrder = ""
                    DeskService.instance?.desk?.resetBarOrder()
                }
                Label(
                    "The bar can sit at the top or the bottom of the monitor and the desktop area follows it. " +
                        "Drag a widget on the bar to reorder it within its section; reset puts the default order back.",
                    13.sp, C.dim, maxLines = 4,
                )
            }

            Card("Window rules") {
                Label(
                    "How an app's windows open. A rule sets only the first state: once a window is open, moving, resizing or tiling it wins.",
                    13.sp, C.dim, maxLines = 3,
                )
                val pkgs = (userRules.map { it.pkg } + Rules.shipped.map { it.pkg }).distinct()
                for (pkg in pkgs) {
                    val rule = Rules.resolve(pkg, userRules) ?: continue
                    val mine = userRules.any { it.pkg == pkg }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Label(Apps.get(ctx, pkg)?.label ?: pkg, 15.sp, C.text)
                            Label(Rules.summary(rule) + if (mine) "" else " · default", 13.sp, C.dim)
                        }
                        Spacer(Modifier.width(10.dp))
                        Pill(if (mine) "Edit" else "Override") { ruleEdit = pkg }
                        if (mine) {
                            Spacer(Modifier.width(8.dp))
                            Pill("Delete") {
                                userRules = Rules.remove(userRules, pkg)
                                Prefs.rules = userRules
                                if (ruleEdit == pkg) ruleEdit = null
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(if (rulePick) "Done adding" else "Add app") { rulePick = !rulePick; ruleQuery = "" }
                    if (userRules.isNotEmpty()) Pill("Reset to defaults") {
                        userRules = emptyList()
                        Prefs.rules = userRules
                        ruleEdit = null
                    }
                }
                if (rulePick) {
                    Column(
                        Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.fillMaxWidth().background(C.field).border(1.dp, C.stroke).padding(horizontal = 10.dp, vertical = 9.dp)) {
                            if (ruleQuery.isEmpty()) Label("Search apps", 13.sp, C.dim, mono = true)
                            BasicTextField(
                                ruleQuery, { ruleQuery = it }, Modifier.fillMaxWidth(), singleLine = true,
                                textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(C.accent),
                            )
                        }
                        val hits = installed.filter {
                            ruleQuery.isBlank() || it.second.contains(ruleQuery, true) || it.first.contains(ruleQuery, true)
                        }
                        if (hits.isEmpty()) Label(if (installed.isEmpty()) "Reading the app list…" else "No app matches", 13.sp, C.dim)
                        for ((pkg, name) in hits.take(10)) {
                            HoverBox(Modifier.fillMaxWidth(), onClick = { rulePick = false; ruleQuery = ""; ruleEdit = pkg }) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) { Label(name, 14.sp, C.text) }
                            }
                        }
                        if (hits.size > 10) Label("${hits.size - 10} more: keep typing", 12.sp, C.dim)
                    }
                }
                ruleEdit?.let { pkg ->
                    RuleEditor(
                        pkg, Rules.resolve(pkg, userRules) ?: AppRule(pkg),
                        hasRule = userRules.any { it.pkg == pkg },
                        onSave = { r ->
                            userRules = Rules.put(userRules, r)
                            Prefs.rules = userRules
                            ruleEdit = null
                        },
                        onDelete = {
                            userRules = Rules.remove(userRules, pkg)
                            Prefs.rules = userRules
                            ruleEdit = null
                        },
                        onClose = { ruleEdit = null },
                    )
                }
            }

            Card("Phone as touchpad") {
                Label("Use the phone's screen as a touchpad and keyboard for the monitor when no mouse is attached.", 13.sp, C.dim, maxLines = 3)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Open touchpad", accent = true) { TouchpadActivity.open(ctx) }
                }
                Toggle("Open it automatically", "When a monitor is connected and no mouse is found.", autoTouchpad) {
                    autoTouchpad = it; Prefs.autoTouchpad = it
                }
                Toggle("Keyboard on demand", "Off by default: picking a text field on the monitor brings up the phone's keyboard when no keyboard is attached.", autoKeyboard) {
                    autoKeyboard = it; Prefs.autoKeyboard = it
                }

                SubSection("Launch & orientation")
                Label("Open touchpad in", 13.sp, C.dim)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((value, name) in listOf(Prefs.ORIENT_AUTO to "Auto", Prefs.ORIENT_LANDSCAPE to "Landscape", Prefs.ORIENT_PORTRAIT to "Portrait")) {
                        Pill(name, accent = touchpadStartOrientation == value) {
                            touchpadStartOrientation = value
                            Prefs.touchpadStartOrientation = value
                        }
                    }
                }
                Label("Default mode in landscape", 13.sp, C.dim)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in DeckMode.entries) {
                        Pill(m.label, accent = touchpadLandscapeDeck == m.ordinal) {
                            touchpadLandscapeDeck = m.ordinal
                            Prefs.touchpadLandscapeDeck = m.ordinal
                        }
                    }
                }
                Label("Default mode in portrait", 13.sp, C.dim)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in listOf(DeckMode.PAD, DeckMode.KEYS, DeckMode.MEDIA, DeckMode.NUMPAD)) {
                        Pill(m.label, accent = touchpadPortraitDeck == m.ordinal) {
                            touchpadPortraitDeck = m.ordinal
                            Prefs.touchpadPortraitDeck = m.ordinal
                        }
                    }
                }
                Label("Launch orientation applies to fresh opens; rotate ↻ flips the current session. Keyboard is landscape-only; Game rotates into landscape.", 12.sp, C.dim, maxLines = 3)

                SubSection("Pointer & scrolling")
                SliderRow(
                    "Mouse sensitivity",
                    touchpadSensitivity,
                    TouchpadMath.MIN_SENSITIVITY..TouchpadMath.MAX_SENSITIVITY,
                    default = 100,
                ) {
                    touchpadSensitivity = it
                    Prefs.touchpadSensitivity = it
                }
                SliderRow(
                    "Scroll speed",
                    touchpadScrollSpeed,
                    TouchpadMath.MIN_SCROLL_SPEED..TouchpadMath.MAX_SCROLL_SPEED,
                    default = 100,
                ) {
                    touchpadScrollSpeed = it
                    Prefs.touchpadScrollSpeed = it
                }
                Toggle("Pointer acceleration", "Extra precision for small moves, fast travel on quick flicks.", touchpadAccel) {
                    touchpadAccel = it; Prefs.touchpadAccel = it
                }
                Toggle("Natural scrolling", "Content moves in the same direction as your fingers.", touchpadNaturalScroll) {
                    touchpadNaturalScroll = it; Prefs.touchpadNaturalScroll = it
                }
                Toggle("Inertial scrolling", "Momentum glide after a two-finger flick; touch to stop.", touchpadInertia) {
                    touchpadInertia = it; Prefs.touchpadInertia = it
                }

                SubSection("Gestures & feedback")
                Toggle("Tap to click", "Single-finger tap clicks, two-finger tap right-clicks, three-finger tap middle-clicks.", touchpadTapClick) {
                    touchpadTapClick = it; Prefs.touchpadTapClick = it
                }
                Toggle("Three-finger drag", "Drag windows and text with three fingers (moves desktop swipes to four fingers).", touchpadThreeFingerDrag) {
                    touchpadThreeFingerDrag = it; Prefs.touchpadThreeFingerDrag = it
                }
                Toggle("Pinch to zoom", "Two-finger pinch or spread zooms inside apps (Ctrl+- / Ctrl+=).", touchpadPinchZoom) {
                    touchpadPinchZoom = it; Prefs.touchpadPinchZoom = it
                }
                Toggle("Edge swipes", "Swipe inward from the left bezel for Back, or right bezel for Quick Settings.", touchpadEdgeSwipes) {
                    touchpadEdgeSwipes = it; Prefs.touchpadEdgeSwipes = it
                }
                Toggle("Button haptics", "Subtle micro-pulses for touchpad, keyboard and gamepad buttons.", touchpadHaptics) {
                    touchpadHaptics = it; Prefs.touchpadHaptics = it
                }
                Toggle("Game rumble", "Game force-feedback vibration from the virtual gamepad; independent of button haptics.", gamepadRumble) {
                    gamepadRumble = it; Prefs.gamepadRumble = it
                }

                SubSection("Gamepad")
                Label("Layout preset", 13.sp, C.dim)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((value, name) in listOf(0 to "Xbox", 1 to "Retro", 2 to "Dual-stick")) {
                        Pill(name, accent = gamepadPreset == value) {
                            gamepadPreset = value
                            Prefs.gamepadPreset = value
                        }
                    }
                }
                Label("Arranges the sticks, D-pad and face buttons on the Game deck.", 12.sp, C.dim, maxLines = 2)
                Toggle("Center trackpad", "Steam Deck-style center trackpad; off removes the trackpad bay.", gamepadMiniPad) {
                    gamepadMiniPad = it; Prefs.gamepadMiniPad = it
                }
                Label("Trackpad mode", 13.sp, C.dim)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((value, name) in listOf(0 to "Mouse", 1 to "Right stick")) {
                        Pill(name, accent = gamepadMiniPadMode == value) {
                            gamepadMiniPadMode = value
                            Prefs.gamepadMiniPadMode = value
                        }
                    }
                }
                Label("Mouse moves the desktop pointer; Right stick drives the right analog stick.", 12.sp, C.dim, maxLines = 2)
                Label("Analog as trackpad", 13.sp, C.dim)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((value, name) in listOf(0 to "Off", 1 to "Left", 2 to "Right", 3 to "Both")) {
                        Pill(name, accent = gamepadAnalogTrackpad == value) {
                            gamepadAnalogTrackpad = value
                            Prefs.gamepadAnalogTrackpad = value
                        }
                    }
                }
                Label("Turns the selected analog stick area into a rectangular Steam Deck-style trackpad.", 12.sp, C.dim, maxLines = 3)

                SubSection("Motion controls")
                Label("Gyro aiming tilts the phone to add to the right stick; tilt steering rolls it left/right to add to the left stick X. Motion is additive to the touch sticks (and still drives a stick replaced by an analog trackpad). Both are off by default; sensors pause when Game is left, the screen blacks out, or the tuning sheet is open.", 12.sp, C.dim, maxLines = 5)
                Toggle("Gyro aiming", "Tilt the phone to aim: gyroscope motion adds to the right stick X/Y. Hold it like a gamepad; holding still reads zero.", gamepadGyroAim) {
                    gamepadGyroAim = it; Prefs.gamepadGyroAim = it
                }
                SliderRow(
                    "Gyro sensitivity",
                    gamepadGyroSensitivity,
                    MotionControls.MIN_SENSITIVITY_PCT..MotionControls.MAX_SENSITIVITY_PCT,
                    default = MotionControls.DEFAULT_SENSITIVITY_PCT,
                ) {
                    gamepadGyroSensitivity = it
                    Prefs.gamepadGyroSensitivity = it
                }
                Toggle("Invert gyro Y", "Flip the vertical gyro aiming axis for games that expect opposite pitch.", gamepadGyroInvertY) {
                    gamepadGyroInvertY = it; Prefs.gamepadGyroInvertY = it
                }
                Toggle("Tilt steering", "Roll the phone left or right like a wheel to add to the left stick X. Neutral is auto-calibrated when Game starts and whenever tilt is switched on; hold the phone comfortably at that moment.", gamepadTiltSteer) {
                    gamepadTiltSteer = it; Prefs.gamepadTiltSteer = it
                }
                SliderRow(
                    "Tilt sensitivity",
                    gamepadTiltSensitivity,
                    MotionControls.MIN_SENSITIVITY_PCT..MotionControls.MAX_SENSITIVITY_PCT,
                    default = MotionControls.DEFAULT_SENSITIVITY_PCT,
                ) {
                    gamepadTiltSensitivity = it
                    Prefs.gamepadTiltSensitivity = it
                }
                SliderRow(
                    "Tilt deadzone",
                    gamepadTiltDeadzone,
                    MotionControls.MIN_TILT_DEADZONE_DEG..MotionControls.MAX_TILT_DEADZONE_DEG,
                    default = MotionControls.DEFAULT_TILT_DEADZONE_DEG,
                    unit = "°",
                    step = 1,
                ) {
                    gamepadTiltDeadzone = it
                    Prefs.gamepadTiltDeadzone = it
                }

                SubSection("OLED display & battery")
                Label("Default mode on open", 15.sp, C.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((mode, label) in listOf(0 to "Normal", 1 to "Dim", 2 to "Blackout")) {
                        Pill(label, accent = touchpadDefaultOled == mode) {
                            touchpadDefaultOled = mode
                            Prefs.touchpadDefaultOled = mode
                        }
                    }
                }
                SliderRow(
                    "Dim brightness",
                    touchpadDimBrightness,
                    1..50,
                    default = 3,
                ) {
                    touchpadDimBrightness = it
                    Prefs.touchpadDimBrightness = it
                }
                Label("Auto-blackout when idle", 15.sp, C.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((secs, label) in listOf(0 to "Off", 15 to "15s", 30 to "30s", 60 to "60s")) {
                        Pill(label, accent = touchpadIdleBlackout == secs) {
                            touchpadIdleBlackout = secs
                            Prefs.touchpadIdleBlackout = secs
                        }
                    }
                }
                Toggle("Pixel dither", "Show an animated pixel-dither ripple and trail under fingers on the pad.", touchpadTouchGlow) {
                    touchpadTouchGlow = it; Prefs.touchpadTouchGlow = it
                }
                Toggle("Keep screen awake", "Prevent the phone from sleeping while the touchpad is open.", touchpadKeepAwake) {
                    touchpadKeepAwake = it; Prefs.touchpadKeepAwake = it
                }
            }

            Card("Look") {
                Label("Theme", 15.sp, C.text)
                ThemePicker(themeId) { id ->
                    themeId = id
                    C.applyTo(id, ctx)
                    onApplySystemBars()
                    // The desktop background follows the theme; it caches its bitmap.
                    DeskService.instance?.desk?.decor?.reloadWallpaper()
                }
                Label("App icon", 15.sp, C.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((mode, label) in listOf(
                        Prefs.ICON_AUTO to "Auto",
                        Prefs.ICON_LIGHT to "Light",
                        Prefs.ICON_DARK to "Dark",
                    )) {
                        Pill(label, accent = iconMode == mode) {
                            iconMode = mode
                            Prefs.iconMode = mode
                            AppIcon.sync(ctx)
                        }
                    }
                }
                SubSection("Wallpaper")
                val phoneWallpaperStatus = remember(foreground, configVersion, resumeTick) { readPhoneWallpaperStatus(ctx) }
                val photoSelected = wallpaper == -1 && photoPreview != null
                val weLibrary = remember(ctx, configVersion, weRevision) {
                    try {
                        WeStore.supportedLibrary(ctx)
                    } catch (_: Throwable) {
                        emptyList<WeWallpaper>()
                    }
                }
                val weLegacyCount = remember(ctx, configVersion, weRevision) {
                    try {
                        WeStore.legacyCount(ctx)
                    } catch (_: Throwable) {
                        0
                    }
                }
                val weActive = weSelected.isNotBlank() && weLibrary.any { it.id == weSelected }
                val themePreview = remember(configVersion, themeId, C.dark) {
                    Wallpaper.render(360, 150, 0).asImageBitmap()
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val selected = !photoSelected && !weActive
                        val chooseTheme = {
                            weSelected = ""
                            Prefs.weWallpaper = ""
                            wallpaper = 0
                            Prefs.wallpaper = 0
                            DeskService.instance?.desk?.decor?.reloadWallpaper()
                        }
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(2.4f).background(C.field)
                                .border(if (selected) 2.dp else 1.dp, if (selected) C.accent else C.stroke)
                                .semantics {
                                    contentDescription = "Theme wallpaper"
                                    role = Role.RadioButton
                                    this.selected = selected
                                    onClick(label = "Choose Theme") { chooseTheme(); true }
                                }
                                .mouseClick { chooseTheme() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(themePreview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                        Label("Theme", 12.sp, if (selected) C.text else C.dim, mono = true)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val selected = photoSelected && !weActive
                        val choosePhoto = {
                            if (photoPreview != null) {
                                weSelected = ""
                                Prefs.weWallpaper = ""
                                wallpaper = -1
                                Prefs.wallpaper = -1
                                DeskService.instance?.desk?.decor?.reloadWallpaper()
                            } else {
                                onPickWallpaper()
                            }
                        }
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(2.4f).background(C.field)
                                .border(if (selected) 2.dp else 1.dp, if (selected) C.accent else C.stroke)
                                .semantics {
                                    contentDescription = "Your photo wallpaper"
                                    role = Role.RadioButton
                                    this.selected = selected
                                    onClick(label = if (photoPreview != null) "Choose your photo" else "Choose a photo") {
                                        choosePhoto(); true
                                    }
                                }
                                .mouseClick { choosePhoto() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (photoPreview != null) Image(photoPreview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Label("No photo", 12.sp, C.dim)
                        }
                        Label("Your photo", 12.sp, if (selected) C.text else C.dim, mono = true)
                    }
                }
                Pill(if (photoPreview != null) "Choose another photo" else "Choose a photo") { onPickWallpaper() }
                Toggle(
                    "Live wallpaper",
                    "Gentle motion on the desktop wallpaper. Pauses when the monitor sleeps, windows cover it, or Reduce motion is on.",
                    liveWallpaper,
                ) { on ->
                    liveWallpaper = on
                    Prefs.liveWallpaper = on
                    DeskService.instance?.desk?.decor?.reloadWallpaper()
                }
                if (liveWallpaper || phoneWallpaperStatus.ours) {
                    if (!weActive) {
                        if (!photoSelected) {
                            Label("Style", 15.sp, C.text)
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                for (style in LiveStyle.entries) {
                                    val selected = LiveStyle.parse(liveStyle) == style
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val chooseStyle = {
                                            liveStyle = style.id
                                            Prefs.liveStyle = style.id
                                            DeskService.instance?.desk?.decor?.reloadWallpaper()
                                        }
                                        Box(
                                            Modifier.fillMaxWidth().aspectRatio(2.4f).background(C.field)
                                                .border(if (selected) 2.dp else 1.dp, if (selected) C.accent else C.stroke)
                                                .semantics {
                                                    contentDescription = "${style.label} live wallpaper style"
                                                    role = Role.RadioButton
                                                    this.selected = selected
                                                    onClick(label = "Choose ${style.label}") { chooseStyle(); true }
                                                }
                                                .mouseClick { chooseStyle() },
                                        ) {
                                            LiveStylePreview(style, Modifier.fillMaxSize())
                                        }
                                        Label(style.label, 12.sp, if (selected) C.text else C.dim, mono = true, maxLines = 1)
                                    }
                                }
                            }
                            val desc = when (LiveStyle.parse(liveStyle)) {
                                LiveStyle.DRIFT -> "Soft theme-coloured glows circle the background slowly."
                                LiveStyle.SHEEN -> "A faint band of accent light sweeps across every 24 seconds."
                                LiveStyle.GRID -> "A faint dot grid breathes in a slow diagonal wave."
                            }
                            Label(desc, 13.sp, C.dim, maxLines = 2)
                        } else {
                            Label("Photo drift — your photo zooms and drifts very slowly.", 13.sp, C.dim, maxLines = 2)
                        }
                    }
                    if (liveWallpaper && reduceMotion) {
                        Label("Paused on desktop: Reduce motion is on in Display.", 12.sp, C.accent, maxLines = 2)
                    }
                }
                WeWallpaperSection(
                    ctx = ctx,
                    items = weLibrary,
                    selectedId = if (weActive) weSelected else "",
                    legacyCount = weLegacyCount,
                    status = weStatus,
                    busy = weBusy,
                    liveWallpaper = liveWallpaper,
                    onSelect = { item ->
                        weSelected = item.id
                        Prefs.weWallpaper = item.id
                        Prefs.liveWallpaper = true
                        liveWallpaper = true
                        DeskService.instance?.desk?.decor?.reloadWallpaper()
                    },
                    onRemove = { id -> if (!weBusy) onRemoveWe(id) },
                    onFavorite = { item -> if (!weBusy) onFavoriteWe(item) },
                    onImportFile = { if (!weBusy) onImportWeFile() },
                    onImportFolder = { if (!weBusy) onImportWeFolder() },
                    onCleanupLegacy = { if (!weBusy) onCleanupWeLegacy() },
                )
                SubSection("Phone home screen")
                val phoneWallpaperLabel = if (phoneWallpaperStatus.ours) {
                    if (weActive) {
                        val name = weLibrary.firstOrNull { it.id == weSelected }?.title ?: "Wallpaper Engine"
                        "Phone wallpaper: Omadesk · $name"
                    } else {
                        val style = if (photoSelected) " · Photo drift" else " · ${LiveStyle.parse(liveStyle).label}"
                        "Phone wallpaper: Omadesk$style"
                    }
                } else {
                    phoneWallpaperStatus.label
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(7.dp).background(if (phoneWallpaperStatus.ours) C.ok else C.dim))
                    Label(
                        phoneWallpaperLabel,
                        14.sp,
                        if (phoneWallpaperStatus.ours) C.text else C.dim,
                        mono = true,
                        maxLines = 2,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Label(
                        "Changes your phone's system wallpaper using the wallpaper selected above (theme, photo or imported Wallpaper Engine item). Android will ask you to confirm; the desktop keeps its own wallpaper.",
                        13.sp, C.dim, modifier = Modifier.weight(1f), maxLines = 5,
                    )
                    Pill("Use on phone…") {
                        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                            WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                            ComponentName(ctx, OmadeskWallpaperService::class.java),
                        )
                        if (ctx !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            ctx.startActivity(intent)
                        } catch (_: Exception) {
                            val chooser = Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)
                            if (ctx !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            try {
                                ctx.startActivity(chooser)
                            } catch (_: Exception) {
                                Toast.makeText(ctx, "No live wallpaper picker found", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }

            RemotePlayCard()

            TermuxCard()

            Card("Behaviour") {
                Toggle("Do not disturb while docked", "Silences the phone while a monitor is connected and turns it back when you unplug.", dockDnd) {
                    dockDnd = it; Prefs.dockDnd = it
                    DeskService.instance?.desk?.applyDockDnd()
                }
                Toggle("Show notifications on the monitor", "A card in the top right corner when one arrives, and a list in quick settings.", notifications) {
                    notifications = it; Prefs.notifications = it
                }
                Toggle("Keep the mouse on the monitor", "Bind external mice and touchpads to the monitor while it is connected.", autoMouse) {
                    autoMouse = it; Prefs.autoMouse = it
                    ShellClient.request("mouse", if (it) Sys.monitor(ctx)?.displayId ?: -1 else -1)
                }
                if (LaunchPolicy.miuiFreeformAvailable()) {
                    Toggle("Turn the phone screen off when docked", "The monitor stays on. Press the power button to bring the phone screen back.", panelOff) {
                        panelOff = it; Prefs.panelOff = it
                    }
                }
                if (canWrite) {
                    Toggle("Hide Developer options", "Turns Developer options off for banking and game apps while keeping Wireless debugging working.", hideDevOptions) { on ->
                        hideDevOptions = on
                        Prefs.hideDevOptions = on
                        Sys.applyHideDevOptions(ctx, on)
                    }
                }
            }

            Card("Configuration") {
                Label("Save every desktop setting to one JSON file, or load one from another phone or an older install.", 13.sp, C.dim, maxLines = 3)
                Label(
                    "Included: theme, wallpaper (with your photo), live wallpaper (on/off and style), Wallpaper Engine " +
                        "selection (your imported library stays on this device), interface size, dock, tiling, " +
                        "window gaps, bar background, workspace count with its layouts and splits, pinned apps, night light, " +
                        "notifications, mouse binding, touchpad, keyboard, phone screen, do not disturb and full-size windows.",
                    13.sp, C.dim, maxLines = 10,
                )
                Label("Never included: the Wireless debugging pairing and its key, window positions, the clipboard and the shell history.", 13.sp, C.dim, maxLines = 4)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Export", accent = true) { onExportConfig() }
                    Pill("Import") { onImportConfig() }
                }
                if (configStatus.isNotEmpty()) Label(configStatus, 13.sp, C.accent, maxLines = 3)
            }

            Card("Keyboard shortcuts") {
                Label(
                    "Every desktop shortcut can be changed. Super+K shows the same list on the monitor.",
                    13.sp, C.dim, maxLines = 3,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Edit shortcuts", accent = true) { onOpenKeymap() }
                }
                Shortcut("Super + Space", "Open app launcher")
                Shortcut("Super + Alt + Space", "Open desktop menu")
                Shortcut("Alt + Tab", "Switch between windows")
                Shortcut("Super + Q / Alt + F4", "Close the window")
            }

            Card("Mouse") {
                Shortcut("Drag title bar", "Move; drag to an edge or corner to snap, to the top to maximize")
                Shortcut("Double-click title", "Maximize or restore")
                Shortcut("Drag edges", "Resize")
                Shortcut("Right-click title", "Window menu with every snap layout")
                Shortcut("Right-click icon", "Window and pin options")
                Shortcut("Middle-click icon", "Close the app's windows")
            }

            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Label("Omadesk ${BuildConfig.VERSION_NAME}", 12.sp, C.dim, modifier = Modifier.weight(1f))
                HoverBox(Modifier.height(30.dp), onClick = {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.REPO}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }) { Label("github.com/${BuildConfig.REPO}", 12.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp)) }
            }
        }
    }
}

private data class PhoneWallpaperStatus(val label: String, val ours: Boolean)

private fun readPhoneWallpaperStatus(ctx: Context): PhoneWallpaperStatus {
    val ours = ComponentName(ctx.packageName, OmadeskWallpaperService::class.java.name)
    return try {
        val info = WallpaperManager.getInstance(ctx).getWallpaperInfo()
        when {
            info == null -> PhoneWallpaperStatus("Phone wallpaper: static", false)
            info.component == ours -> PhoneWallpaperStatus("Phone wallpaper: Omadesk", true)
            else -> PhoneWallpaperStatus("Phone wallpaper: another app", false)
        }
    } catch (_: SecurityException) {
        PhoneWallpaperStatus("Phone wallpaper: unavailable", false)
    } catch (_: Exception) {
        PhoneWallpaperStatus("Phone wallpaper: unavailable", false)
    }
}

/** Static representative sample of each live wallpaper style, drawn from the active theme palette. */
@Composable
private fun LiveStylePreview(style: LiveStyle, modifier: Modifier = Modifier) {
    val bg = C.bg
    val code = C.code
    val accent = C.accent
    val ok = C.ok
    val text = C.text
    Canvas(modifier.clipToBounds()) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(bg, code), start = Offset(0f, 0f), end = Offset(w, h)))
        drawRect(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.42f), accent.copy(alpha = 0f)),
                center = Offset(w * 0.22f, h * 0.3f),
                radius = w * 0.48f,
            ),
        )
        drawRect(
            Brush.radialGradient(
                listOf(ok.copy(alpha = 0.26f), ok.copy(alpha = 0f)),
                center = Offset(w * 0.8f, h * 0.72f),
                radius = w * 0.44f,
            ),
        )
        when (style) {
            LiveStyle.DRIFT -> Unit
            LiveStyle.SHEEN -> drawLine(
                brush = Brush.linearGradient(
                    listOf(accent.copy(alpha = 0f), accent.copy(alpha = 0.20f), accent.copy(alpha = 0f)),
                    start = Offset(0f, 0f),
                    end = Offset(w, 0f),
                ),
                start = Offset(w * 0.4f, h * 1.1f),
                end = Offset(w * 0.72f, -h * 0.1f),
                strokeWidth = h * 0.26f,
            )
            LiveStyle.GRID -> {
                val cols = 4
                val rows = 2
                for (r in 0..rows) for (c in 0..cols) {
                    val wave = 0.5f + 0.5f * kotlin.math.sin((c / (cols + 1f) + r / (rows + 1f)) * 9.4f)
                    drawCircle(
                        text.copy(alpha = 0.10f + 0.22f * wave),
                        radius = w * 0.011f,
                        center = Offset(w * (c + 1) / (cols + 2), h * (r + 1) / (rows + 2)),
                    )
                }
            }
        }
    }
}

/** Edits one app's rule: float mode, workspace, remembered size and maximize. */
@Composable
private fun RuleEditor(
    pkg: String,
    start: AppRule,
    hasRule: Boolean,
    onSave: (AppRule) -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    var draft by remember(pkg) { mutableStateOf(start) }
    Column(
        Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label(Apps.get(ctx, pkg)?.label ?: pkg, 15.sp, C.text, FontWeight.Medium)
        Label("Applies to new windows of this app.", 13.sp, C.dim)
        Label("Float", 13.sp, C.dim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((mode, name) in listOf(FloatMode.Default to "Default", FloatMode.Always to "Float", FloatMode.Never to "Never")) {
                Pill(name, accent = draft.float == mode) { draft = draft.copy(float = mode) }
            }
        }
        Label("Open on workspace", 13.sp, C.dim)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Any", accent = draft.workspace == 0) { draft = draft.copy(workspace = 0) }
            for (i in 1..Prefs.wsCount) Pill("$i", accent = draft.workspace == i) { draft = draft.copy(workspace = i) }
        }
        Toggle("Remember size and position", "A floated window opens where you left it.", draft.remember) {
            draft = draft.copy(remember = it)
        }
        Toggle("Maximize on open", "Fills the desk area.", draft.maximize) {
            draft = draft.copy(maximize = it, fullscreen = if (it) false else draft.fullscreen)
        }
        Toggle("Full screen on open", "Covers the whole display in full screen when the app opens.", draft.fullscreen) {
            draft = draft.copy(fullscreen = it, maximize = if (it) false else draft.maximize)
        }
        Label("Max width", 13.sp, C.dim)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val offMax = if (Rules.hasShippedMaxWidth(pkg)) -1 else 0
            Pill("Off", accent = draft.maxWidth <= 0) { draft = draft.copy(maxWidth = offMax) }
            Pill("Phone", accent = draft.maxWidth == 420) { draft = draft.copy(maxWidth = 420) }
            for (w in listOf(540, 640, 800, 1000)) {
                Pill("${w}dp", accent = draft.maxWidth == w) { draft = draft.copy(maxWidth = w) }
            }
        }
        Label("Density (DPI)", 13.sp, C.dim)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Auto", accent = draft.dpi == 0) { draft = draft.copy(dpi = 0) }
            for (d in listOf(160, 200, 240, 280, 320, 400, 480)) {
                Pill("$d", accent = draft.dpi == d) { draft = draft.copy(dpi = d) }
            }
            Pill("Phone", accent = draft.dpi == -1) { draft = draft.copy(dpi = -1) }
        }
        Label("Per-app DPI fixes broken scaling in tablet/React Native apps; Max width keeps portrait-only apps narrow.", 12.sp, C.dim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Save", accent = true) { onSave(draft) }
            Pill("Cancel") { onClose() }
            if (hasRule) Pill("Delete") { onDelete() }
        }
    }
}
