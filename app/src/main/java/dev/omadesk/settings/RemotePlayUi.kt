package dev.omadesk.settings

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dev.omadesk.config.Sys
import dev.omadesk.remote.RemoteClientInfo
import dev.omadesk.remote.RemoteHost
import dev.omadesk.remote.RemoteHostState
import dev.omadesk.remote.RemotePendingRequest
import dev.omadesk.remote.RemotePrefs
import dev.omadesk.ui.C
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import kotlinx.coroutines.delay

private const val REMOTE_SUMMARY =
    "Share this phone as a virtual Xbox gamepad for friends on the same Wi-Fi (Player 2+) or through an optional " +
        "internet link. Every controller must be approved on this phone. While running, a foreground service keeps " +
        "the phone and app awake."

private const val TUNNEL_DETAIL =
    "Creates a public HTTPS link via an opentunnel relay so friends outside your Wi-Fi can join. " +
        "Requires internet; still approval-gated."

private const val WIFI_WARNING =
    "Same Wi-Fi is plain HTTP: trusted networks only. Others on it may intercept or alter the page. " +
        "On untrusted Wi-Fi use the Internet link; rotate if in doubt."

private const val POINTER_WARNING =
    "Full mouse control of the host phone and desktop. Approve only someone you trust with your device."

private const val MAX_VISIBLE_ROWS = 16

/**
 * Settings card for hosting Remote Play: start/stop the foreground host, share the LAN or
 * optional internet join link (QR, copy, share, rotate), approve or deny pending controllers,
 * review connected players and panic-stop all remote input.
 */
