package dev.omadesk.config

import dev.omadesk.wm.*

import dev.omadesk.DeskService
import dev.omadesk.ui.C
import dev.omadesk.wm.BarEdge
import dev.omadesk.wm.Wallpaper

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64

/** Reads the running configuration into a [ConfigSnapshot] and puts an imported one back. */
object ConfigStore {
    /** Everything the export contains. [photo] adds the wallpaper picture, base64. */
    fun read(photo: Boolean = false): ConfigSnapshot = ConfigSnapshot(
        theme = Prefs.themeName,
        wallpaper = Prefs.wallpaper,
        wallpaperPhoto = if (photo && Wallpaper.photo.exists()) Base64.encodeToString(Wallpaper.photo.readBytes(), Base64.NO_WRAP) else null,
        liveWallpaper = Prefs.liveWallpaper,
        liveStyle = Prefs.liveStyle,
        weWallpaper = Prefs.weWallpaper,
        scale = Prefs.scale,
        dockMode = Prefs.dockMode,
        tiling = Prefs.tiling,
        gaps = Prefs.gaps,
        barBackground = Prefs.barBackground,
        barEdge = Prefs.barEdge.name,
        barOrder = Prefs.barOrder,
        wsCount = Prefs.wsCount,
        wsLayouts = (1..Prefs.wsCount).associateWith { Prefs.wsLayout(it) },
        wsRatios = (1..Prefs.wsCount).associateWith { Prefs.wsRatio(it) },
        pinned = Prefs.pinned,
        nightLight = Prefs.nightLight,
        notifications = Prefs.notifications,
        autoMouse = Prefs.autoMouse,
        autoTouchpad = Prefs.autoTouchpad,
        touchpadStartOrientation = Prefs.touchpadStartOrientation,
        touchpadLandscapeDeck = Prefs.touchpadLandscapeDeck,
        touchpadPortraitDeck = Prefs.touchpadPortraitDeck,
        touchpadSensitivity = Prefs.touchpadSensitivity,
        touchpadScrollSpeed = Prefs.touchpadScrollSpeed,
        touchpadAccel = Prefs.touchpadAccel,
        touchpadNaturalScroll = Prefs.touchpadNaturalScroll,
        touchpadInertia = Prefs.touchpadInertia,
        touchpadTapClick = Prefs.touchpadTapClick,
        touchpadThreeFingerDrag = Prefs.touchpadThreeFingerDrag,
        touchpadHaptics = Prefs.touchpadHaptics,
        touchpadDefaultOled = Prefs.touchpadDefaultOled,
        touchpadDimBrightness = Prefs.touchpadDimBrightness,
        touchpadIdleBlackout = Prefs.touchpadIdleBlackout,
        touchpadTouchGlow = Prefs.touchpadTouchGlow,
        touchpadKeepAwake = Prefs.touchpadKeepAwake,
        touchpadPinchZoom = Prefs.touchpadPinchZoom,
        touchpadEdgeSwipes = Prefs.touchpadEdgeSwipes,
        autoKeyboard = Prefs.autoKeyboard,
        termuxShell = Prefs.termuxShell,
        termuxAutoLaunch = Prefs.termuxAutoLaunch,
        panelOff = Prefs.panelOff,
        dockDnd = Prefs.dockDnd,
        fullScale = Prefs.fullScale,
        reduceMotion = Prefs.reduceMotion,
        iconMode = Prefs.iconMode,
        keyOverrides = Prefs.keyOverrides,
        rules = Prefs.rules,
        gamepadPreset = Prefs.gamepadPreset,
        gamepadDeadzone = Prefs.gamepadDeadzone,
        gamepadCurve = Prefs.gamepadCurve,
        gamepadFloatingStick = Prefs.gamepadFloatingStick,
        gamepadTriggerMode = Prefs.gamepadTriggerMode,
        gamepadSwapShoulders = Prefs.gamepadSwapShoulders,
        gamepadDpadBias = Prefs.gamepadDpadBias,
        gamepadL3Latch = Prefs.gamepadL3Latch,
        gamepadMiniPad = Prefs.gamepadMiniPad,
        gamepadMiniPadMode = Prefs.gamepadMiniPadMode,
        gamepadPadButton = Prefs.gamepadPadButton,
        gamepadAnalogTrackpad = Prefs.gamepadAnalogTrackpad,
        gamepadRumble = Prefs.gamepadRumble,
        gamepadGyroAim = Prefs.gamepadGyroAim,
        gamepadGyroSensitivity = Prefs.gamepadGyroSensitivity,
        gamepadGyroInvertY = Prefs.gamepadGyroInvertY,
        gamepadTiltSteer = Prefs.gamepadTiltSteer,
        gamepadTiltSensitivity = Prefs.gamepadTiltSensitivity,
        gamepadTiltDeadzone = Prefs.gamepadTiltDeadzone,
    )

    /** Decoded wallpaper payload from an imported snapshot; safe to build off the main thread. */
    class PreparedPhoto internal constructor(
        internal val bytes: ByteArray?,
        internal val clearExisting: Boolean,
    )

