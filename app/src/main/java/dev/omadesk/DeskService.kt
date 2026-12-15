package dev.omadesk

import dev.omadesk.wm.*

import dev.omadesk.adb.Adb
import dev.omadesk.adb.AdbTransport
import dev.omadesk.adb.ShizukuBridge
import dev.omadesk.config.AppIcon
import dev.omadesk.config.Apps
import dev.omadesk.config.Keymap
import dev.omadesk.config.Prefs
import dev.omadesk.ui.C
import dev.omadesk.wm.Desk

import android.accessibilityservice.AccessibilityService
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import dev.omadesk.shell.ShellClient

class DeskService : AccessibilityService(), DisplayManager.DisplayListener {
    companion object {
        @Volatile var instance: DeskService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dm: DisplayManager
    var desk: Desk? = null
        private set
    /** On Android 17 the desk runs on a desktop display that this bridge shows on the monitor. */
    private var bridge: Bridge? = null

    private val packages = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            Apps.load(this@DeskService, changed = i.data?.schemeSpecificPart) { handler.post { desk?.refresh() } }
        }
    }

    private val onHelper: () -> Unit = {
        if (Adb.transport == AdbTransport.NONE) Adb.markExternalHelper()
        bridge?.onHelperConnected()
        desk?.onHelperConnected()
    }
    private val onShizukuReady: () -> Unit = {
        if ((desk != null || bridge != null) && !ShellClient.connected) {
            Adb.resetBackoff()
            Adb.start(this@DeskService, quiet = true)
        }
    }
    private val burstRunnables = longArrayOf(35, 90, 180).map { Runnable { desk?.refresh() } }
    private val refresh = Runnable { desk?.refresh() }
    private val tick = object : Runnable {
        override fun run() {
            desk?.refresh()
            // No helper yet (fresh boot, or it was killed): start it through Wireless debugging, quietly.
            val connected = ShellClient.connected
            if ((desk != null || bridge != null) && !connected) Adb.start(this@DeskService, quiet = true)
            handler.postDelayed(this, if (connected) 10_000L else 2500L)
        }
    }

    override fun onServiceConnected() {
        instance = this
        Prefs.init(this)
        AppIcon.sync(this)
        Apps.load(this)
        dm = getSystemService(DisplayManager::class.java)
        dm.registerDisplayListener(this, handler)
        // Keep the start menu's app list current as apps are installed, updated and removed.
        registerReceiver(packages, android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_PACKAGE_ADDED)
            addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
            addAction(android.content.Intent.ACTION_PACKAGE_CHANGED)
            addAction(android.content.Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        ShellClient.onConnected.add(onHelper)
        ShizukuBridge.onReady.add(onShizukuReady)
        syncDisplays()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The theme may follow the system's light/dark mode: re-read it and repaint what is cached.
        C.apply(this)
        AppIcon.sync(this, newConfig)
        desk?.decor?.reloadWallpaper()
    }

    override fun onDestroy() {
        instance = null
        ShellClient.onConnected.remove(onHelper)
        ShizukuBridge.onReady.remove(onShizukuReady)
        handler.removeCallbacksAndMessages(null)
        try { dm.unregisterDisplayListener(this) } catch (_: Exception) {}
        try { unregisterReceiver(packages) } catch (_: Exception) {}
        desk?.stop()
        desk = null
        bridge?.stop()
        bridge = null
        super.onDestroy()
    }

    private fun isDesktopDisplay(d: Display) =
        d.displayId != Display.DEFAULT_DISPLAY && d.flags and Display.FLAG_PRESENTATION != 0 && d.flags and Display.FLAG_PRIVATE == 0

    /**
     * Android 17 keeps external monitors in mirroring mode, where apps may not open. There the desk runs on a
     * desktop display of Omadesk's own, shown on the monitor by a [Bridge].
     */
    private fun needsBridge() = android.os.Build.VERSION.SDK_INT >= 37

    fun syncDisplays() {
        val monitor = dm.displays.firstOrNull(::isDesktopDisplay)
        if (bridge != null && bridge?.monitor?.displayId != monitor?.displayId) {
            bridge?.stop()
            bridge = null
        }
        var target = monitor
        if (monitor != null && needsBridge()) {
            val b = bridge ?: Bridge(this, monitor) { handler.post { syncDisplays() } }.also { bridge = it; it.start() }
            target = b.displayId.takeIf { it > 0 }?.let { dm.getDisplay(it) }
            if (b.displayId > 0 && target == null) b.displayLost()
        }
        handler.removeCallbacks(tick)
        if (monitor != null) handler.postDelayed(tick, if (ShellClient.connected) 10_000L else 2500L)
        val current = desk
        if (current?.id == target?.displayId) {
            // A display was added or removed: keep the desk's display inventory current.
            current?.refreshDisplays()
            return
        }
        current?.stop()
        desk = null
        if (target != null) {
            Adb.resetBackoff()
            startDesk(target, monitor)
        }
    }

    /**
     * Start the desk on [target]. onDisplayAdded can fire before the new display's window context has a
     * usable overlay token (BadTokenException from WindowManager.addView), so a failed start is retried a
     * few times instead of leaving the display without a desk.
     */
    private fun startDesk(target: Display, monitor: Display?, attempt: Int = 0) {
        val d = Desk(this, target, captureId = monitor?.displayId ?: target.displayId)
        try {
            d.start()
            desk = d
        } catch (e: Exception) {
            try { d.stop() } catch (_: Exception) {}
            android.util.Log.w("Omadesk", "desk start failed (attempt $attempt)", e)
            if (attempt < 5 && dm.getDisplay(target.displayId) != null) {
                handler.postDelayed({
                    if (desk == null && dm.getDisplay(target.displayId) != null) startDesk(target, monitor, attempt + 1)
                }, 400L * (attempt + 1))
            }
        }
    }

    /** A click just landed somewhere on the monitor: re-read the window stack now and a few frames later. */
    fun burstRefresh() {
        val delays = longArrayOf(35, 90, 180)
        for (r in burstRunnables) handler.removeCallbacks(r)
        desk?.refresh()
        for (i in delays.indices) handler.postDelayed(burstRunnables[i], delays[i])
    }

    /** Paste [text] into the focused text field on the given display (for characters that have no key). */
    fun pasteOn(displayId: Int, text: String) {
        try {
            val node = (windowsOnAllDisplays.get(displayId) ?: emptyList()).firstNotNullOfOrNull {
                it.root?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
            } ?: return
            val clip = getSystemService(android.content.ClipboardManager::class.java)
            clip.setPrimaryClip(android.content.ClipData.newPlainText("", text))
            node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Exception) {
        }
    }

    /** Tear the desk down and build it again (after the monitor's density changed). */
    fun restartDesk() {
        desk?.stop()
        desk = null
        syncDisplays()
    }

    fun scheduleRefresh(delay: Long = 30) {
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, delay)
    }

    override fun onDisplayAdded(displayId: Int) = syncDisplays()
    override fun onDisplayRemoved(displayId: Int) = syncDisplays()
    override fun onDisplayChanged(displayId: Int) {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val d = desk ?: return
        when (event?.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                // A text field picked on the monitor: bring up the phone's keyboard if there is no real one.
                if (event.displayId != d.id || event.packageName == packageName) return
                val editable = try { event.source?.isEditable == true } catch (_: Exception) { false }
                d.onFieldFocus(editable, clicked = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED)
            }
            else -> scheduleRefresh()
        }
    }

    /** True when a real alphabetic keyboard (USB or Bluetooth) is attached. */
    fun hasHardwareKeyboard(): Boolean {
        val im = getSystemService(android.hardware.input.InputManager::class.java)
        return im.inputDeviceIds.any { id ->
            val dev = im.getInputDevice(id) ?: return@any false
            !dev.isVirtual && dev.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
                dev.supportsSource(android.view.InputDevice.SOURCE_KEYBOARD) && !dev.name.contains("Omadesk")
        }
    }

    override fun onInterrupt() {}

    // ---- desktop keyboard shortcuts ----

    private var metaAlone = false
    /** The key whose press the keymap consumed, so its release is consumed too. */
    private var consumedKey = -1

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val d = desk ?: return false
        // The Settings recorder is listening for a chord: leave every key to it.
        if (Keymap.capturing) {
            metaAlone = false
            return false
        }
        val down = event.action == KeyEvent.ACTION_DOWN
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT) {
            if (down) {
                if (event.repeatCount == 0) metaAlone = true
            } else if (metaAlone) {
                metaAlone = false
                d.toggleMenu()
            }
            return true
        }
        if (down) metaAlone = false

        // The Quake console owns the keyboard while it is open: Esc closes it, its toggle key puts it away,
        // and everything else is typing for its command line.
        if (d.quakeOpen) {
            if (code == KeyEvent.KEYCODE_ESCAPE) {
                if (down) d.hideQuake()
                return true
            }
            val b = Keymap.match(event)
            if (b?.action == Keymap.QUAKE) {
                if (down) {
                    consumedKey = code
                    if (event.repeatCount == 0) d.toggleQuake()
                }
                return true
            }
            if (down) {
                when (code) {
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { d.quakeSubmit(); return true }
                    KeyEvent.KEYCODE_DPAD_UP -> { d.quakeHistory(-1); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { d.quakeHistory(1); return true }
                }
                if (code == KeyEvent.KEYCODE_L && event.isCtrlPressed) { d.quakeClear(); return true }
            }
            // Other desktop shortcuts would open their panels over the console: keep them for the console.
            if (b != null) return true
            return false
        }

        // Alt+Tab: Tab steps while Alt is held, releasing Alt switches, Esc cancels. (Super+Alt+Tab is the overview;
        // Ctrl+Alt+Tab is the display cycle, so Ctrl is left to the keymap.)
        if (code == KeyEvent.KEYCODE_TAB && event.isAltPressed && !event.isMetaPressed && !event.isCtrlPressed) {
            if (down) d.switchNext(event.isShiftPressed)
            return true
        }
        if ((code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT) && !down && d.switcherOpen) {
            d.switchCommit()
            return false
        }
        if (code == KeyEvent.KEYCODE_ESCAPE && d.switcherOpen) {
            if (down) d.switchCancel()
            return true
        }
        // The overview is modal: arrows pick, Enter focuses, X closes the picked window, Esc leaves.
        if (d.overviewOpen && down && !event.isMetaPressed && !event.isAltPressed && !event.isCtrlPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { d.overviewMove(-1, 0); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { d.overviewMove(1, 0); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { d.overviewMove(0, -1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { d.overviewMove(0, 1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { d.overviewFocusSelected(); return true }
                KeyEvent.KEYCODE_X -> { d.overviewCloseSelected(); return true }
                KeyEvent.KEYCODE_ESCAPE -> { d.hideOverview(); return true }
            }
        }
        // The menu and app launcher take arrow keys, Enter, and Backspace-to-back, wherever the key came from.
        if (d.menuOpen && down && !event.isMetaPressed && !event.isAltPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { d.menuMove(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { d.menuMove(-1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { d.menuRun(); return true }
                KeyEvent.KEYCODE_DEL -> if (d.menuQuery.isEmpty() && d.menuBack()) return true
            }
        }
        if (d.appsOpen && down && !event.isMetaPressed && !event.isAltPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { d.appsMove(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { d.appsMove(-1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { d.appsRun(); return true }
            }
        }
        // The clipboard panel: arrows pick, Enter pastes, Delete removes.
        if (d.clipboardOpen && down && !event.isMetaPressed && !event.isAltPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { d.clipMove(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { d.clipMove(-1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { d.clipPaste(); return true }
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> { d.clipDelete(); return true }
            }
        }
        // Escape closes an open Omadesk surface first (or steps back from a menu submenu).
        if (code == KeyEvent.KEYCODE_ESCAPE && down && !event.isMetaPressed && !event.isAltPressed) {
            when {
                d.pickerOpen -> { d.closePicker(); return true }
                d.regionOpen -> { d.closeRegion(); return true }
                d.overviewOpen -> { d.hideOverview(); return true }
                d.helpOpen -> { d.hideHelp(); return true }
                d.menuOpen -> { if (!d.menuBack()) d.hideMenu(); return true }
                d.appsOpen -> { d.hideMenu(); return true }
                d.quickOpen -> { d.hideQuick(); return true }
                d.themeOpen -> { d.hideThemePicker(); return true }
                d.clipboardOpen -> { d.hideClipboard(); return true }
            }
        }

        if (event.isAltPressed && code == KeyEvent.KEYCODE_F4) {
            if (down && event.repeatCount == 0) d.focusedTask()?.let { d.close(it) }
            return true
        }

        // The desktop keymap, in the Omarchy grammar. Exact modifier matches only, so apps keep their keys.
        if (down) {
            val b = Keymap.match(event)
            if (b != null) {
                consumedKey = code
                if (b.repeat || event.repeatCount == 0) d.runAction(b)
                return true
            }
            consumedKey = -1
            return false
        }
        // Consume the release of a key we took, so the app never sees a lone release.
        if (code == consumedKey) {
            consumedKey = -1
            return true
        }
        return false
    }
}
