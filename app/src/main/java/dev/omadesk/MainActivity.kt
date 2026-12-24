package dev.omadesk

import dev.omadesk.wm.*

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import dev.omadesk.adb.Adb
import dev.omadesk.adb.localNetworkPermission
import dev.omadesk.config.AppIcon
import dev.omadesk.config.Config
import dev.omadesk.config.ConfigStore
import dev.omadesk.config.Prefs
import dev.omadesk.config.Sys
import dev.omadesk.settings.KeymapScreen
import dev.omadesk.settings.SettingsScreen
import dev.omadesk.settings.SetupGuide
import dev.omadesk.shell.ShellClient
import dev.omadesk.ui.C
import dev.omadesk.ui.DeskTheme
import dev.omadesk.we.WeStore
import dev.omadesk.we.WeType
import dev.omadesk.we.WeWallpaper
import dev.omadesk.wm.Wallpaper

class MainActivity : ComponentActivity() {
    private companion object {
        const val MAX_CONFIG_BYTES = 20 * 1024 * 1024
    }

    private var showGuide by mutableStateOf(false)
    private var guideStartReady by mutableStateOf(false)
    private var showKeys by mutableStateOf(false)
    private var showPair by mutableStateOf(false)

    /** Bumped after an import or photo pick so Compose rows re-read [Prefs] and bitmaps. */
    private var configVersion by mutableStateOf(0)
    private var photoVersion by mutableStateOf(0)
    private var configStatus by mutableStateOf("")
    private var weStatus by mutableStateOf("")
    private var weBusy by mutableStateOf(false)
    private val weFavoriteSeq = mutableMapOf<String, Int>()
    private var foreground by mutableStateOf(false)

