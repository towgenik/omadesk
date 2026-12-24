package dev.omadesk.settings

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dev.omadesk.steam.SteamSync
import dev.omadesk.steam.SteamUiState
import dev.omadesk.steam.SteamUiState.Phase
import dev.omadesk.steam.SteamWorkshopItem
import dev.omadesk.ui.C
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Keeps one [SteamSync] alive across Compose recompositions and Activity configuration changes
 * (for example rotation), so an in-flight QR sign-in or download is not cancelled. Closed when
 * the owning Activity is actually finishing or when logout/clear is requested.
 */
private object SteamSyncHolder {
    private val lock = Any()
    private var sync: SteamSync? = null

    fun get(context: android.content.Context): SteamSync = synchronized(lock) {
        sync ?: SteamSync(context.applicationContext ?: context).also { sync = it }
    }

    fun close() {
        val old = synchronized(lock) {
            val s = sync
            sync = null
            s
        }
        try {
            old?.close()
        } catch (_: Throwable) {
        }
    }
}

private const val MAX_VISIBLE_STEAM_ITEMS = 30
private const val STEAM_APP_ID = 431960

/**
 * Optional Steam Workshop sync inside the Wallpaper Engine area: Steam sign-in by QR or account
 * name/password (+ Steam Guard), the user's own Wallpaper Engine Workshop subscriptions, and
 * download/import into the local library. Passwords and guard codes are used only for the
 * in-memory Steam authentication call and are never stored. Nothing network-related starts on
 * composition; the buttons here drive it.
 */
@Composable
fun SteamSyncSection() {
    val ctx = LocalContext.current
    var state by remember { mutableStateOf<SteamUiState?>(null) }
    val sync = remember { SteamSyncHolder.get(ctx.applicationContext) }
    DisposableEffect(sync) {
        sync.listener = { state = it }
        state = sync.currentState()
        onDispose {
            sync.listener = null
            // Rotation/recomposition keeps the session; only a finishing Activity closes it.
            val activity = ctx as? Activity
            if (activity?.isFinishing == true) SteamSyncHolder.close()
        }
    }
    val st = state
    val loginPhase = st == null || st.phase == Phase.SIGNED_OUT || st.phase == Phase.ERROR
    val savedOnDisk = remember(sync, loginPhase) {
        if (loginPhase) runCatching { sync.hasSavedLogin() }.getOrDefault(false) else false
    }
    val hasSaved = st?.savedLogin == true || savedOnDisk

    SubSection("Steam Workshop (optional)")
    Label(
        "Sign in with your own Steam account to list wallpapers you already subscribe to in Wallpaper Engine " +
            "on Steam, then download them into this device's library. Sign in with your account name and " +
            "password (Steam Guard may ask for a code or confirmation in Steam Mobile) or with a QR code. Your " +
            "password and guard codes are used only for this sign-in and are never stored. Requires owning " +
            "Wallpaper Engine (Steam app $STEAM_APP_ID). While signing in or downloading, a Steam sync " +
            "notification keeps the connection alive if you switch apps; tap its Cancel action to stop.",
        12.sp, C.dim, maxLines = 9,
    )
    Label(
        "Only video wallpapers are supported. Workshop scenes and web wallpapers are skipped after download " +
            "(nothing is imported). Subscriptions are managed in Steam; Omadesk does not upload or share them.",
        12.sp, C.dim, maxLines = 3,
    )
    Column(
        Modifier.fillMaxWidth().background(C.field).border(1.dp, C.stroke).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (st != null) SteamSyncContent(st, sync, hasSaved)
    }
}

@Composable
private fun SteamSyncContent(state: SteamUiState, sync: SteamSync, hasSaved: Boolean) {
    val phase = state.phase
    val authenticated = phase == Phase.READY || phase == Phase.DOWNLOADING ||
        (phase == Phase.ERROR && state.accountName != null)
    when {
        phase == Phase.QR -> SteamQrBlock(
            qrUrl = state.qrUrl,
            status = state.status,
            onCancel = { sync.cancelLogin() },
        )
        phase == Phase.CONNECTING || phase == Phase.SIGNING_IN -> {
            val fallback = if (phase == Phase.SIGNING_IN) "Signing in to Steam" else "Connecting to Steam"
            SteamDotsLine(state.status.ifBlank { fallback })
            Pill("Cancel") { sync.cancelLogin() }
        }
        phase == Phase.AWAIT_GUARD -> SteamGuardBlock(state, sync)
        authenticated -> SteamAuthenticated(state, sync, hasSaved)
        else -> {
            SteamStatusLabel(state, errorFallback = "Steam sign-in failed. Try again.")
            SteamLoginOptions(sync, hasSaved)
        }
    }
}

