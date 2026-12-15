package dev.omadesk

import dev.omadesk.wm.*

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import dev.omadesk.wm.Wallpaper

class MainActivity : ComponentActivity() {
    private var showGuide by mutableStateOf(false)
    private var guideStartReady by mutableStateOf(false)
    private var showKeys by mutableStateOf(false)
    private var showPair by mutableStateOf(false)

    /** Bumped after an import or photo pick so Compose rows re-read [Prefs] and bitmaps. */
    private var configVersion by mutableStateOf(0)
    private var photoVersion by mutableStateOf(0)
    private var configStatus by mutableStateOf("")
    private var foreground by mutableStateOf(false)

    private val askPairingPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        // Start the service and open Wireless debugging either way; if notifications are denied, the UI points to notification settings.
        PairingService.start(this)
        Sys.openWirelessDebugging(this)
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { input -> Wallpaper.photo.outputStream().use { input.copyTo(it) } }
                Prefs.wallpaper = -1
                DeskService.instance?.desk?.decor?.reloadWallpaper()
                photoVersion++
            } catch (_: Exception) {
            }
        }
    }

    private val exportConfig = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        configStatus = try {
            val text = Config.encode(ConfigStore.read(photo = true))
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                ?: throw IllegalStateException("the file could not be opened")
            "Exported."
        } catch (e: Exception) {
            "Export failed: ${e.message}"
        }
    }

    private val importConfig = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        configStatus = try {
            val text = contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
                ?: throw IllegalStateException("the file could not be opened")
            ConfigStore.apply(this, Config.decode(text, ConfigStore.read()))
            applySystemBars()
            configVersion++
            "Imported."
        } catch (e: Exception) {
            "Import failed: ${e.message}"
        }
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
        Prefs.init(this)
        C.apply(this)
        AppIcon.sync(this)
        window.decorView.postDelayed({ Sys.ensureServiceBound(this) }, 2500)
        val forceGuide = intent.getBooleanExtra("guide", false)
        guideStartReady = intent.getBooleanExtra("guide_ready", false)
        // Someone who already has everything working does not need the guide.
        if (!forceGuide && !Prefs.onboarded && Sys.canWrite(this) && Sys.flagsOn(this) && Sys.serviceOn(this) && ShellClient.connected) {
            Prefs.onboarded = true
        }
        // Installs from before pairing was recorded: find out quietly whether we are already paired.
        if (!Prefs.paired) Adb.probe(this)
        showGuide = !Prefs.onboarded || forceGuide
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
                    )
                }
            }
        }
        applySystemBars()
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