    private val askPairingPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val local = localNetworkPermission()
        if (local != null && result[local] == false && checkSelfPermission(local) != PackageManager.PERMISSION_GRANTED) {
            android.widget.Toast.makeText(this, "Local network permission is required to find the pairing service.", android.widget.Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        // Start the service and open Wireless debugging either way; if notifications are denied, the UI points to notification settings.
        PairingService.start(this)
        Sys.openWirelessDebugging(this)
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val photo = Wallpaper.photo
        Thread {
            val ok = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (out.size() + n > 64 * 1024 * 1024) return@use false
                        out.write(buf, 0, n)
                    }
                    val raw = out.toByteArray()
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@use false
                    var sample = 1
                    while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return@use false
                    val dir = photo.parentFile ?: return@use false
                    dir.mkdirs()
                    val tmp = java.io.File(dir, "wallpaper_tmp.jpg")
                    val wrote = try {
                        java.io.FileOutputStream(tmp).use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
                    } finally {
                        bmp.recycle()
                    }
                    if (!wrote) { tmp.delete(); return@use false }
                    if (photo.exists()) photo.delete()
                    if (!tmp.renameTo(photo)) {
                        tmp.copyTo(photo, overwrite = true)
                        tmp.delete()
                    }
                    true
                } ?: false
            } catch (_: Throwable) {
                false
            }
            runOnUiThread {
                if (ok) {
                    Prefs.wallpaperRevision = Prefs.wallpaperRevision + 1
                    Prefs.weWallpaper = ""
                    Prefs.wallpaper = -1
                    DeskService.instance?.desk?.decor?.reloadWallpaper()
                    photoVersion++
                }
            }
        }.start()
    }

    private val exportConfig = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        configStatus = "Exporting…"
        Thread {
            val result = try {
                val bytes = Config.encode(ConfigStore.read(photo = true)).toByteArray()
                if (bytes.size > MAX_CONFIG_BYTES) throw IllegalArgumentException("configuration is larger than 20 MB")
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("the file could not be opened")
                "Exported."
            } catch (e: Throwable) {
                "Export failed: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { configStatus = result }
        }.start()
    }

    private val importConfig = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        configStatus = "Importing…"
        val resolver = applicationContext.contentResolver
        Thread {
            val result = try {
                val text = resolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (out.size() + n > MAX_CONFIG_BYTES) {
                            throw IllegalArgumentException("the configuration file is larger than 20 MB")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toString(Charsets.UTF_8.name())
                } ?: throw IllegalStateException("the file could not be opened")
                val config = Config.decode(text, ConfigStore.read())
                val photo = ConfigStore.preparePhoto(config.wallpaperPhoto)
                config to photo
            } catch (e: Throwable) {
                e
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result is Throwable) {
                    configStatus = "Import failed: ${result.message ?: result.javaClass.simpleName}"
                } else {
                    val pair = result as Pair<dev.omadesk.config.ConfigSnapshot, ConfigStore.PreparedPhoto>
                    ConfigStore.apply(this, pair.first, pair.second)
                    applySystemBars()
                    configVersion++
                    configStatus = "Imported."
                }
            }
        }.start()
    }

    private val importWeFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        runWeOperation(
            busyText = "Importing wallpaper…",
            errorPrefix = "Import failed",
            work = { app -> WeStore.importDocument(app, uri) },
            onSuccess = { _, value -> selectImportedWe(value as WeWallpaper) },
        )
    }

    private val importWeFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        runWeOperation(
            busyText = "Importing Wallpaper Engine folder…",
            errorPrefix = "Import failed",
            work = { app -> WeStore.importTree(app, uri) },
            onSuccess = { _, value -> selectImportedWe(value as WeWallpaper) },
        )
    }

    private fun selectImportedWe(item: WeWallpaper): String {
        Prefs.weWallpaper = item.id
        Prefs.liveWallpaper = true
        Prefs.weRevision = Prefs.weRevision + 1
        DeskService.instance?.desk?.decor?.reloadWallpaper()
        return "Imported ${item.title}"
    }

    private fun removeWe(id: String) {
        runWeOperation(
            busyText = "Removing wallpaper…",
            errorPrefix = "Remove failed",
            work = { app -> WeStore.remove(app, id) },
            onSuccess = { _, _ ->
                if (Prefs.weWallpaper == id) Prefs.weWallpaper = ""
                DeskService.instance?.desk?.decor?.reloadWallpaper()
                "Removed from the wallpaper library."
            },
        )
    }

    private fun toggleWeFavorite(item: WeWallpaper) {
        val app = applicationContext
        val seq = (weFavoriteSeq[item.id] ?: 0) + 1
        weFavoriteSeq[item.id] = seq
        Thread {
            val next = try {
                WeStore.toggleFavorite(app, item.id)
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (weFavoriteSeq[item.id] != seq) return@runOnUiThread
                weFavoriteSeq.remove(item.id)
                if (next != null) {
                    weStatus = if (next) "Added ${item.title} to favourites." else "Removed ${item.title} from favourites."
                    configVersion++
                } else {
                    weStatus = "Could not update favourite."
                }
            }
        }.start()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            dev.omadesk.wallpaper.WePreviewBitmap.evictAll()
        }
    }

    private fun cleanupWeLegacy() {
        runWeOperation(
            busyText = "Removing older scene/web wallpapers…",
            errorPrefix = "Cleanup failed",
            work = { app ->
                val legacy = WeStore.library(app).filter { it.type == WeType.UNSUPPORTED }
                legacy.forEach { WeStore.remove(app, it.id) }
                legacy.size
            },
            onSuccess = { _, value ->
                val count = value as? Int ?: 0
                DeskService.instance?.desk?.decor?.reloadWallpaper()
                if (count == 0) "No older wallpapers to remove."
                else "Removed $count older scene/web wallpaper${if (count == 1) "" else "s"}."
            },
        )
    }

    /** Runs a blocking [WeStore] call off the main thread, then applies its result on the UI thread. */
    private fun runWeOperation(
        busyText: String,
        errorPrefix: String,
        work: (android.content.Context) -> Any?,
        onSuccess: (android.content.Context, Any?) -> String,
    ) {
        if (weBusy || isFinishing || isDestroyed) return
        weBusy = true
        weStatus = busyText
        val app = applicationContext
        Thread {
            val outcome: Any? = try {
                work(app)
            } catch (e: Throwable) {
                e
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                weBusy = false
                if (outcome is Throwable) {
                    val detail = outcome.message?.takeIf { it.isNotBlank() } ?: outcome.javaClass.simpleName
                    weStatus = "$errorPrefix: $detail"
                } else {
                    val status = try {
                        onSuccess(app, outcome)
                    } catch (e: Throwable) {
                        "$errorPrefix: ${e.message ?: e.javaClass.simpleName}"
                    }
                    weStatus = status
                    configVersion++
                    android.widget.Toast.makeText(this, status, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** Start pairing: pops up a heads-up notification where the 6-digit code is typed directly over the system pairing dialog. */
    private fun startPairing() {
        val needed = listOfNotNull(
            Manifest.permission.POST_NOTIFICATIONS,
            localNetworkPermission(),
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) {
            PairingService.start(this)
            Sys.openWirelessDebugging(this)
        } else {
            askPairingPermissions.launch(needed.toTypedArray())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        val lp = window.attributes
        if (lp.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            window.attributes = lp
        }
        Prefs.init(this)
        C.apply(this)
        AppIcon.sync(this)
        window.decorView.postDelayed({ Sys.ensureServiceBound(this) }, 2500)
        val forceGuide = intent.getBooleanExtra("guide", false)
        if (savedInstanceState != null) {
            showGuide = savedInstanceState.getBoolean("showGuide", false)
            guideStartReady = savedInstanceState.getBoolean("guideStartReady", false)
            showKeys = savedInstanceState.getBoolean("showKeys", false)
            showPair = savedInstanceState.getBoolean("showPair", false)
        } else {
            guideStartReady = intent.getBooleanExtra("guide_ready", false)
            // Someone who already has everything working does not need the guide.
            if (!forceGuide && !Prefs.onboarded && Sys.canWrite(this) && Sys.flagsOn(this) && Sys.serviceOn(this) && ShellClient.connected) {
                Prefs.onboarded = true
            }
            // Installs from before pairing was recorded: find out quietly whether we are already paired.
            if (!Prefs.paired) Adb.probe(this)
            showGuide = !Prefs.onboarded || forceGuide
        }
        setContent {
            DeskTheme {
                LaunchedEffect(C.dark) { applySystemBars() }
                val watchPairing = foreground && !ShellClient.connected && (!Prefs.paired || showGuide || showPair)
                DisposableEffect(watchPairing) {
                    if (watchPairing) Adb.watchPairingPort(this@MainActivity)
                    onDispose { if (watchPairing) Adb.stopWatching(this@MainActivity) }
                }
                when {
                    showGuide -> SetupGuide(
                        foreground = foreground,
                        startReady = guideStartReady,
                        onStartPairing = ::startPairing,
                        onClose = {
                            guideStartReady = false
                            showGuide = false
                        },
                    )
                    showKeys -> KeymapScreen(onClose = { showKeys = false })
                    else -> SettingsScreen(
                        foreground = foreground,
                        configVersion = configVersion,
                        configStatus = configStatus,
                        photoVersion = photoVersion,
                        showPair = showPair,
                        onTogglePair = { showPair = !showPair },
                        onStartPairing = ::startPairing,
                        onPickWallpaper = { pickPhoto.launch("image/*") },
                        onExportConfig = { exportConfig.launch("omadesk-config.json") },
                        onImportConfig = { importConfig.launch(arrayOf("application/json", "text/plain")) },
                        onApplySystemBars = ::applySystemBars,
                        onOpenGuide = {
                            guideStartReady = false
                            showGuide = true
                        },
                        onOpenKeymap = { showKeys = true },
                        weStatus = weStatus,
                        weBusy = weBusy,
                        onImportWeFile = { if (!weBusy) importWeFile.launch(arrayOf("*/*")) },
                        onImportWeFolder = { if (!weBusy) importWeFolder.launch(null) },
                        onRemoveWe = { id -> if (!weBusy) removeWe(id) },
                        onFavoriteWe = ::toggleWeFavorite,
                        onCleanupWeLegacy = ::cleanupWeLegacy,
                    )
                }
            }
        }
        applySystemBars()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("showGuide", showGuide)
        outState.putBoolean("guideStartReady", guideStartReady)
        outState.putBoolean("showKeys", showKeys)
        outState.putBoolean("showPair", showPair)
    }

    /** Status and navigation bar icons must contrast with the app background. */
    private fun applySystemBars() {
        val light = !C.dark
        window.insetsController?.setSystemBarsAppearance(
            (if (light) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0) or
                (if (light) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0),
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("guide", false)) {
            guideStartReady = intent.getBooleanExtra("guide_ready", false)
            showGuide = true
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.hideDevOptions && Sys.canWrite(this)) {
            Sys.applyHideDevOptions(this, enable = true, syncBoot = false)
        }
    }

    override fun onStop() {
        foreground = false
        super.onStop()
    }
}