@Composable
private fun SteamQrBlock(qrUrl: String?, status: String, onCancel: () -> Unit) {
    Label("Scan with Steam Mobile", 13.sp, C.text, FontWeight.Medium, maxLines = 1)
    if (qrUrl.isNullOrBlank()) {
        Label("Waiting for Steam to generate a QR code…", 13.sp, C.dim, maxLines = 2)
    } else {
        val qr = remember(qrUrl) { runCatching { encodeSteamQr(qrUrl) }.getOrNull() }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(220.dp).background(Color.White).padding(10.dp)
                    .semantics { contentDescription = "Steam sign-in QR code" },
                contentAlignment = Alignment.Center,
            ) {
                if (qr != null) {
                    Image(
                        qr, contentDescription = null,
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                    )
                } else {
                    Label("Could not draw QR code", 12.sp, Color.Black, maxLines = 2)
                }
            }
        }
        Label("Steam Mobile → confirm sign-in", 13.sp, C.text, maxLines = 2)
        Box(Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(8.dp)) {
            Label(qrUrl, 12.sp, C.dim, mono = true, maxLines = 4)
        }
    }
    if (status.isNotBlank()) Label(status, 13.sp, C.dim, maxLines = 3)
    Pill("Cancel") { onCancel() }
}

@Composable
private fun SteamDotsLine(text: String) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(420)
            tick = (tick + 1) % 3
        }
    }
    val base = text.trimEnd('.', '…', ' ')
    Label(if (base.isEmpty()) ".".repeat(1 + tick) else "$base${".".repeat(1 + tick)}", 13.sp, C.accent, maxLines = 3)
}