@Composable
fun RemotePlayCard() {
    val ctx = LocalContext.current
    var state by remember { mutableStateOf(RemoteHost.state()) }
    DisposableEffect(Unit) {
        val l = { s: RemoteHostState -> state = s }
        RemoteHost.addListener(l)
        state = RemoteHost.state()
        onDispose { RemoteHost.removeListener(l) }
    }
    // The host state has no boolean for the tunnel preference; keep it here and resync it from
    // the persisted intent and the live tunnel status so a recreated card still shows the truth.
    var tunnelWanted by remember { mutableStateOf(false) }
    LaunchedEffect(state.running, state.tunnelUrl, state.tunnelStatus) {
        if (!state.running) {
            tunnelWanted = false
            // The host persists the tunnel toggle; clear it whenever the service is off so a
            // later start (including after the notification Stop action) defaults to LAN only.
            try {
                RemoteHost.setTunnelEnabled(ctx, false)
            } catch (_: Throwable) {
            }
            return@LaunchedEffect
        }
        tunnelWanted = when {
            state.tunnelUrl != null -> true
            // Terminal failure/stop clears the URL: drop the toggle so turning it on again
            // goes through RemoteHost.setTunnelEnabled and starts a fresh attempt.
            isTerminalTunnelStatus(state.tunnelStatus) -> false
            state.tunnelStatus == "Off" -> false
            // Still starting ("Setting up tunnel…", "Connecting…"): keep/adopt the persisted
            // intent instead of resetting the toggle off while the URL is not published yet.
            else -> RemotePrefs.tunnelEnabled(ctx)
        }
    }
    // Keep an "expired link" check fresh while the card stays visible.
    var nowSeconds by remember { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(state.expirySeconds) {
        if (state.expirySeconds > 0) {
            while (true) {
                nowSeconds = System.currentTimeMillis() / 1000
                delay(15_000)
            }
        }
    }

    // On Android 13+ fresh installs POST_NOTIFICATIONS is not granted until the user allows it;
    // without it the Remote Play foreground notification (Stop / Panic stop) would be hidden.
    // Request it while Settings is visible, then always start the host and warn if controls stay hidden.
    var notificationsAllowed by remember { mutableStateOf(notificationsEnabled(ctx)) }
    var startWithoutNotificationControls by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resumeTick, state.running) {
        notificationsAllowed = notificationsEnabled(ctx)
    }
    LaunchedEffect(notificationsAllowed) {
        if (notificationsAllowed) startWithoutNotificationControls = false
    }
    var pendingStart by rememberSaveable { mutableStateOf(false) }
    var pendingTunnel by rememberSaveable { mutableStateOf(false) }
    val startHost: (Boolean) -> Unit = { tunnel ->
        // Persist the tunnel intent before starting: RemoteHostService.startHost()
        // reads RemotePrefs.tunnelEnabled on its worker after binding the server, so
        // writing it after startService() races a fast start.
        try {
            RemoteHost.setTunnelEnabled(ctx, tunnel)
        } catch (_: Throwable) {
            // Host reports tunnel failures through state.tunnelStatus/error.
        }
        RemoteHost.startService(ctx)
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsAllowed = notificationsEnabled(ctx)
        if (pendingStart) {
            pendingStart = false
            startWithoutNotificationControls = !granted || !notificationsAllowed
            startHost(pendingTunnel)
        }
    }
    val controlsHidden = !notificationsAllowed || startWithoutNotificationControls

    Card("Remote Play") {
        Label(REMOTE_SUMMARY, 13.sp, C.dim, maxLines = 4)

        if (!state.running) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Start Remote Play", accent = true) {
                    val wantTunnel = tunnelWanted
                    notificationsAllowed = notificationsEnabled(ctx)
                    if (!notificationsPermissionGranted(ctx)) {
                        pendingTunnel = wantTunnel
                        pendingStart = true
                        startWithoutNotificationControls = false
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        startWithoutNotificationControls = !notificationsAllowed
                        startHost(wantTunnel)
                    }
                }
            }
            if (!notificationsAllowed) {
                Label(
                    "Notifications are off for Omadesk. If you start Remote Play, its notification with Stop and " +
                        "Panic stop controls will be hidden; use the host controls in this card or enable notifications.",
                    12.sp, C.accent, maxLines = 4,
                )
                Pill("Notification settings") { Sys.openNotificationSettings(ctx) }
            }
            TunnelToggle(tunnelWanted) { tunnelWanted = it }
            state.error?.takeIf { it.isNotBlank() }?.let {
                Label(it, 13.sp, C.danger, maxLines = 3, modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                })
            }
            if (state.status.isNotBlank()) {
                Label(state.status, 12.sp, C.dim, mono = true, maxLines = 3)
            }
            if (state.tunnelStatus.isNotBlank()) {
                Label(
                    "Internet link: ${state.tunnelStatus}", 12.sp, C.dim, mono = true, maxLines = 3,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        } else {
            val waiting = state.pending.size
            val controllers = state.clients.size
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.size(7.dp).background(C.ok))
                Spacer(Modifier.width(8.dp))
                val countLabel = if (controllers == 1) "1 player" else "$controllers players"
                val waitLabel = if (waiting > 0) " · $waiting waiting" else ""
                Label(
                    "Running · port ${state.port} · $countLabel$waitLabel",
                    13.sp, C.text, FontWeight.Medium, mono = true,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    maxLines = 2,
                )
            }
            state.error?.takeIf { it.isNotBlank() }?.let {
                Label(it, 13.sp, C.danger, maxLines = 3, modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                })
            }
            if (state.status.isNotBlank()) Label(state.status, 12.sp, C.dim, mono = true, maxLines = 3)
            if (controlsHidden) {
                Label(
                    "Notifications are off: the Remote Play notification with Stop and Panic stop controls " +
                        "is hidden. Use the host controls in this card, or enable notifications in app settings.",
                    12.sp, C.accent, maxLines = 4,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Pill("Notification settings") { Sys.openNotificationSettings(ctx) }
            }

            TunnelToggle(tunnelWanted) { on ->
                tunnelWanted = on
                try {
                    RemoteHost.setTunnelEnabled(ctx, on)
                } catch (_: Throwable) {
                    // Host reports tunnel failures through state.tunnelStatus/error.
                }
            }
            if (state.tunnelStatus.isNotBlank()) {
                Label(
                    "Internet link: ${state.tunnelStatus}", 12.sp, C.dim, mono = true, maxLines = 3,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            if (state.pending.isNotEmpty()) {
                SubSection("Waiting for approval")
                Label(
                    "Approve only if you expected this controller and their 4-character code matches. " +
                        "Unanswered requests are denied after 60 seconds.",
                    12.sp, C.dim, maxLines = 3,
                )
                state.pending.take(MAX_VISIBLE_ROWS).forEach { req ->
                    key(req.id) { PendingRequestRow(ctx, req) }
                }
                if (state.pending.size > MAX_VISIBLE_ROWS) {
                    Label("+${state.pending.size - MAX_VISIBLE_ROWS} more waiting", 12.sp, C.dim, mono = true, maxLines = 1)
                }
            }

            SubSection("Join link")
            val lan = state.lanUrl?.takeIf { it.isNotBlank() }
            val tunnel = state.tunnelUrl?.takeIf { it.isNotBlank() }
            if (lan != null) {
                Label(WIFI_WARNING, 12.sp, C.accent, FontWeight.Medium, maxLines = 4)
            }
            if (lan == null && tunnel == null) {
                Label(
                    "Connect the phone to Wi-Fi to create a same-Wi-Fi link, or turn on the Internet link above.",
                    13.sp, C.dim, maxLines = 3,
                )
            } else {
                val expired = state.expirySeconds > 0 && state.expirySeconds <= nowSeconds
                if (expired) {
                    Label(
                        "This join link has expired. Rotate link to create a fresh one; connected players stay.",
                        13.sp, C.danger, maxLines = 3,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill("Rotate link") { RemoteHost.rotateLink() }
                    }
                    Label(
                        "The expired link no longer opens the controller, so copy and share are hidden.",
                        12.sp, C.dim, maxLines = 2,
                    )
                } else {
                    var tab by remember { mutableStateOf(if (lan == null) 1 else 0) }
                    LaunchedEffect(lan, tunnel) {
                        if (tab == 1 && tunnel == null) tab = 0
                        if (tab == 0 && lan == null && tunnel != null) tab = 1
                    }
                    if (lan != null && tunnel != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Pill("Same Wi-Fi", accent = tab == 0) { tab = 0 }
                            Pill("Internet", accent = tab == 1) { tab = 1 }
                        }
                    }
                    val useTunnel = if (lan != null && tunnel != null) tab == 1 else lan == null
                    val url = if (useTunnel) tunnel else lan
                    if (url != null) {
                        JoinLinkBlock(
                            ctx = ctx,
                            url = url,
                            kind = if (useTunnel) "internet link" else "same Wi-Fi link",
                        )
                    }
                }
                if (lan == null) {
                    Label(
                        "Connect the phone to Wi-Fi to also create a same-Wi-Fi link.",
                        12.sp, C.dim, maxLines = 2,
                    )
                }
            }

            SubSection("Controllers")
            if (state.clients.isEmpty()) {
                Label("No controllers connected yet.", 12.sp, C.dim, mono = true, maxLines = 2)
            } else {
                state.clients.take(MAX_VISIBLE_ROWS).forEach { client ->
                    key(client.clientId) { ClientRow(client) }
                }
                if (state.clients.size > MAX_VISIBLE_ROWS) {
                    Label("+${state.clients.size - MAX_VISIBLE_ROWS} more connected", 12.sp, C.dim, mono = true, maxLines = 1)
                }
            }

            SubSection("Host controls")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("Panic stop", accent = true) { RemoteHost.panic() }
                Pill("Stop Remote Play") {
                    tunnelWanted = false
                    try {
                        RemoteHost.setTunnelEnabled(ctx, false)
                    } catch (_: Throwable) {
                    }
                    RemoteHost.stopService(ctx)
                }
            }
            Label(
                "Panic stop disconnects every controller immediately and releases all sticks, buttons and pointer input. " +
                    "Stop Remote Play turns the host off.",
                12.sp, C.dim, maxLines = 3,
            )
        }
    }
}

