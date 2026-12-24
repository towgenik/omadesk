package dev.omadesk.wm

import android.content.ClipData
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import dev.omadesk.shell.ShellClient
import dev.omadesk.ui.C
import dev.omadesk.ui.ColourPickerContent
import dev.omadesk.ui.Icon
import dev.omadesk.ui.RegionShotContent
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

fun Desk.screenshot() {
    if (stopped) return
    hideQuick()
    // Let the panel disappear before the capture.
    ui.postDelayed({
        if (stopped) return@postDelayed
        ShellClient.request("shot", captureId) { path ->
            if (!stopped) toast(if (path != null) "Screenshot saved to Pictures/Screenshots" else "Screenshot failed")
        }
    }, 250)
}

// ---- screen recording ----

/** The helper records the monitor; ask it for the state, and check back when its time limit runs out. */
fun Desk.refreshRecording() {
    ui.removeCallbacks(recordCheck)
    if (stopped) return
    if (!helper) { recordingPath = null; return }
    val gen = ++recordGen
    ShellClient.request("record", "status") { r ->
        if (gen != recordGen || stopped) return@request
        applyRecording(r)
    }
}

private fun Desk.applyRecording(r: String?) {
    if (stopped) return
    val a = r?.split('\t')
    when (a?.getOrNull(0)) {
        "recording" -> {
            recordingPath = a.getOrNull(1)
            // Poll while it runs: an early failure (or the time limit) must flip the tile back.
            ui.removeCallbacks(recordCheck)
            ui.postDelayed(recordCheck, 5000L)
        }
        "saved" -> { recordingPath = null; toast("Recording saved: ${a.getOrNull(1)}") }
        else -> {
            // An explicit "idle" after we saw a recording means it died (a null reply is just the helper being away).
            if (r != null && recordingPath != null && !recordStopping) toast("Recording failed")
            recordingPath = null
        }
    }
}

fun Desk.toggleRecording() {
    if (stopped) return
    if (!helper) { toast("Recording needs the helper"); return }
    recordGen++
    ui.removeCallbacks(recordCheck)
    if (recordingPath != null) {
        recordStopping = true
        showOsd("Stopping recording", icon = Icon.Record, tint = C.danger)
        // The helper waits for the MP4 to be finalized: that runs on its own thread, never here.
        ShellClient.requestSlow("record", "stop") { r ->
            if (stopped) return@requestSlow
            recordStopping = false
            recordingPath = null
            val a = r?.split('\t')
            when (a?.getOrNull(0)) {
                "saved" -> toast("Recording saved: ${a.getOrNull(1)}")
                "failed" -> toast("Recording failed: ${a.getOrNull(1)}")
                // The recording ended before the stop arrived: its saved path is still waiting in the helper.
                "idle" -> refreshRecording()
                else -> toast("Recording stop failed")
            }
        }
        return
    }
    hideQuick()
    // Let the panel disappear before the first frames.
    ui.postDelayed({
        if (stopped) return@postDelayed
        ShellClient.requestWithError("record", "start", captureId) { r ->
            if (stopped) return@requestWithError
            val a = r?.split('\t')
            if (a == null) { toast("Recording needs the helper"); return@requestWithError }
            if (a.getOrNull(0) == "err") {
                toast(a.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "Recording failed")
                return@requestWithError
            }
            if (a.getOrNull(0) != "started" && a.getOrNull(0) != "recording") { toast("Recording failed"); return@requestWithError }
            recordingPath = a.getOrNull(1)
            showOsd(
                when {
                    a[0] == "recording" -> "Already recording"
                    a.getOrNull(3) == "phone" -> "Recording the phone screen"
                    else -> "Recording the monitor"
                },
                icon = Icon.Record, tint = C.danger,
            )
            ui.removeCallbacks(recordCheck)
            ui.postDelayed(recordCheck, 5000L)
        }
    }, 250)
}

// ---- region screenshot and colour picker ----
//
// The helper writes the capture into Omadesk's own external files dir: under scoped storage the app
// cannot read the helper's file in Pictures, but its own external files dir is readable. Both pickers
// show the frozen image in a full-screen overlay and read it themselves.

fun Desk.regionScreenshot() {
    if (stopped) return
    if (regionOpen) { closeRegion(); return }
    if (pickerOpen) closePicker()
    captureMonitor("Region screenshot") { showRegion(it) }
}

fun Desk.colourPicker() {
    if (stopped) return
    if (pickerOpen) { closePicker(); return }
    if (regionOpen) closeRegion()
    captureMonitor("Colour picker") { showPicker(it) }
}

/**
 * Freeze the monitor for one of the pickers: hide the panels, capture through the helper and decode
 * the PNG off the main thread. [what] names the feature in the error toasts; [onImage] runs on the
 * main thread.
 */