@Composable
private fun SteamAuthenticated(state: SteamUiState, sync: SteamSync, hasSaved: Boolean) {
    val phase = state.phase
    val downloading = phase == Phase.DOWNLOADING
    val owns = state.ownsWallpaperEngine
    val name = state.accountName?.takeIf { it.isNotBlank() } ?: "Steam"
    Label("Signed in as $name", 13.sp, C.text, FontWeight.Medium, mono = true, maxLines = 2)
    SteamStatusLabel(state, errorFallback = if (owns) "Steam request failed. Try again." else null)
    if (!owns) {
        Label(
            "This Steam account does not own Wallpaper Engine (app $STEAM_APP_ID).",
            13.sp, C.accent, maxLines = 3,
        )
        if (phase == Phase.ERROR) SteamErrorRetryButtons(sync, hasSaved)
        ActionPill("Logout", enabled = !downloading) { sync.logout() }
    } else {
        if (phase == Phase.ERROR) {
            SteamErrorRetryButtons(sync, hasSaved)
            ActionPill("Logout", enabled = true) { sync.logout() }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (phase == Phase.READY) Pill("Refresh list") { sync.refreshSubscriptions() }
                ActionPill("Logout", enabled = !downloading) { sync.logout() }
            }
        }
        if (state.items.isEmpty()) {
            Label(
                "No Wallpaper Engine Workshop subscriptions found. Subscribe to items in Steam first, then refresh.",
                12.sp, C.dim, maxLines = 4,
            )
        } else {
            val shown = state.items.take(MAX_VISIBLE_STEAM_ITEMS)
            if (state.items.size > MAX_VISIBLE_STEAM_ITEMS) {
                Label("Showing ${shown.size} of ${state.items.size} subscriptions.", 12.sp, C.dim, maxLines = 2)
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shown.forEach { item ->
                    SteamItemCard(
                        item = item,
                        state = state,
                        onDownload = { sync.downloadAndImport(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SteamItemCard(item: SteamWorkshopItem, state: SteamUiState, onDownload: () -> Unit) {
    val ready = state.phase == Phase.READY
    val thisDownloading = state.downloadingId == item.id
    val progress = (state.downloadProgress ?: 0).coerceIn(0, 100)
    Column(
        Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Label(
            item.title.ifBlank { "Untitled Workshop item" },
            13.sp, C.text, FontWeight.Medium, mono = true, maxLines = 2,
        )
        Label("ID ${item.id} · ${formatSteamSize(item.sizeBytes)}", 12.sp, C.dim, mono = true, maxLines = 1)
        when {
            item.isCollection -> Box(
                Modifier.background(C.field).border(1.dp, C.stroke)
                    .semantics { disabled() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Label("Collection — not downloadable", 12.sp, C.dim, mono = true, maxLines = 2)
            }
            thisDownloading -> {
                if (state.phase == Phase.DOWNLOADING) {
                    Box(Modifier.fillMaxWidth().height(3.dp).background(C.bg)) {
                        Box(Modifier.fillMaxWidth(progress / 100f).height(3.dp).background(C.accent))
                    }
                }
                ActionPill("Downloading… $progress%", enabled = false, accent = true) {}
            }
            else -> ActionPill("Download & import", enabled = ready && !thisDownloading, onClick = onDownload)
        }
    }
}

@Composable
private fun SteamStatusLabel(state: SteamUiState, errorFallback: String?) {
    val phase = state.phase
    val text = when {
        state.status.isNotBlank() -> state.status
        phase == Phase.DOWNLOADING -> "Downloading… ${(state.downloadProgress ?: 0).coerceIn(0, 100)}%"
        phase == Phase.ERROR && errorFallback != null -> errorFallback
        else -> ""
    }
    if (text.isNotBlank()) {
        val color = when (phase) {
            Phase.READY, Phase.DOWNLOADING, Phase.ERROR, Phase.AWAIT_GUARD -> C.accent
            else -> C.dim
        }
        Label(text, 13.sp, color, maxLines = 4)
    }
}

@Composable
private fun SteamGuardBlock(state: SteamUiState, sync: SteamSync) {
    val guard = state.guard
    Label(
        when (guard?.type) {
            SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION -> "Confirm in Steam Mobile"
            SteamUiState.SteamGuard.Type.EMAIL_CODE -> "Steam Guard email code"
            SteamUiState.SteamGuard.Type.DEVICE_CODE -> "Steam Guard code"
            null -> "Steam Guard"
        },
        13.sp, C.text, FontWeight.Medium, maxLines = 2,
    )
    if (state.status.isNotBlank()) Label(state.status, 13.sp, C.dim, maxLines = 3)
    if (guard != null && guard.type != SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION) {
        var code by remember(guard) { mutableStateOf("") }
        SteamTextField(
            value = code,
            hint = if (guard.type == SteamUiState.SteamGuard.Type.EMAIL_CODE) "Email code" else "Steam Guard code",
            secret = false,
        ) { code = it.filterNot { ch -> ch.isWhitespace() }.take(32) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill("Submit code", enabled = code.isNotBlank(), accent = true) {
                if (code.isNotBlank()) {
                    val chars = code.toCharArray()
                    code = ""
                    sync.submitGuardCode(chars)
                }
            }
            Pill("Cancel") { sync.cancelLogin() }
        }
    } else {
        Label(
            "Switch to the Steam app and approve this sign-in. Omadesk keeps waiting for confirmation " +
                "while the Steam sync notification stays on.",
            13.sp, C.dim, maxLines = 4,
        )
        Pill("Cancel") { sync.cancelLogin() }
    }
}

@Composable
private fun SteamLoginOptions(sync: SteamSync, hasSaved: Boolean) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    DisposableEffect(Unit) {
        onDispose {
            username = ""
            password = ""
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label("Sign in with account name and password", 13.sp, C.text, FontWeight.Medium, maxLines = 2)
        SteamTextField(value = username, hint = "Steam account name", secret = false) {
            username = it.filterNot { ch -> ch.isISOControl() }.take(64)
        }
        SteamTextField(value = password, hint = "Password", secret = true) {
            password = it.filterNot { ch -> ch.isISOControl() }.take(128)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill("Sign in", enabled = username.isNotBlank() && password.isNotEmpty(), accent = true) {
                if (username.isNotBlank() && password.isNotEmpty()) {
                    val chars = password.toCharArray()
                    password = ""
                    sync.beginCredentialLogin(username, chars)
                }
            }
            Pill("Sign in with QR instead") {
                password = ""
                sync.beginQrLogin()
            }
        }
        Label(
            "Your password is sent only to Steam for this sign-in and is never stored on this device. " +
                "Steam Guard may ask for a code or a confirmation in Steam Mobile.",
            12.sp, C.dim, maxLines = 3,
        )
        if (hasSaved) Pill("Use saved sign-in") { sync.restoreSavedSession() }
    }
}

@Composable
private fun SteamTextField(value: String, hint: String, secret: Boolean, onChange: (String) -> Unit) {
    Box(Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(10.dp)) {
        if (value.isEmpty()) {
            Label(hint, 13.sp, C.dim, mono = true, modifier = Modifier.clearAndSetSemantics {})
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
            singleLine = true,
            textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
            cursorBrush = SolidColor(C.accent),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
            ),
        )
    }
}

@Composable
private fun SteamErrorRetryButtons(sync: SteamSync, hasSaved: Boolean) {
    SteamLoginOptions(sync, hasSaved)
}

@Composable
private fun ActionPill(text: String, enabled: Boolean, accent: Boolean = false, onClick: () -> Unit) {
    if (enabled) {
        Pill(text, accent = accent, onClick = onClick)
    } else {
        Box(
            Modifier.background(C.field)
                .border(1.dp, if (accent) C.accent else C.stroke)
                .semantics { disabled() }
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Label(text, 12.sp, if (accent) C.accent else C.dim, FontWeight.Medium, mono = true, maxLines = 1)
        }
    }
}

private fun encodeSteamQr(url: String): ImageBitmap {
    val size = 512
    val matrix = QRCodeWriter().encode(
        url, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1),
    )
    val w = matrix.width
    val h = matrix.height
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
            pixels[row + x] = if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    return bmp.asImageBitmap()
}

private fun formatSteamSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    if (bytes < 1024L * 1024L) return "${(bytes + 1023L) / 1024L} KB"
    return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
