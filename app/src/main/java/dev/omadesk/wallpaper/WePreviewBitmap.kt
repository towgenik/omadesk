package dev.omadesk.wallpaper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import java.io.File

/**
 * Decodes a Wallpaper Engine project's preview image for the static fallback shown when motion is
 * off, Reduce motion is on, or a video/GIF cannot be rendered. Previews are untrusted user files,
 * so decoding is bounded and ignores corrupt images instead of throwing.
 *
 * Decoded bitmaps are shared through a bounded in-memory cache keyed by
 * path|length|lastModified|target size: callers must never recycle what [load] returns.
 */
object WePreviewBitmap {
    /** Largest preview edge we decode; plenty for a 1080p monitor and keeps memory bounded. */
    private const val MAX_EDGE = 2560
    private const val MAX_PIXELS = 2560L * 1600L
    private const val CACHE_BUDGET = 16L * 1024 * 1024

    private val cache: LruCache<String, Bitmap> by lazy {
        val max = (Runtime.getRuntime().maxMemory() / 8)
            .coerceAtMost(CACHE_BUDGET)
            .coerceAtLeast(1024L * 1024L)
        object : LruCache<String, Bitmap>(max.toInt()) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
        }
    }

    fun load(file: File?, targetWidth: Int = 1920, targetHeight: Int = 1080): Bitmap? {
        if (file == null || !file.isFile || file.length() <= 0L) return null
        val wantW = targetWidth.coerceAtLeast(1).coerceAtMost(MAX_EDGE)
        val wantH = targetHeight.coerceAtLeast(1).coerceAtMost(MAX_EDGE)
        val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}|${wantW}x$wantH"
        cache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
            cache.remove(key)
        }
        val bitmap = decode(file, wantW, wantH) ?: return null
        cache.put(key, bitmap)
        return bitmap
    }

    /** Drops cached references without recycling bitmaps that callers may still be drawing. */
    fun evictAll() {
        try {
            cache.evictAll()
        } catch (_: Throwable) {
        }
    }

    private fun decode(file: File, targetWidth: Int, targetHeight: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val sw = bounds.outWidth
            val sh = bounds.outHeight
            if (sw <= 0 || sh <= 0) return null
            var sample = 1
            val wantW = targetWidth.coerceAtMost(MAX_EDGE)
            val wantH = targetHeight.coerceAtMost(MAX_EDGE)
            // Decode close to the target size, never larger than the cap: scale=2 keeps enough pixels
            // for a crisp cover crop on either axis.
            while (sw / (sample * 2) >= wantW && sh / (sample * 2) >= wantH) sample *= 2
            while ((sw + sample - 1) / sample > MAX_EDGE || (sh + sample - 1) / sample > MAX_EDGE ||
                ((sw + sample - 1) / sample).toLong() * ((sh + sample - 1) / sample).toLong() > MAX_PIXELS
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    /** Draws [bitmap] centre-cropped ("cover") into the destination rectangle (0,0,w,h). */
    fun drawCover(canvas: Canvas, bitmap: Bitmap, w: Int, h: Int, paint: Paint? = null) {
        if (w <= 0 || h <= 0 || bitmap.isRecycled) return
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 0 || bh <= 0) return
        val scale = maxOf(w / bw.toFloat(), h / bh.toFloat())
        val dw = bw * scale
        val dh = bh * scale
        val src = Rect(0, 0, bw, bh)
        val dst = RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
        canvas.drawBitmap(bitmap, src, dst, paint)
    }
}
