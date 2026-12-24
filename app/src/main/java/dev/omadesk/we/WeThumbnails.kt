package dev.omadesk.we

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream

/** Metadata produced next to a generated thumbnail. */
data class WeThumbMeta(
    /** Name of the written thumbnail relative to the wallpaper directory (for example "thumb.jpg"). */
    val previewRel: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
)

/**
 * Android-side thumbnail/metadata helper for imported video and GIF wallpapers. Every failure
 * (corrupt file, unsupported codec, no frame, full disk) is swallowed and reported as null: a
 * missing thumbnail must never fail an import. Blocking: call from a background thread.
 */
object WeThumbnails {
    const val WIDTH = 640
    const val HEIGHT = 400
    private const val JPEG_QUALITY = 85
    private const val FRAME_BOX_WIDTH = WIDTH * 2
    private const val FRAME_BOX_HEIGHT = HEIGHT * 2
    private const val MAX_SOURCE_PIXELS = 64L * 1024 * 1024
    private const val MAX_DECODED_EDGE = 2048
    private const val MAX_DECODED_PIXELS = 8L * 1024 * 1024

    /**
     * Writes a 640x400 centre-cropped JPEG thumbnail of [videoOrGif] to [dest] and returns its
     * relative name plus best-effort duration/dimension metadata. Returns null on any failure;
     * never throws.
     */
    fun generate(videoOrGif: File, type: WeType, dest: File): WeThumbMeta? = try {
        when (type) {
            WeType.VIDEO -> video(videoOrGif, dest)
            WeType.GIF -> gif(videoOrGif, dest)
            WeType.UNSUPPORTED -> null
        }
    } catch (_: Throwable) {
        null
    }

    private fun video(src: File, dest: File): WeThumbMeta? {
        if (!src.isFile || src.length() <= 0L) return null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(src.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            var width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            var height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (rotation % 180 != 0) {
                val swap = width
                width = height
                height = swap
            }
            val frame = frameAt(retriever, frameTimeUs(durationMs)) ?: return null
            return try {
                if (writeJpeg(frame, rotation, dest)) {
                    WeThumbMeta(dest.name, durationMs, width, height)
                } else {
                    null
                }
            } finally {
                if (!frame.isRecycled) frame.recycle()
            }
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    /** Representative frame time: 10% of the clip clamped to [0.5 s, 5 s], in microseconds. */
    private fun frameTimeUs(durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val ms = (durationMs / 10L).coerceIn(500L, 5_000L).coerceAtMost(durationMs)
        return ms * 1_000L
    }

    private fun frameAt(retriever: MediaMetadataRetriever, timeUs: Long): Bitmap? {
        // Always use the scaled decoder: an unscaled 4K/8K frame can allocate tens of MB just
        // for a 640x400 thumbnail. Retry at t=0 when the chosen timestamp has no sync frame.
        for (t in longArrayOf(timeUs, 0L)) {
            try {
                retriever.getScaledFrameAtTime(
                    t,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    FRAME_BOX_WIDTH,
                    FRAME_BOX_HEIGHT,
                )?.let { return it }
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun gif(src: File, dest: File): WeThumbMeta? {
        if (!src.isFile || src.length() <= 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        if (width.toLong() * height > MAX_SOURCE_PIXELS) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(width, height)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val frame = BitmapFactory.decodeFile(src.absolutePath, options) ?: return null
        return try {
            if (writeJpeg(frame, 0, dest)) WeThumbMeta(dest.name, 0L, width, height) else null
        } finally {
            if (!frame.isRecycled) frame.recycle()
        }
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / sample > MAX_DECODED_EDGE ||
            (width.toLong() / sample) * (height.toLong() / sample) > MAX_DECODED_PIXELS
        ) {
            sample *= 2
        }
        return sample
    }

    /**
     * Rotates for display, centre-crops to [WIDTH]x[HEIGHT] and writes a JPEG through a temp file
     * so a failed write never leaves a half thumbnail behind.
     */
    private fun writeJpeg(src: Bitmap, rotationDegrees: Int, dest: File): Boolean {
        if (src.width <= 0 || src.height <= 0) return false
        val parent = dest.absoluteFile.parentFile ?: return false
        val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val tmp = File(parent, dest.name + ".tmp")
        try {
            val canvas = Canvas(out)
            canvas.drawColor(Color.BLACK)
            val rotation = ((rotationDegrees % 360) + 360) % 360
            val rotatedW = if (rotation % 180 == 0) src.width else src.height
            val rotatedH = if (rotation % 180 == 0) src.height else src.width
            val matrix = Matrix()
            matrix.postRotate(rotation.toFloat(), src.width / 2f, src.height / 2f)
            matrix.postTranslate((rotatedW - src.width) / 2f, (rotatedH - src.height) / 2f)
            val scale = maxOf(WIDTH.toFloat() / rotatedW, HEIGHT.toFloat() / rotatedH)
            val cropW = WIDTH / scale
            val cropH = HEIGHT / scale
            matrix.postTranslate(-(rotatedW - cropW) / 2f, -(rotatedH - cropH) / 2f)
            matrix.postScale(scale, scale)
            canvas.drawBitmap(src, matrix, Paint(Paint.FILTER_BITMAP_FLAG))

            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false
            FileOutputStream(tmp).use { stream ->
                if (!out.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) return false
                stream.flush()
            }
            if (tmp.length() <= 0L || tmp.length() > WeLimits.MAX_THUMB_BYTES) return false
            if (dest.exists() && !dest.delete()) return false
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return dest.isFile && dest.length() > 0L
        } catch (_: Throwable) {
            return false
        } finally {
            try {
                if (tmp.exists()) tmp.delete()
            } catch (_: Throwable) {
            }
            if (!out.isRecycled) out.recycle()
        }
    }
}