    /** Decode and validate the base64 wallpaper photo without touching disk or [Prefs]. */
    fun preparePhoto(encoded: String?): PreparedPhoto {
        if (encoded == null) return PreparedPhoto(null, clearExisting = true)
        return try {
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) PreparedPhoto(bytes, clearExisting = false)
            else PreparedPhoto(null, clearExisting = false)
        } catch (_: Exception) {
            PreparedPhoto(null, clearExisting = false)
        }
    }

    /**
     * Write an imported snapshot to [Prefs] and refresh the running desk: theme, wallpaper, dock, tiling,
     * interface size, gaps, bar background and night light all apply without a restart.
     * Pass a [PreparedPhoto] to keep image decoding off the main thread.
     */
    fun apply(ctx: Context, c: ConfigSnapshot, preparedPhoto: PreparedPhoto? = null) {
        Prefs.themeName = c.theme
        val photo = preparedPhoto ?: preparePhoto(c.wallpaperPhoto)
        var photoChanged = false
        if (photo.bytes != null) {
            try {
                Wallpaper.photo.writeBytes(photo.bytes)
                photoChanged = true
            } catch (_: Exception) {
            }
        } else if (photo.clearExisting && Wallpaper.photo.exists()) {
            try {
                Wallpaper.photo.delete()
                photoChanged = true
            } catch (_: Exception) {}
        }
        if (photoChanged) Prefs.wallpaperRevision = Prefs.wallpaperRevision + 1
        Prefs.wallpaper = c.wallpaper
        if (Prefs.wallpaper == -1 && !Wallpaper.photo.exists()) Prefs.wallpaper = 0
        Prefs.liveWallpaper = c.liveWallpaper
        Prefs.liveStyle = c.liveStyle
        Prefs.weWallpaper = c.weWallpaper
        Prefs.scale = c.scale
        Prefs.dockMode = c.dockMode
        Prefs.tiling = c.tiling
        Prefs.gaps = c.gaps
        Prefs.barBackground = c.barBackground
        Prefs.barEdge = BarEdge.entries.firstOrNull { it.name == c.barEdge } ?: BarEdge.TOP
        Prefs.barOrder = c.barOrder
        Prefs.wsCount = c.wsCount
        for ((ws, kind) in c.wsLayouts) Prefs.setWsLayout(ws, kind)
        for ((ws, ratio) in c.wsRatios) Prefs.setWsRatio(ws, ratio)
        Prefs.pinned = c.pinned
        Prefs.nightLight = c.nightLight
        Prefs.notifications = c.notifications
        Prefs.autoMouse = c.autoMouse
        Prefs.autoTouchpad = c.autoTouchpad
        Prefs.touchpadStartOrientation = c.touchpadStartOrientation
        Prefs.touchpadLandscapeDeck = c.touchpadLandscapeDeck
        Prefs.touchpadPortraitDeck = c.touchpadPortraitDeck
        Prefs.touchpadSensitivity = c.touchpadSensitivity
        Prefs.touchpadScrollSpeed = c.touchpadScrollSpeed
        Prefs.touchpadAccel = c.touchpadAccel
        Prefs.touchpadNaturalScroll = c.touchpadNaturalScroll
        Prefs.touchpadInertia = c.touchpadInertia
        Prefs.touchpadTapClick = c.touchpadTapClick
        Prefs.touchpadThreeFingerDrag = c.touchpadThreeFingerDrag
        Prefs.touchpadHaptics = c.touchpadHaptics
        Prefs.touchpadDefaultOled = c.touchpadDefaultOled
        Prefs.touchpadDimBrightness = c.touchpadDimBrightness
        Prefs.touchpadIdleBlackout = c.touchpadIdleBlackout
        Prefs.touchpadTouchGlow = c.touchpadTouchGlow
        Prefs.touchpadKeepAwake = c.touchpadKeepAwake
        Prefs.touchpadPinchZoom = c.touchpadPinchZoom
        Prefs.touchpadEdgeSwipes = c.touchpadEdgeSwipes
        Prefs.autoKeyboard = c.autoKeyboard
        Prefs.termuxShell = c.termuxShell
        Prefs.termuxAutoLaunch = c.termuxAutoLaunch
        Prefs.panelOff = c.panelOff
        Prefs.dockDnd = c.dockDnd
        Prefs.fullScale = c.fullScale
        Prefs.reduceMotion = c.reduceMotion
        Prefs.iconMode = c.iconMode
        Prefs.keyOverrides = c.keyOverrides
        Prefs.rules = c.rules
        Prefs.gamepadPreset = c.gamepadPreset
        Prefs.gamepadDeadzone = c.gamepadDeadzone
        Prefs.gamepadCurve = c.gamepadCurve
        Prefs.gamepadFloatingStick = c.gamepadFloatingStick
        Prefs.gamepadTriggerMode = c.gamepadTriggerMode
        Prefs.gamepadSwapShoulders = c.gamepadSwapShoulders
        Prefs.gamepadDpadBias = c.gamepadDpadBias
        Prefs.gamepadL3Latch = c.gamepadL3Latch
        Prefs.gamepadMiniPad = c.gamepadMiniPad
        Prefs.gamepadMiniPadMode = c.gamepadMiniPadMode
        Prefs.gamepadPadButton = c.gamepadPadButton
        Prefs.gamepadAnalogTrackpad = c.gamepadAnalogTrackpad
        Prefs.gamepadRumble = c.gamepadRumble
        Prefs.gamepadGyroAim = c.gamepadGyroAim
        Prefs.gamepadGyroSensitivity = c.gamepadGyroSensitivity
        Prefs.gamepadGyroInvertY = c.gamepadGyroInvertY
        Prefs.gamepadTiltSteer = c.gamepadTiltSteer
        Prefs.gamepadTiltSensitivity = c.gamepadTiltSensitivity
        Prefs.gamepadTiltDeadzone = c.gamepadTiltDeadzone
        C.applyTo(c.theme, ctx)
        AppIcon.sync(ctx)
        DeskService.instance?.desk?.applyConfig()
    }
}
