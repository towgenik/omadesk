package dev.omadesk.wallpaper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.roundToInt

/**
 * Canvas painter for the live wallpaper. Shared by the desktop overlay host ([StageWallpaperView]) and,
 * in Sprint 2, the system `WallpaperService` engine.
 *
 * Theme frames are composed at low resolution (longest edge at most ~640 px) into a reusable scratch
 * bitmap: a diagonal base gradient, the three soft radial glows and (for Sheen) a rotated accent band.
 * That scratch is blitted once with bilinear filtering to the target canvas. Grid dots are drawn at
 * full resolution after the blit so they stay crisp (2 * 1.2 dp stroke, round caps) and are bucketed by
 * quantised alpha into [GRID_BUCKETS] reusable point buffers. Photos are decoded off the main thread on
 * a single bounded worker and drawn straight from the sampled source rect (cropped by
 * [WallpaperScenes.photoCrop]) to the full destination, followed by the legacy scrim.
 *
 * No allocations happen per frame in steady state; shaders and colour filters are rebuilt only when
 * their palette inputs (or the scratch size) change. No Android Context is retained.
 */
class LiveWallpaperRenderer(private val density: Float) {

    /** Called from the decode worker after a photo bitmap has been installed (may be any thread). */
    @Volatile
    var onPhotoReady: (() -> Unit)? = null

    private val lock = Any()

    private var spec: WallpaperSpec? = null
    private var targetW = 0
    private var targetH = 0
    private var released = false