private fun Desk.captureMonitor(what: String, onImage: (Bitmap) -> Unit) {
    if (stopped || captureBusy) return
    if (!helper) { toast("$what needs the helper"); return }
    hideQuick(); hideMenu(); hideHelp(); hideThemePicker(); hideClipboard(); dismissPopup()
    captureBusy = true
    // Let the panels disappear before the capture.
    ui.postDelayed({
        if (stopped) { captureBusy = false; return@postDelayed }
        val dir = svc.getExternalFilesDir(null)
        if (dir == null) { captureBusy = false; toast("$what failed"); return@postDelayed }
        val tmp = File(dir, "capture.png")
        ShellClient.request("capture", captureId, tmp.absolutePath) { r ->
            if (stopped) { tmp.delete(); captureBusy = false; return@request }
            if (r == null) { captureBusy = false; toast("$what failed"); return@request }
            // A monitor-sized PNG is tens of megabytes once decoded: keep that off the main thread.
            try {
                Thread {
                    val bmp = try {
                        softCopy(BitmapFactory.decodeFile(tmp.absolutePath))
                    } catch (_: Throwable) {
                        null
                    } finally {
                        tmp.delete()
                    }
                    ui.post {
                        try {
                            if (stopped) { bmp?.recycle(); return@post }
                            if (bmp == null) toast("$what failed") else onImage(bmp)
                        } finally {
                            captureBusy = false
                        }
                    }
                }.start()
            } catch (_: Throwable) {
                tmp.delete()
                captureBusy = false
                toast("$what failed")
            }
        }
    }, 250)
}

/**
 * A readable copy of [b]. A hardware-backed bitmap cannot be read pixel by pixel (the colour picker
 * does) or drawn on a software canvas, so copy those into ARGB_8888 and drop the original.
 */
private fun Desk.softCopy(b: Bitmap?): Bitmap? {
    if (b == null || b.config != Bitmap.Config.HARDWARE) return b
    val soft = try { b.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Exception) { null } ?: return b
    b.recycle()
    return soft
}

/** A full-screen focusable overlay for a frozen capture; null if its window cannot be added. */
private fun Desk.captureWindow(content: @Composable () -> Unit): OverlayWindow? {
    val w = OverlayWindow(this, focusable = true, content = content)
    w.show(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        Gravity.TOP or Gravity.LEFT, 0, 0,
    )
    return if (w.showing) w else null
}

private fun Desk.showRegion(bmp: Bitmap) {
    regionImage = bmp
    regionWin = captureWindow { RegionShotContent(this) }
    if (regionWin == null) { regionImage = null; toast("Region screenshot failed"); return }
    regionOpen = true
}

/** Esc, a right-click, a tiny selection or a display change: put the desktop back, with no dim left behind. */
fun Desk.closeRegion() {
    regionWin?.hide()
    regionWin = null
    regionOpen = false
    regionImage = null
}

/** Crop [a]..[b] (overlay pixels) out of the frozen image and save it to Pictures/Screenshots. */
fun Desk.finishRegion(a: Offset, b: Offset, viewW: Int, viewH: Int) {
    val bmp = regionImage ?: return
    if (viewW <= 0 || viewH <= 0) { closeRegion(); return }
    val l = minOf(a.x, b.x).coerceIn(0f, viewW.toFloat())
    val t = minOf(a.y, b.y).coerceIn(0f, viewH.toFloat())
    val r = maxOf(a.x, b.x).coerceIn(0f, viewW.toFloat())
    val bo = maxOf(a.y, b.y).coerceIn(0f, viewH.toFloat())
    if (r - l < dp(8) || bo - t < dp(8)) { closeRegion(); return }
    val x0 = (l / viewW * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
    val y0 = (t / viewH * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
    val x1 = (r / viewW * bmp.width).roundToInt().coerceIn(x0 + 1, bmp.width)
    val y1 = (bo / viewH * bmp.height).roundToInt().coerceIn(y0 + 1, bmp.height)
    closeRegion()
    Thread {
        val saved = try {
            savePng(Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0))
        } catch (e: Exception) { false }
        ui.post { if (!stopped) toast(if (saved) "Screenshot saved to Pictures/Screenshots" else "Screenshot failed") }
    }.start()
}

/**
 * Publish a PNG under Pictures/Screenshots through MediaStore. Inserting our own image needs no storage
 * permission on Android 13+, unlike writing to the helper's public folder.
 */
private fun Desk.savePng(bmp: Bitmap): Boolean {
    val name = "Omadesk_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".png"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Screenshots")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val cr = svc.contentResolver
    val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return try {
        cr.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            ?: throw IOException("no output stream")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        cr.update(uri, values, null, null)
        true
    } catch (e: Exception) {
        cr.delete(uri, null, null)
        false
    }
}

private fun Desk.showPicker(bmp: Bitmap) {
    pickerImage = bmp
    pickerWin = captureWindow { ColourPickerContent(this) }
    if (pickerWin == null) { pickerImage = null; toast("Colour picker failed"); return }
    pickerOpen = true
}

fun Desk.closePicker() {
    pickerWin?.hide()
    pickerWin = null
    pickerOpen = false
    pickerImage = null
}

/** A click in the colour picker: copy that capture pixel as #RRGGBB and close. */
fun Desk.pickColour(x: Int, y: Int) {
    val bmp = pickerImage ?: return
    val c = try { bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1)) } catch (_: Exception) { return }
    val hex = colourHex(c)
    // The overlay has focus, and Android shares the clipboard with the focused app only: copy before closing.
    try { clipboard.setPrimaryClip(ClipData.newPlainText("Omadesk", hex)) } catch (_: Exception) {}
    closePicker()
    toast(hex)
}