/**
 * Internet-link switch with accessibility semantics. The shared [Toggle] is pointer-only
 * (`mouseClick`, no click semantics or switch state) and takes no modifier, so wrap it in a
 * merged semantics node: screen readers get one Role.Switch with the title/detail text and an
 * activation action, while pointer handling stays inside [Toggle].
 */
@Composable
private fun TunnelToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Box(
        Modifier.semantics(mergeDescendants = true) {
            role = Role.Switch
            toggleableState = ToggleableState(on)
            onClick(label = if (on) "Turn off" else "Turn on") {
                onChange(!on)
                true
            }
        },
    ) {
        Toggle("Internet link (optional)", TUNNEL_DETAIL, on, onChange)
    }
}

@Composable
private fun JoinLinkBlock(ctx: Context, url: String, kind: String) {
    val qr = remember(url) { makeQr(url) }
    var copied by remember(url) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(220.dp).background(Color.White).border(1.dp, C.stroke).padding(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (qr != null) {
                    Image(
                        bitmap = qr,
                        contentDescription = "Join QR code for the $kind. Scan it with the camera to open the controller.",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Label("QR unavailable", 12.sp, Color.Black, mono = true, maxLines = 1)
                }
            }
        }
        Label(
            "Scan with the camera or send the $kind. Your friend opens it in a browser and keeps the screen awake.",
            12.sp, C.dim, maxLines = 3,
        )
        Box(
            Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(10.dp),
        ) {
            Label(url, 11.sp, C.text, mono = true, maxLines = 5)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill(if (copied) "Copied" else "Copy link", accent = copied) {
                val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard != null) {
                    try {
                        clipboard.setPrimaryClip(ClipData.newPlainText("Omadesk Remote Play link", url))
                        copied = true
                    } catch (_: Exception) {
                        Toast.makeText(ctx, "Could not copy the link", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(ctx, "Clipboard unavailable", Toast.LENGTH_SHORT).show()
                }
            }
            Pill("Share link") {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Omadesk Remote Play")
                    putExtra(Intent.EXTRA_TEXT, "Join my Omadesk Remote Play: $url")
                }
                val chooser = Intent.createChooser(send, "Share join link")
                if (ctx !is Activity) {
                    send.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    ctx.startActivity(chooser)
                } catch (_: Exception) {
                    Toast.makeText(ctx, "No app available to share the link", Toast.LENGTH_SHORT).show()
                }
            }
            Pill("Rotate link") { RemoteHost.rotateLink() }
        }
        Label(
            "Rotate link invalidates the old link; connected players stay. The private session ticket travels in the " +
                "link's #fragment — keep the link private, and every controller still needs your approval.",
            11.sp, C.dim, maxLines = 4,
        )
    }
}

