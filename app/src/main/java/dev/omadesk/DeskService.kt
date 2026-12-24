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
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import dev.omadesk.shell.ShellClient

class DeskService : AccessibilityService(), DisplayManager.DisplayListener {
    companion object {
        @Volatile var instance: DeskService? = null
        private const val PHONE_TRIGGER_DEBOUNCE_MS = 200L
        /** Displays that already triggered one accessibility reject in this process. */
        private val reboundDisplays = java.util.Collections.synchronizedSet(HashSet<Int>())
        @Volatile private var lastRebindAt = 0L
    }

    private val startFailures = HashMap<Int, Int>()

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
        TouchpadActivity.refreshDisplayTargets()
    }
    private val onShizukuReady: () -> Unit = {
        if ((desk != null || bridge != null) && !ShellClient.connected && !PairingService.running) {
            Adb.resetBackoff()
            Adb.start(this@DeskService, quiet = true)
        }
    }
    private val burstRunnables = longArrayOf(45, 160).map { Runnable { desk?.refresh() } }
    private val refresh = Runnable { desk?.refresh() }
    private val tick = object : Runnable {
        override fun run() {
            // Fallback for a missed display callback: deduplicated by the shared display signature map.
            if (::dm.isInitialized) refreshDefaultDisplay()
            desk?.refresh()
            // No helper yet (fresh boot, or it was killed): start it through Wireless debugging, quietly.
            val connected = ShellClient.connected
            if ((desk != null || bridge != null) && !connected && !PairingService.running) {
                Adb.start(this@DeskService, quiet = true)
            }
            handler.postDelayed(this, if (connected) 10_000L else 2500L)
        }
    }

    override fun onServiceConnected() {
        instance = this
        Prefs.init(this)
        AppIcon.sync(this)
        Apps.load(this)
        dm = getSystemService(DisplayManager::class.java)
        lastConfigOrientation = resources.configuration.orientation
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
        val orientationChanged = newConfig.orientation != lastConfigOrientation
        lastConfigOrientation = newConfig.orientation
        if (::dm.isInitialized) refreshDefaultDisplay()
        if (orientationChanged) triggerPhoneRotation()
        desk?.decor?.reloadWallpaper()
    }

    override fun onDestroy() {
        instance = null
        ShellClient.onConnected.remove(onHelper)
        ShizukuBridge.onReady.remove(onShizukuReady)
        handler.removeCallbacksAndMessages(null)
        startDeskRetry = null
        try { dm.unregisterDisplayListener(this) } catch (_: Exception) {}
        try { unregisterReceiver(packages) } catch (_: Exception) {}
        desk?.stop()
        desk = null
        bridge?.stop()
        bridge = null
        ShellClient.request("gamepad_stop")
        consumedKeys.clear()
        super.onDestroy()
    }

    private fun isDesktopDisplay(d: Display) =
        d.displayId != Display.DEFAULT_DISPLAY && d.flags and Display.FLAG_PRESENTATION != 0 && d.flags and Display.FLAG_PRIVATE == 0

    /**
     * Android 17 keeps external monitors in mirroring mode, where apps may not open. There the desk runs on a
     * desktop display of Omadesk's own, shown on the monitor by a [Bridge].
     */
    private fun needsBridge() = android.os.Build.VERSION.SDK_INT >= 37

    private val displaySigs = HashMap<Int, DisplaySig>()
    private var lastConfigOrientation = 0
    private var lastPhoneTriggerAt = 0L
    private var resizingDisplayId = -1
    private var resizeRequestedMonitorSig: DisplaySig? = null

    private fun displaySig(d: Display): DisplaySig {
        val metrics = try { createDisplayContext(d).resources.displayMetrics } catch (_: Exception) { resources.displayMetrics }
        val mode = d.mode
        return DisplaySig(
            id = d.displayId,
            width = metrics.widthPixels,
            height = metrics.heightPixels,
            density = metrics.densityDpi,
            rotation = d.rotation,
            physicalWidth = mode?.physicalWidth ?: metrics.widthPixels,
            physicalHeight = mode?.physicalHeight ?: metrics.heightPixels,
            refreshRate = d.refreshRate,
        )
    }

    /** Re-read display 0: a rotation/config change (including MIUI's own display-config hook). */
    private fun refreshDefaultDisplay() {
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val next = displaySig(d)
        val prev = displaySigs[d.displayId]
        if (prev == null) {
            displaySigs[d.displayId] = next
            return
        }
        if (next.sameMetrics(prev)) return
        displaySigs[d.displayId] = next
        if (next.phoneConfigChangedFrom(prev)) triggerPhoneRotation()
    }

    /** Single debounced entry point: config callbacks + display callbacks must not reset the epoch twice. */
    private fun triggerPhoneRotation() {
        val now = SystemClock.uptimeMillis()
        if (lastPhoneTriggerAt != 0L && now - lastPhoneTriggerAt < PHONE_TRIGGER_DEBOUNCE_MS) return
        lastPhoneTriggerAt = now
        desk?.onPhoneDisplayRotated()
        desk?.decor?.reloadWallpaper()
    }

    fun syncDisplays() {
        cancelStartDeskRetry()
        val liveIds = dm.displays.map { it.displayId }.toSet()
        displaySigs.keys.retainAll(liveIds)
        startFailures.keys.retainAll(liveIds)
        synchronized(reboundDisplays) { reboundDisplays.retainAll(liveIds) }
        for (d in dm.displays) {
            val next = displaySig(d)
            val prev = displaySigs.put(d.displayId, next)
            if (d.displayId == Display.DEFAULT_DISPLAY && prev != null && next.phoneConfigChangedFrom(prev)) {
                triggerPhoneRotation()
            }
        }
        val monitor = dm.displays.firstOrNull(::isDesktopDisplay)
        if (bridge != null && bridge?.monitor?.displayId != monitor?.displayId) {
            bridge?.stop()
            bridge = null
            resizingDisplayId = -1
            resizeRequestedMonitorSig = null
        }
        var target = monitor
        if (monitor != null && needsBridge()) {
            val b = bridge ?: Bridge(this, monitor) { handler.post { syncDisplays() } }.also { bridge = it; it.start() }
            target = b.displayId.takeIf { it > 0 }?.let { dm.getDisplay(it) }
            if (b.displayId > 0 && target == null) b.displayLost()
            if (target == null) {
                // Wait for the Bridge virtual display; never build a Desk on the Android 17 mirroring monitor.
                handler.removeCallbacks(tick)
                handler.postDelayed(tick, 2500L)
                val old = desk
                if (old != null) {
                    old.stop()
                    desk = null
                }
                TouchpadActivity.refreshDisplayTargets()
                return
            }
        }
        handler.removeCallbacks(tick)
        if (monitor != null) handler.postDelayed(tick, if (ShellClient.connected) 10_000L else 2500L)
        val current = desk
        if (current?.id == target?.displayId) {
            // A display was added or removed: keep the desk's display inventory current.
            current?.refreshDisplays()
            TouchpadActivity.refreshDisplayTargets()
            return
        }
        current?.stop()
        desk = null
        TouchpadActivity.refreshDisplayTargets()
        if (target != null) {
            Adb.resetBackoff()
            startDesk(target, monitor)
        }
    }

    private var startDeskRetry: Runnable? = null

    private fun cancelStartDeskRetry() {
        startDeskRetry?.let { handler.removeCallbacks(it) }
        startDeskRetry = null
    }

    /**
     * Start the desk on [target]. onDisplayAdded can fire before the new display's window context has a
     * usable overlay token (BadTokenException from WindowManager.addView), so a failed start is retried a
     * few times instead of leaving the display without a desk.
     */
    private fun startDesk(target: Display, monitor: Display?, attempt: Int = 0) {
        cancelStartDeskRetry()
        val d = Desk(this, target, captureId = monitor?.displayId ?: target.displayId)
        try {
            d.start()
            desk = d
            startFailures.remove(target.displayId)
            TouchpadActivity.refreshDisplayTargets()
        } catch (e: Exception) {
            try { d.stop() } catch (_: Exception) {}
            android.util.Log.w("Omadesk", "desk start failed (attempt $attempt)", e)
            val failures = (startFailures[target.displayId] ?: 0) + 1
            startFailures[target.displayId] = failures
            if (e is android.view.WindowManager.BadTokenException &&
                maybeRebindAccessibility(monitor?.displayId ?: target.displayId, failures)
            ) return
            if (attempt < 5 && dm.getDisplay(target.displayId) != null) {
                lateinit var retry: Runnable
                retry = Runnable {
                    if (startDeskRetry === retry) startDeskRetry = null
                    if (desk == null && dm.getDisplay(target.displayId) != null) startDesk(target, monitor, attempt + 1)
                }
                startDeskRetry = retry
                handler.postDelayed(retry, 400L * (attempt + 1))
            }
        }
    }

    /**
     * A hot-plugged secondary display can lack its accessibility overlay token until the service
     * reconnects, so every overlay add fails with BadTokenException. Rebind once per display (with a
     * cooldown) so [syncDisplays] starts the desk with fresh tokens; never while a desk is running.
     */
    internal fun maybeRebindAccessibility(displayId: Int, failures: Int): Boolean {
        val already = synchronized(reboundDisplays) { displayId in reboundDisplays }
        val now = SystemClock.uptimeMillis()
        if (!DeskHotplugPolicy.shouldRebind(
                displayId = displayId,
                isDefaultDisplay = displayId == Display.DEFAULT_DISPLAY,
                deskRunning = desk != null,
                failures = failures,
                alreadyRebound = already,
                canWriteSecureSettings = dev.omadesk.config.Sys.canWrite(this),
                msSinceLastRebind = now - lastRebindAt,
            )
        ) return false
        synchronized(reboundDisplays) { reboundDisplays.add(displayId) }
        lastRebindAt = now
        android.util.Log.i("Omadesk", "rebinding accessibility to create overlay tokens for display $displayId")
        dev.omadesk.config.Sys.rebindService(this)
        return true
    }

    /** A click just landed somewhere on the monitor: re-read the window stack shortly after. */
    fun burstRefresh() {
        val d = desk ?: return
        for (r in burstRunnables) handler.removeCallbacks(r)
        if (d.visibleCount() <= 1) {
            scheduleRefresh(120)
            return
        }
        val delays = longArrayOf(45, 160)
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
        cancelStartDeskRetry()
        desk?.stop()
        desk = null
        syncDisplays()
    }

    /** Rebuild the desk's overlays on the same display without releasing the Bridge/virtual display. */
    private fun restartDeskKeepBridge() {
        val cur = desk ?: return
        val target = dm.getDisplay(cur.id) ?: return
        val monitor = bridge?.monitor ?: dm.displays.firstOrNull(::isDesktopDisplay)
        cancelStartDeskRetry()
        cur.stop()
        desk = null
        TouchpadActivity.refreshDisplayTargets()
        Adb.resetBackoff()
        startDesk(target, monitor)
    }

    private fun rebuildAfterBridgeResizeFailure(b: Bridge) {
        bridge = null
        resizingDisplayId = -1
        resizeRequestedMonitorSig = null
        b.stop()
        desk?.stop()
        desk = null
        syncDisplays()
    }

    private fun onBridgeResizeDone(b: Bridge, virtualId: Int, result: BridgeResizeResult) {
        if (resizingDisplayId == virtualId) resizingDisplayId = -1
        val requested = resizeRequestedMonitorSig
        resizeRequestedMonitorSig = null
        if (bridge !== b) return
        when (result) {
            BridgeResizeResult.CANCELLED -> {
                // Surface recreated, helper reconnected or Bridge stopped: a newer path owns the display.
                return
            }
            BridgeResizeResult.FAILED -> {
                rebuildAfterBridgeResizeFailure(b)
                return
            }
            BridgeResizeResult.OK -> {}
        }
        val latest = displaySig(b.monitor)
        if (requested != null && latest.geometryChangedFrom(requested)) {
            // Another monitor geometry change arrived while this resize was in flight. Reissue
            // against the latest monitor size/density instead of losing it and rebuilding the Bridge.
            val nextVirtualId = b.displayId
            if (nextVirtualId > 0 && resizingDisplayId == -1 &&
                b.resizeToMonitor { next -> onBridgeResizeDone(b, nextVirtualId, next) }
            ) {
                resizingDisplayId = nextVirtualId
                resizeRequestedMonitorSig = latest
                displaySigs[b.monitor.displayId] = latest
                return
            }
            rebuildAfterBridgeResizeFailure(b)
            return
        }
        displaySigs[b.monitor.displayId] = latest
        dm.getDisplay(virtualId)?.let { displaySigs[virtualId] = displaySig(it) }
        val cur = desk
        if (cur != null && cur.id == virtualId) restartDeskKeepBridge() else syncDisplays()
    }

    fun scheduleRefresh(delay: Long = 30) {
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, delay)
    }

    override fun onDisplayAdded(displayId: Int) = syncDisplays()
    override fun onDisplayRemoved(displayId: Int) = syncDisplays()
    override fun onDisplayChanged(displayId: Int) {
        if (displayId == Display.DEFAULT_DISPLAY) {
            refreshDefaultDisplay()
            return
        }
        val d = dm.getDisplay(displayId) ?: return
        val next = displaySig(d)
        val prev = displaySigs[displayId]
        if (prev != null && next.sameMetrics(prev)) return
        displaySigs[displayId] = next
        val cur = desk
        val b = bridge
        if (b != null && displayId == b.monitor.displayId) {
            // Refresh-rate/rotation-only changes never require releasing the desktop display.
            if (prev == null || !next.geometryChangedFrom(prev)) return
            val virtualId = b.displayId
            if (virtualId > 0 && resizingDisplayId == -1) {
                if (b.resizeToMonitor { result -> onBridgeResizeDone(b, virtualId, result) }) {
                    resizingDisplayId = virtualId
                    resizeRequestedMonitorSig = next
                } else {
                    rebuildAfterBridgeResizeFailure(b)
                }
            } else if (resizingDisplayId == -1) {
                rebuildAfterBridgeResizeFailure(b)
            }
            // If a resize is already in flight, displaySigs above holds the latest monitor geometry
            // and onBridgeResizeDone rechecks/reissues against it when that request completes.
            return
        }
        if (cur != null && (displayId == cur.id || displayId == cur.captureId)) {
            if (prev == null || !next.geometryChangedFrom(prev)) return
            if (b != null) {
                if (displayId == resizingDisplayId) return
                // Virtual display geometry changed: rebuild overlays on it without releasing the bridge.
                restartDeskKeepBridge()
            } else {
                restartDesk()
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val d = desk ?: return
        val e = event ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                // A text field picked on the monitor: bring up the phone's keyboard if there is no real one.
                if (!Prefs.autoKeyboard || !d.helper) return
                if (e.displayId != d.id || e.packageName == packageName) return
                val editable = try { e.source?.isEditable == true } catch (_: Exception) { false }
                d.onFieldFocus(editable, clicked = e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED)
            }
            else -> {
                if (e.displayId == Display.DEFAULT_DISPLAY) return
                scheduleRefresh()
            }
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
    /** Keys whose press a modal surface or the keymap consumed, so their releases are consumed too. */
    private val consumedKeys = HashSet<Int>()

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
                if (down) {
                    consumedKeys.add(code)
                    d.hideQuake()
                } else {
                    consumedKeys.remove(code)
                }
                return true
            }
            val b = Keymap.match(event)
            if (b?.action == Keymap.QUAKE) {
                if (down) {
                    consumedKeys.add(code)
                    if (event.repeatCount == 0) d.toggleQuake()
                } else {
                    consumedKeys.remove(code)
                }
                return true
            }
            if (down) {
                when (code) {
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { consumedKeys.add(code); d.quakeSubmit(); return true }
                    KeyEvent.KEYCODE_DPAD_UP -> { consumedKeys.add(code); d.quakeHistory(-1); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { consumedKeys.add(code); d.quakeHistory(1); return true }
                }
                if (code == KeyEvent.KEYCODE_L && event.isCtrlPressed) { consumedKeys.add(code); d.quakeClear(); return true }
            }
            // Other desktop shortcuts would open their panels over the console: keep them for the console.
            if (b != null) {
                if (down) consumedKeys.add(code) else consumedKeys.remove(code)
                return true
            }
            if (!down && consumedKeys.remove(code)) return true
            return false
        }

        // Alt+Tab: Tab steps while Alt is held, releasing Alt switches, Esc cancels. (Super+Alt+Tab is the overview;
        // Ctrl+Alt+Tab is the display cycle, so Ctrl is left to the keymap.)
        if (code == KeyEvent.KEYCODE_TAB && event.isAltPressed && !event.isMetaPressed && !event.isCtrlPressed) {
            if (down) {
                consumedKeys.add(code)
                d.switchNext(event.isShiftPressed)
            } else {
                consumedKeys.remove(code)
            }
            return true
        }
        if ((code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT) && !down && d.switcherOpen) {
            d.switchCommit()
            return false
        }
        if (code == KeyEvent.KEYCODE_ESCAPE && d.switcherOpen) {
            if (down) {
                consumedKeys.add(code)
                d.switchCancel()
            } else {
                consumedKeys.remove(code)
            }
            return true
        }
        // The overview is modal: arrows pick, Enter focuses, X closes the picked window, Esc leaves.
        if (d.overviewOpen && down && !event.isMetaPressed && !event.isAltPressed && !event.isCtrlPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { consumedKeys.add(code); d.overviewMove(-1, 0); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { consumedKeys.add(code); d.overviewMove(1, 0); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { consumedKeys.add(code); d.overviewMove(0, -1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { consumedKeys.add(code); d.overviewMove(0, 1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { consumedKeys.add(code); d.overviewFocusSelected(); return true }
                KeyEvent.KEYCODE_X -> { consumedKeys.add(code); d.overviewCloseSelected(); return true }
                KeyEvent.KEYCODE_ESCAPE -> { consumedKeys.add(code); d.hideOverview(); return true }
            }
        }
        // The menu and app launcher take arrow keys, Enter, and Backspace-to-back, wherever the key came from.
        if (d.menuOpen && down && !event.isMetaPressed && !event.isAltPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { consumedKeys.add(code); d.menuMove(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { consumedKeys.add(code); d.menuMove(-1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { consumedKeys.add(code); d.menuRun(); return true }
                KeyEvent.KEYCODE_DEL -> if (d.menuQuery.isEmpty() && d.menuBack()) {
                    consumedKeys.add(code)
                    return true
                }
            }
        }
        if (d.appsOpen && down && !event.isMetaPressed && !event.isAltPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { consumedKeys.add(code); d.appsMove(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { consumedKeys.add(code); d.appsMove(-1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { consumedKeys.add(code); d.appsRun(); return true }
            }
        }
        // The clipboard panel: arrows pick, Enter pastes, Delete removes.
        if (d.clipboardOpen && down && !event.isMetaPressed && !event.isAltPressed) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { consumedKeys.add(code); d.clipMove(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { consumedKeys.add(code); d.clipMove(-1); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { consumedKeys.add(code); d.clipPaste(); return true }
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> { consumedKeys.add(code); d.clipDelete(); return true }
            }
        }
        // Escape closes an open Omadesk surface first (or steps back from a menu submenu).
        if (code == KeyEvent.KEYCODE_ESCAPE && down && !event.isMetaPressed && !event.isAltPressed) {
            when {
                d.pickerOpen -> { consumedKeys.add(code); d.closePicker(); return true }
                d.regionOpen -> { consumedKeys.add(code); d.closeRegion(); return true }
                d.overviewOpen -> { consumedKeys.add(code); d.hideOverview(); return true }
                d.helpOpen -> { consumedKeys.add(code); d.hideHelp(); return true }
                d.menuOpen -> { consumedKeys.add(code); if (!d.menuBack()) d.hideMenu(); return true }
                d.appsOpen -> { consumedKeys.add(code); d.hideMenu(); return true }
                d.quickOpen -> { consumedKeys.add(code); d.hideQuick(); return true }
                d.themeOpen -> { consumedKeys.add(code); d.hideThemePicker(); return true }
                d.clipboardOpen -> { consumedKeys.add(code); d.hideClipboard(); return true }
            }
        }

        if (event.isAltPressed && code == KeyEvent.KEYCODE_F4) {
            if (down) {
                consumedKeys.add(code)
                if (event.repeatCount == 0) d.focusedTask()?.let { d.close(it) }
            } else {
                consumedKeys.remove(code)
            }
            return true
        }

        // The desktop keymap, in the Omarchy grammar. Exact modifier matches only, so apps keep their keys.
        if (down) {
            val b = Keymap.match(event)
            if (b != null) {
                consumedKeys.add(code)
                if (b.repeat || event.repeatCount == 0) d.runAction(b)
                return true
            }
            consumedKeys.remove(code)
            return false
        }
        // Consume the release of a key we took, so the app never sees a lone release.
        if (consumedKeys.remove(code)) return true
        return false
    }
}
