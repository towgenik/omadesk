package dev.omadesk.settings

import dev.omadesk.wm.*

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import dev.omadesk.DeskService
import dev.omadesk.PairingService
import dev.omadesk.adb.Adb
import dev.omadesk.adb.DebugSwitchState
import dev.omadesk.adb.ShizukuBridge
import dev.omadesk.config.Prefs
import dev.omadesk.config.Sys
import dev.omadesk.shell.ShellClient
import dev.omadesk.ui.C
import dev.omadesk.ui.HoverBox
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import kotlinx.coroutines.delay

@Composable
fun SetupGuide(
    foreground: Boolean,
    startReady: Boolean,
    onStartPairing: () -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    var canWrite by remember { mutableStateOf(Sys.canWrite(ctx)) }
    var flags by remember { mutableStateOf(Sys.flagsOn(ctx)) }
    var service by remember { mutableStateOf(Sys.serviceOn(ctx) && DeskService.instance != null) }
    var helper by remember { mutableStateOf(ShellClient.connected) }
    var monitor by remember { mutableStateOf(Sys.monitor(ctx) != null) }
    var devOptionsState by remember { mutableStateOf(Sys.devOptionsState(ctx)) }
    var wifi by remember { mutableStateOf(Sys.wifiConnected(ctx)) }
    var paired by remember { mutableStateOf(Prefs.paired) }
    var step by remember { mutableStateOf(if (startReady || (canWrite && flags && service && helper)) 1 else 0) }
    var code by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var otherWays by remember { mutableStateOf(false) }

    LaunchedEffect(foreground) {
        if (!foreground) return@LaunchedEffect
        while (true) {
            canWrite = Sys.canWrite(ctx)
            flags = Sys.flagsOn(ctx)
            service = Sys.serviceOn(ctx) && DeskService.instance != null
            helper = ShellClient.connected
            monitor = Sys.monitor(ctx) != null
            devOptionsState = Sys.devOptionsState(ctx)
            wifi = Sys.wifiConnected(ctx)
            paired = Prefs.paired
            delay(700)
        }
    }
    LaunchedEffect(Adb.pairingPort) { if (Adb.pairingPort > 0) port = Adb.pairingPort.toString() }

    val all = canWrite && flags && service && helper
    val titles = listOf("Set up", "Start using")
    var prevPaired by remember { mutableStateOf(paired) }
    var prevAll by remember { mutableStateOf(all) }

    LaunchedEffect(startReady) { if (startReady) step = 1 }
    LaunchedEffect(paired, all) {
        if (step == 0 && ((!prevPaired && paired) || (!prevAll && all))) step = 1
        prevPaired = paired
        prevAll = all
    }

    fun finish() {
        Prefs.onboarded = true
        onClose()
    }

    BackHandler(enabled = step > 0 || Prefs.onboarded) {
        if (step > 0) step-- else onClose()
    }

    Box(Modifier.fillMaxSize().background(C.bg).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                titles.indices.forEach { i ->
                    val stepDone = (i == 0 && (paired || ShizukuBridge.ready || all)) || (i == 1 && all)
                    Box(
                        Modifier.weight(1f).height(4.dp)
                            .background(if (i == step) C.accent else if (stepDone) C.ok else C.field),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Step ${step + 1} of ${titles.size} · ${titles[step]}", 12.sp, C.dim, mono = true, modifier = Modifier.weight(1f))
                HoverBox(Modifier.height(30.dp), onClick = { finish() }) {
                    Label(if (Prefs.onboarded) "Close" else "Skip", 12.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                }
            }
            Spacer(Modifier.height(16.dp))

            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (step == 0) {
                    GuideTitle("Set up Omadesk", "Turn any USB-C monitor into a desktop on this phone — no computer, no root.")

                    if (ShizukuBridge.available && !all) {
                        Column(
                            Modifier.fillMaxWidth().background(C.code).border(1.dp, C.accent).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Label("Fast setup via Shizuku", 14.sp, C.text, FontWeight.Medium, mono = true)
                            Label("Shizuku is running (uid ${ShizukuBridge.uid}). Skip Wireless debugging and set up in one tap.", 13.sp, C.dim, maxLines = 3)
                            Pill(
                                if (ShizukuBridge.granted) "Set up via Shizuku" else "Authorize & set up",
                                accent = true,
                            ) {
                                if (ShizukuBridge.granted) {
                                    step = 1
                                    Adb.provision(ctx)
                                } else {
                                    ShizukuBridge.requestPermission { ok ->
                                        if (ok) {
                                            step = 1
                                            Adb.provision(ctx)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!paired && !all) {
                        GuideCard {
                            Label("Before you pair", 14.sp, C.text, FontWeight.Medium, mono = true)
                            GuideStatus(wifi, "Wi-Fi connected", "Connect to Wi-Fi")
                            if (!wifi) {
                                Label("Wireless debugging needs Wi-Fi during setup.", 12.sp, C.dim, maxLines = 2)
                                Pill("Open Wi-Fi", accent = true) { Sys.open(ctx, Settings.ACTION_WIFI_SETTINGS) }
                            }
                            GuideStatus(
                                devOptionsState == DebugSwitchState.ON,
                                "Developer options unlocked",
                                if (devOptionsState == DebugSwitchState.UNKNOWN) "Developer options (hidden on Android 17)" else "Unlock Developer options",
                            )
                            if (devOptionsState != DebugSwitchState.ON) {
                                Label("Open About phone and tap “OS version” 7 times.", 12.sp, C.dim, maxLines = 2)
                                Pill("Open About phone", accent = devOptionsState == DebugSwitchState.OFF) {
                                    Sys.open(ctx, Settings.ACTION_DEVICE_INFO_SETTINGS)
                                }
                            }
                        }
                    }

                    GuideCard {
                        Label("Pair this phone", 14.sp, C.text, FontWeight.Medium, mono = true)
                        if (paired) {
                            GuideStatus(true, "Paired with this phone", "")
                            Label("Omadesk is paired and ready to finish setup.", 13.sp, C.dim, maxLines = 2)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!all) Pill("Continue setup", accent = true) { step = 1 }
                                Pill("Re-pair") { onStartPairing() }
                            }
                        } else {
                            NumberedStep("1", "Tap Start pairing below — Wireless debugging opens.")
                            NumberedStep("2", "Turn on Wireless debugging (if off), then tap “Pair device with pairing code”.")
                            NumberedStep("3", "Tap “Enter pairing code” in the popup notification and type the 6 digits.")
                            val prereqsReady = wifi && devOptionsState != DebugSwitchState.OFF
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Pill(
                                    if (PairingService.running) "Open Wireless debugging" else "Start pairing",
                                    accent = prereqsReady && !ShizukuBridge.available,
                                ) { onStartPairing() }
                                if (PairingService.running) {
                                    Pill("Stop") { PairingService.stop(ctx) }
                                }
                            }
                            if (!prereqsReady && !PairingService.running && !all) {
                                Label("Finish the checklist above first.", 12.sp, C.dim, maxLines = 2)
                            }
                            if (PairingService.running) {
                                Label("Listening for pairing dialog… Tap “Pair device with pairing code” and type the 6 digits in the popup.", 12.sp, C.dim, maxLines = 3)
                            }
                            if (!PairingService.notificationsEnabled(ctx)) {
                                Label("Notifications are off — enable them so the pairing popup can appear.", 12.sp, C.accent, maxLines = 3)
                                Pill("Enable notifications") { Sys.openNotificationSettings(ctx) }
                            }
                            if (Adb.status.isNotEmpty()) Label(Adb.status, 13.sp, C.accent, maxLines = 4)
                        }
                    }

                    if (!paired && !all) {
                        HoverBox(Modifier.height(34.dp), onClick = { otherWays = !otherWays }) {
                            Label(if (otherWays) "Hide other ways to pair" else "Other ways to pair", 13.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                        }
                        if (otherWays) GuideCard {
                            Label("Type code manually", 14.sp, C.text, FontWeight.Medium, mono = true)
                            Label("Keep the pairing dialog visible in split screen or a floating window.", 12.sp, C.dim, maxLines = 2)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Field(code, "Pairing code", Modifier.weight(1f)) { code = it.filter(Char::isDigit).take(6) }
                                Field(port, "Port", Modifier.width(110.dp)) { port = it.filter(Char::isDigit).take(5) }
                                Pill("Pair", accent = code.length == 6 && port.isNotEmpty()) {
                                    val p = port.toIntOrNull()
                                    if (code.length == 6 && p != null) Adb.pair(ctx, p, code, Adb.pairingHost)
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(C.stroke))
                            Label("Use a computer instead", 14.sp, C.text, FontWeight.Medium, mono = true)
                            Label("Run once via adb, then start the helper with scripts/start-helper.sh from the repository.", 12.sp, C.dim, maxLines = 2)
                            Code("adb shell pm grant dev.omadesk android.permission.WRITE_SECURE_SETTINGS")
                        }
                    }
                } else {
                    LaunchedEffect(Unit) { if (!all && (paired || ShizukuBridge.ready) && !Adb.working) Adb.provision(ctx) }
                    GuideTitle(
                        if (all) "You're ready" else if (Adb.working) "Finishing setup…" else "Almost there",
                        if (all) {
                            if (monitor) "Your monitor is connected — the desktop is live."
                            else "Plug your phone into a USB-C monitor or dock and the desktop opens automatically."
                        } else if (Adb.working) {
                            "Omadesk is turning on desktop mode and starting its helper. This takes a few seconds."
                        } else {
                            "One more thing is needed before the desktop can start."
                        },
                    )

                    GuideCard {
                        if (all) {
                            GuideStatus(true, "Setup complete — desktop mode, service & helper running", "")
                        } else {
                            val live = Adb.steps
                            if (live.isNotEmpty()) {
                                live.forEach { st ->
                                    GuideStatus(
                                        st.state == 2,
                                        st.label,
                                        st.label + if (st.state == 1) " …" else if (st.state == 3) " — failed" else "",
                                    )
                                }
                            } else {
                                GuideStatus(canWrite, "Permission to change settings", "Permission to change settings — missing")
                                GuideStatus(flags, "Desktop mode", "Desktop mode — off")
                                GuideStatus(service, "Desktop service", "Desktop service — not running")
                                GuideStatus(helper, "Window helper", "Window helper — not running")
                            }
                        }
                        GuideStatus(monitor, "Monitor connected", "Waiting for a USB-C monitor or dock")
                    }

                    if (!all && !Adb.working) {
                        if (Adb.status.isNotEmpty()) Label(Adb.status, 13.sp, C.accent, maxLines = 5)
                        if (Adb.needsRestrictedSettings) GuideCard {
                            Label("Allow restricted settings", 14.sp, C.text, FontWeight.Medium, mono = true)
                            Bullet("Android blocked the accessibility service because Omadesk was installed from a browser or file manager.")
                            Bullet("Open App info → ⋮ → Allow restricted settings, then tap Try again. Do this if Android keeps turning accessibility off or says “App was denied access”.")
                            Pill("Open App info") { Sys.openAppInfo(ctx) }
                        }
                        if (!service && !Adb.needsRestrictedSettings) {
                            Label(
                                "Installed from a browser or file manager? If Android keeps turning accessibility off or says “App was denied access”, open App info → ⋮ → Allow restricted settings, then tap Try again.",
                                12.sp, C.dim, maxLines = 4,
                            )
                        }
                        if (Adb.needsSecurityToggle) GuideCard {
                            Label("One Xiaomi setting needed", 14.sp, C.text, FontWeight.Medium, mono = true)
                            Bullet("In Developer options, turn on “USB debugging (Security settings)”. The phone asks you to sign in to a Mi account and confirm three warnings.")
                            Pill("Open Developer options") { Sys.openDevOptions(ctx) }
                        }
                        Pill(if (paired || ShizukuBridge.ready) "Try again" else "Go back and pair", accent = true) {
                            if (paired || ShizukuBridge.ready) Adb.provision(ctx) else step = 0
                        }
                    }

                    if (all) {
                        GuideCard {
                            Label("How to use Omadesk", 14.sp, C.text, FontWeight.Medium, mono = true)
                            Shortcut("Super + Space", "Open app launcher")
                            Shortcut("Super + Alt + Space", "Desktop menu (themes, layouts, settings)")
                            Shortcut("Super + K", "Show all shortcuts on the monitor")
                            Shortcut("Super + F / F11", "Full screen (Super + Q closes a window)")
                            Shortcut("Super + 1…9", "Switch workspaces")
                            Box(Modifier.fillMaxWidth().height(1.dp).background(C.stroke))
                            Bullet("No mouse or keyboard? Your phone automatically turns into a touchpad and keyboard when a monitor connects.")
                            Bullet("Drag a window's title bar to move or snap; right-click it for tiling and layout options.")
                            Bullet("Need to pause for a banking app or game? Add the Omadesk Quick Settings tile to toggle it off and on.")
                            Bullet("After restarting your phone, connect to Wi-Fi once (or run Shizuku) so Omadesk can restart its helper.")
                        }

                        GuideCard {
                            Label("Keep Omadesk running", 14.sp, C.text, FontWeight.Medium, mono = true)
                            Bullet("HyperOS closes background apps it thinks are idle. Lock Omadesk in Recents and set its battery use to “No restrictions”.")
                            Pill("Open app settings") {
                                try {
                                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                } catch (_: Exception) {}
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (step > 0) Pill(if (all) "Pairing & setup" else "Back") { step = 0 }
                Spacer(Modifier.weight(1f))
                if (step == 1) {
                    Pill("Done", accent = true) { finish() }
                } else {
                    val readyNext = paired || ShizukuBridge.ready || all
                    Pill(if (readyNext) "Next" else "Skip for now", accent = readyNext) { step = 1 }
                }
            }
        }
    }
}