@Composable
private fun PendingRequestRow(ctx: Context, req: RemotePendingRequest) {
    val isPointer = req.role.equals("pointer", ignoreCase = true)
    Column(
        Modifier.fillMaxWidth().background(C.code).border(1.dp, if (isPointer) C.danger else C.accent).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Label(req.name.ifBlank { "Player" }, 15.sp, C.text, FontWeight.Medium, mono = true, maxLines = 1)
                Label("${roleLabel(req.role)} · ${transportLabel(req.transport)}", 12.sp, C.dim, mono = true, maxLines = 2)
            }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.background(C.field).border(1.dp, C.stroke).padding(horizontal = 8.dp, vertical = 4.dp)) {
                Label("SAS ${req.sas.ifBlank { "----" }}", 14.sp, C.accent, FontWeight.Bold, mono = true, maxLines = 1)
            }
        }
        if (isPointer) {
            Label(POINTER_WARNING, 12.sp, C.danger, FontWeight.Medium, maxLines = 3)
        }
        Label("Approve only if you expected this controller and the code matches their screen.", 12.sp, C.dim, maxLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("Approve", accent = true) {
                val running = RemoteHost.state().running
                RemoteHost.approve(req.id)
                // RemoteHost.approve is void and silently no-ops when the host is gone, so only
                // claim that the request was sent, never that the controller is already approved.
                if (running) Toast.makeText(ctx, "Approve sent", Toast.LENGTH_SHORT).show()
            }
            Pill("Deny") {
                val running = RemoteHost.state().running
                RemoteHost.deny(req.id)
                if (running) Toast.makeText(ctx, "Deny sent", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
private fun ClientRow(client: RemoteClientInfo) {
    val name = client.name.ifBlank { "Player" }
    val shortName = if (name.length > 24) name.take(23) + "…" else name
    val tag = client.player?.let { "P$it" } ?: roleShort(client.role)
    val parts = buildList<String> {
        client.player?.let { add("P$it") }
        add(shortName)
        add(roleLabel(client.role))
        client.slot?.let { add("slot $it") }
        client.rttMs?.let { add("RTT $it ms") }
        add(transportShort(client.transport))
    }
    Row(
        Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(C.ok))
        Spacer(Modifier.width(8.dp))
        Label(
            parts.joinToString(" · "),
            12.sp, C.text, mono = true,
            modifier = Modifier.weight(1f), maxLines = 3,
        )
        Spacer(Modifier.width(8.dp))
        Pill("Kick $tag") { RemoteHost.kick(client.clientId) }
    }
}

private fun roleShort(role: String): String = when (role.lowercase()) {
    "gamepad" -> "gamepad"
    "view" -> "view"
    "pointer" -> "pointer"
    else -> role.ifBlank { "controller" }
}

private fun transportShort(transport: String): String = when (transport.lowercase()) {
    "lan" -> "Wi-Fi"
    "tunnel" -> "Internet"
    else -> transport.ifBlank { "Wi-Fi" }
}

/** RemoteTunnel worker statuses that mean it will not continue on its own (matches the service). */
private fun isTerminalTunnelStatus(status: String): Boolean {
    val s = status.trim()
    return s == "Stopped" || s.startsWith("Tunnel unavailable")
}

private fun roleLabel(role: String): String = when (role.lowercase()) {
    "gamepad" -> "Gamepad"
    "view" -> "View"
    "pointer" -> "Pointer (mouse control)"
    else -> role.ifBlank { "Controller" }
}

private fun transportLabel(transport: String): String = when (transport.lowercase()) {
    "lan" -> "same Wi-Fi (lan)"
    "tunnel" -> "internet (tunnel)"
    else -> transport.ifBlank { "lan" }
}

private fun makeQr(text: String, size: Int = 512): ImageBitmap? = try {
    val matrix = QRCodeWriter().encode(
        text,
        BarcodeFormat.QR_CODE,
        size,
        size,
        mapOf(EncodeHintType.MARGIN to 1),
    )
    val w = matrix.width
    val h = matrix.height
    val pixels = IntArray(w * h)
    val black = 0xFF000000.toInt()
    val white = 0xFFFFFFFF.toInt()
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
            pixels[row + x] = if (matrix.get(x, y)) black else white
        }
    }
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    bitmap.asImageBitmap()
} catch (_: Throwable) {
    null
}

private fun notificationsEnabled(ctx: Context): Boolean = try {
    ctx.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: false
} catch (_: Throwable) {
    false
}

private fun notificationsPermissionGranted(ctx: Context): Boolean = try {
    ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
} catch (_: Throwable) {
    false
}