    // Low-resolution scratch for theme frames.
    private var scratch: Bitmap? = null
    private var scratchCanvas: Canvas? = null
    private var scratchW = 0
    private var scratchH = 0
    private var scratchScale = 0
    private var scratchTargetW = 0
    private var scratchTargetH = 0

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var baseShader: LinearGradient? = null
    private var baseShaderW = 0
    private var baseShaderH = 0
    private var baseShaderStart = 0
    private var baseShaderEnd = 0

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, 1f,
            0xFFFFFFFF.toInt(), 0x00FFFFFF,
            Shader.TileMode.CLAMP,
        )
    }
    private val glowFilters = arrayOfNulls<PorterDuffColorFilter>(3)
    private val glowFilterColors = IntArray(3)
    private val glowFilterValid = BooleanArray(3)

    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var sheenShader: LinearGradient? = null
    private var sheenShaderAccent = 0
    private var sheenShaderValid = false

    private val blitPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val frame = ThemeFrame()
    private val crop = CropRect()
    private val dstRect = RectF()
    private val photoMatrix = Matrix()

    // Full-resolution grid lattice.
    private var gridKeyW = 0
    private var gridKeyH = 0
    private var gridKeyDensity = 0f
    private var gridKeySpacing = 0f
    private var gridDotCount = 0
    private var gridPoints: FloatArray? = null
    private var gridBuckets: Array<FloatArray>? = null
    private var gridBucketCounts = IntArray(GRID_BUCKETS)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    // Decoded photo (single background worker, generation-guarded).
    private var photo: Bitmap? = null
    private var requestedKey: String? = null
    private var photoGeneration = 0L
    private var executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omadesk-wallpaper-photo").apply { isDaemon = true }
    }

    /**
     * Sets what to paint and the target size. Reuses the scratch bitmap when the size class is
     * unchanged and only reloads the photo when its path or revision changes. Safe to call from
     * another thread while [draw] runs on an engine thread.
     */
    fun setSpec(spec: WallpaperSpec, width: Int, height: Int) {
        var decodeGen = 0L
        var decodePath: String? = null
        var decodeTarget = MAX_PHOTO_DIM
        synchronized(lock) {
            if (released) return
            this.spec = spec
            targetW = width.coerceAtLeast(0)
            targetH = height.coerceAtLeast(0)
            if (!(spec.live && spec.style == LiveStyle.GRID && !spec.photo)) clearGridLocked()

            val path = if (spec.photo) spec.photoPath else null
            val targetMax = max(targetW, targetH).coerceIn(MIN_PHOTO_TARGET, MAX_PHOTO_DIM)
            val key = if (path != null) path + "|" + spec.photoRevision + "|" + targetMax else null
            if (key == null) {
                requestedKey = null
                photoGeneration++
                recyclePhotoLocked()
            } else if (key != requestedKey) {
                // Keep the previous bitmap while the replacement decodes so replacing a photo
                // does not flash the theme background; stale results are generation-guarded.
                requestedKey = key
                photoGeneration++
                decodeGen = photoGeneration
                decodePath = path
                decodeTarget = targetMax
            }
        }
        val path = decodePath
        if (path != null) submitDecode(decodeGen, path, decodeTarget)
    }

    /** Draws the current wallpaper into [canvas] at local coordinates `(0, 0) .. (targetW, targetH)`. */
    fun draw(canvas: Canvas, timeMs: Long) {
        synchronized(lock) {
            if (released) return
            val sp = spec ?: return
            val w = targetW
            val h = targetH
            if (w <= 0 || h <= 0) return

            val animate = sp.live && !sp.reduceMotion
            val photoBitmap = photo
            if (sp.photo && photoBitmap != null && !photoBitmap.isRecycled) {
                WallpaperScenes.photoCrop(photoBitmap.width, photoBitmap.height, w, h, timeMs, animate, crop)
                val bw = photoBitmap.width.toFloat()
                val bh = photoBitmap.height.toFloat()
                val sl = crop.left * bw
                val st = crop.top * bh
                val sw = (crop.right * bw - sl).coerceAtLeast(1e-4f)
                val sh = (crop.bottom * bh - st).coerceAtLeast(1e-4f)
                val sx = w / sw
                val sy = h / sh
                photoMatrix.reset()
                photoMatrix.setScale(sx, sy)
                photoMatrix.postTranslate(-sl * sx, -st * sy)
                canvas.save()
                canvas.clipRect(0f, 0f, w.toFloat(), h.toFloat())
                canvas.drawBitmap(photoBitmap, photoMatrix, photoPaint)
                canvas.restore()
                canvas.drawColor(if (sp.palette.dark) SCRIM_DARK else SCRIM_LIGHT)
                return
            }

            // Theme path, also the fallback while a photo is missing or decoding.
            ensureScratchLocked()
            val sCanvas = scratchCanvas ?: return
            val sBitmap = scratch ?: return
            if (sBitmap.isRecycled) return
            WallpaperScenes.compose(sp.style, sp.palette, timeMs, sp.live, animate, frame)
            drawThemeLocked(sCanvas, sp)
            dstRect.set(0f, 0f, w.toFloat(), h.toFloat())
            canvas.drawBitmap(sBitmap, null, dstRect, blitPaint)
            if (sp.live && sp.style == LiveStyle.GRID) {
                drawGridLocked(canvas, sp, w, h, timeMs, animate)
            }
        }
    }

    /** Drops the decoded photo (and cancels pending decodes) while keeping the worker alive. */
    fun clearPhoto() {
        synchronized(lock) {
            if (released) return
            photoGeneration++
            requestedKey = null
            recyclePhotoLocked()
        }
    }

    /** Stops the decode worker and frees every bitmap. Idempotent. */
    fun release() {
        var shutdown: java.util.concurrent.ExecutorService? = null
        synchronized(lock) {
            if (released) return
            released = true
            spec = null
            targetW = 0
            targetH = 0
            photoGeneration++
            requestedKey = null
            recyclePhotoLocked()
            scratch?.let { if (!it.isRecycled) it.recycle() }
            scratch = null
            scratchCanvas = null
            scratchW = 0
            scratchH = 0
            scratchScale = 0
            scratchTargetW = 0
            scratchTargetH = 0
            baseShader = null
            glowFilters.fill(null)
            glowFilterValid.fill(false)
            sheenShader = null
            sheenShaderValid = false
            gridPoints = null
            gridBuckets = null
            gridBucketCounts = IntArray(0)
            gridDotCount = 0
            gridKeyW = 0
            gridKeyH = 0
            gridKeySpacing = 0f
            gridKeyDensity = 0f
            shutdown = executor
        }
        onPhotoReady = null
        try {
            shutdown?.shutdownNow()
        } catch (_: Throwable) {
        }
    }

    // ---- theme ----

    private fun ensureScratchLocked() {
        val w = targetW
        val h = targetH
        if (w <= 0 || h <= 0) return
        val longest = max(w, h)
        val scale = ((longest + SCRATCH_MAX_DIM - 1) / SCRATCH_MAX_DIM).coerceAtLeast(1)
        val sw = (w / scale).coerceAtLeast(1)
        val sh = (h / scale).coerceAtLeast(1)
        if (scratch != null && scratchTargetW == w && scratchTargetH == h &&
            scratchScale == scale && scratchW == sw && scratchH == sh
        ) return
        scratch?.let { if (!it.isRecycled) it.recycle() }
        val bitmap = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        scratch = bitmap
        scratchCanvas = Canvas(bitmap)
        scratchW = sw
        scratchH = sh
        scratchScale = scale
        scratchTargetW = w
        scratchTargetH = h
        baseShader = null
    }

    private fun drawThemeLocked(canvas: Canvas, sp: WallpaperSpec) {
        val sw = scratchW
        val sh = scratchH
        val swF = sw.toFloat()
        val shF = sh.toFloat()

        // Base gradient bg -> code, diagonal across the scratch.
        val start = frame.baseStart
        val end = frame.baseEnd
        if (baseShader == null || baseShaderW != sw || baseShaderH != sh ||
            baseShaderStart != start || baseShaderEnd != end
        ) {
            baseShader = LinearGradient(0f, 0f, swF, shF, start, end, Shader.TileMode.CLAMP)
            baseShaderW = sw
            baseShaderH = sh
            baseShaderStart = start
            baseShaderEnd = end
        }
        basePaint.shader = baseShader
        canvas.drawRect(0f, 0f, swF, shF, basePaint)

        // Three radial glows: one cached unit radial mask tinted per glow with SRC_IN.
        for (i in 0 until 3) {
            val color = frame.glowColor[i]
            if ((color ushr 24) == 0) continue
            val radius = frame.glowRadius[i] * swF
            if (radius <= 0f) continue
            var filter = glowFilters[i]
            if (filter == null || !glowFilterValid[i] || glowFilterColors[i] != color) {
                filter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
                glowFilters[i] = filter
                glowFilterColors[i] = color
                glowFilterValid[i] = true
            }
            glowPaint.colorFilter = filter
            canvas.save()
            canvas.translate(frame.glowX[i] * swF, frame.glowY[i] * shF)
            canvas.scale(radius, radius)
            canvas.drawCircle(0f, 0f, 1f, glowPaint)
            canvas.restore()
        }

        // Sheen: one soft accent band rotated around the scratch centre.
        if (sp.live && sp.style == LiveStyle.SHEEN && frame.sheenAlpha > 0f) {
            val accent = sp.palette.accent
            if (sheenShader == null || !sheenShaderValid || sheenShaderAccent != accent) {
                val rgb = accent and 0x00FFFFFF
                val peak = 0xFF000000.toInt() or rgb
                sheenShader = LinearGradient(
                    -1f, 0f, 1f, 0f,
                    intArrayOf(rgb, peak, rgb),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                sheenShaderAccent = accent
                sheenShaderValid = true
            }
            // ThemeFrame.sheenAlpha is already scaled to its legacy 0x1A peak as a 0..1 alpha.
            val alpha = (frame.sheenAlpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            val halfWidth = frame.sheenHalfWidth.coerceAtLeast(0f) * swF
            if (alpha > 0 && halfWidth > 0f) {
                sheenPaint.shader = sheenShader
                sheenPaint.alpha = alpha
                canvas.save()
                canvas.rotate(frame.sheenAngleDeg, swF * 0.5f, shF * 0.5f)
                canvas.translate(frame.sheenCenterX * swF, 0f)
                canvas.scale(halfWidth, 1f)
                canvas.drawRect(-1f, -shF * 2f, 1f, shF * 3f, sheenPaint)
                canvas.restore()
                sheenPaint.alpha = 255
            }
        }
    }

    // ---- grid ----

    private fun clearGridLocked() {
        gridPoints = null
        gridBuckets = null
        gridBucketCounts = IntArray(0)
        gridDotCount = 0
        gridKeyW = 0
        gridKeyH = 0
        gridKeySpacing = 0f
    }

    private fun ensureGridLocked(w: Int, h: Int, spacing: Float) {
        if (gridPoints != null && gridKeyW == w && gridKeyH == h &&
            gridKeyDensity == density && gridKeySpacing == spacing
        ) return
        val cols = ArrayList<Float>()
        var x = spacing * 0.5f
        while (x < w) {
            cols.add(x)
            x += spacing
        }
        val rows = ArrayList<Float>()
        var y = spacing * 0.5f
        while (y < h) {
            rows.add(y)
            y += spacing
        }
        val count = cols.size * rows.size
        val points = FloatArray(count * 2)
        var k = 0
        for (yy in rows) {
            for (xx in cols) {
                points[k++] = xx
                points[k++] = yy
            }
        }
        gridPoints = points
        gridBuckets = null
        gridBucketCounts = IntArray(GRID_BUCKETS)
        gridDotCount = count
        gridKeyW = w
        gridKeyH = h
        gridKeyDensity = density
        gridKeySpacing = spacing
    }

    private fun drawGridLocked(canvas: Canvas, sp: WallpaperSpec, w: Int, h: Int, timeMs: Long, animate: Boolean) {
        val spacing = GRID_SPACING_DP * density
        if (!(spacing > 0f)) return
        ensureGridLocked(w, h, spacing)
        val n = gridDotCount
        if (n <= 0) return
        val points = gridPoints ?: return
        gridPaint.strokeWidth = GRID_RADIUS_DP * density * 2f
        val rgb = sp.palette.stroke and 0x00FFFFFF
        val base = WallpaperScenes.GRID_BASE_ALPHA

        if (!animate) {
            val alpha = (base * 255f).roundToInt().coerceIn(0, 255)
            if (alpha <= 0) return
            gridPaint.color = (alpha shl 24) or rgb
            canvas.drawPoints(points, 0, n * 2, gridPaint)
            return
        }

        val buckets = gridBuckets ?: Array(GRID_BUCKETS) { FloatArray(n * 2) }.also { gridBuckets = it }
        val counts = if (gridBucketCounts.size == GRID_BUCKETS) gridBucketCounts else IntArray(GRID_BUCKETS).also { gridBucketCounts = it }
        counts.fill(0)
        val t = (((timeMs / 1000.0) % GRID_PERIOD_S) + GRID_PERIOD_S) % GRID_PERIOD_S
        val timePhase = TWO_PI * (t / GRID_PERIOD_S)
        val invLambda = TWO_PI / (GRID_LAMBDA_FRACTION * w.toDouble())
        var i = 0
        while (i < n * 2) {
            val px = points[i]
            val py = points[i + 1]
            i += 2
            val phase = timePhase - (px.toDouble() + py.toDouble()) * invLambda
            val a = (base + GRID_WAVE_SPAN * (0.5 + 0.5 * sin(phase))).toFloat()
                .coerceIn(base, base + GRID_WAVE_SPAN)
            val rel = ((a - base) / GRID_WAVE_SPAN).coerceIn(0f, 1f)
            val bucket = (rel * (GRID_BUCKETS - 1) + 0.5f).toInt().coerceIn(0, GRID_BUCKETS - 1)
            val at = counts[bucket]
            val dst = buckets[bucket]
            dst[at * 2] = px
            dst[at * 2 + 1] = py
            counts[bucket] = at + 1
        }
        for (b in 0 until GRID_BUCKETS) {
            val count = counts[b]
            if (count == 0) continue
            val a = base + GRID_WAVE_SPAN * b / (GRID_BUCKETS - 1).toFloat()
            val alpha = (a * 255f).roundToInt().coerceIn(0, 255)
            gridPaint.color = (alpha shl 24) or rgb
            canvas.drawPoints(buckets[b], 0, count * 2, gridPaint)
        }
    }

    // ---- photo ----

    private fun submitDecode(generation: Long, path: String, targetMax: Int) {
        val task = Runnable {
            val current = synchronized(lock) { !released && generation == photoGeneration }
            if (!current) return@Runnable
            val decoded = decodePhoto(path, targetMax)
            var changed = false
            synchronized(lock) {
                if (released || generation != photoGeneration) {
                    if (decoded != null && !decoded.isRecycled) decoded.recycle()
                } else {
                    if (decoded != null) {
                        val old = photo
                        photo = decoded
                        if (old != null && old !== decoded && !old.isRecycled) old.recycle()
                        changed = true
                    } else {
                        // Failed/corrupt/missing file: drop any previous bitmap so hosts fall back
                        // to the theme instead of showing a stale photo indefinitely.
                        recyclePhotoLocked()
                        requestedKey = null
                        changed = true
                    }
                }
            }
            if (changed) {
                val cb = onPhotoReady
                if (cb != null) cb()
            }
        }
        try {
            executor.execute(task)
        } catch (_: Throwable) {
            // Executor shut down concurrently with release.
        }
    }

    private fun photoSampleSize(longest: Int, targetMax: Int): Int {
        var sample = 1
        while (longest / sample > MAX_PHOTO_DIM) sample = sample shl 1
        while ((longest / (sample shl 1)) >= targetMax && (longest / (sample shl 1)) >= 1) sample = sample shl 1
        return sample
    }

    private fun decodePhoto(path: String, targetMax: Int): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        try {
            val source = ImageDecoder.createSource(file)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
                decoder.setTargetSampleSize(photoSampleSize(longest, targetMax))
            }
        } catch (_: Throwable) {
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val ow = bounds.outWidth
            val oh = bounds.outHeight
            if (ow <= 0 || oh <= 0) return null
            val sample = photoSampleSize(max(ow, oh), targetMax)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(path, options)
        } catch (_: Throwable) {
            null
        }
    }

    private fun recyclePhotoLocked() {
        photo?.let { if (!it.isRecycled) it.recycle() }
        photo = null
    }

    private companion object {
        const val SCRATCH_MAX_DIM = 640
        const val MIN_PHOTO_TARGET = 1024
        const val MAX_PHOTO_DIM = 2560
        const val GRID_BUCKETS = 12
        const val GRID_SPACING_DP = 32f
        const val GRID_RADIUS_DP = 1.2f
        const val GRID_WAVE_SPAN = 0.06f
        const val GRID_PERIOD_S = 12.0
        const val GRID_LAMBDA_FRACTION = 0.9
        const val TWO_PI = 2.0 * Math.PI
        const val SCRIM_DARK = 0x33000000
        const val SCRIM_LIGHT = 0x26FFFFFF
    }
}
