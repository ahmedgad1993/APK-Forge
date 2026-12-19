package com.example.apkforge.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Android Bitmap implementation of IconRasterizer for raster PNG / WebP launcher icons.
 * Supports HSV hue/tint recoloring with intensity control, adaptive safe-zone badges with
 * contrast-aware halos, custom gallery icon replacement, and baked icon shape masks
 * (Circle, Squircle, Rounded Square).
 */
class AndroidIconRasterizer : IconRasterizer {

    override fun transformIcon(
        rawBytes: ByteArray,
        entryName: String,
        mode: IconLookMode,
        colorArgb: Int,
        tintIntensity: Float,
        shape: IconShape
    ): ByteArray? {
        if (mode == IconLookMode.NONE && shape == IconShape.ORIGINAL) return null
        return try {
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            val mutable = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()

            applyModeToBitmap(mutable, mode, colorArgb, tintIntensity)
            val finalBmp = if (shape != IconShape.ORIGINAL) {
                val masked = applyShapeMask(mutable, shape)
                mutable.recycle()
                masked
            } else {
                mutable
            }

            encodeBitmap(finalBmp, entryName)
        } catch (_: Throwable) {
            null
        }
    }

    override fun renderCustomIcon(
        customImageBytes: ByteArray,
        entryName: String,
        origEntryBytes: ByteArray?,
        shape: IconShape
    ): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(customImageBytes, 0, customImageBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val (targetW, targetH) = resolveTargetDimensions(entryName, origEntryBytes)
            val maxDecodeDim = maxOf(targetW, targetH).coerceAtLeast(192)
            var sampleSize = 1
            while ((bounds.outWidth / sampleSize) > maxDecodeDim * 2 ||
                (bounds.outHeight / sampleSize) > maxDecodeDim * 2
            ) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val src = BitmapFactory.decodeByteArray(customImageBytes, 0, customImageBytes.size, decodeOpts)
                ?: return null
            val effectiveShape = when {
                shape != IconShape.ORIGINAL -> shape
                entryName.contains("round", ignoreCase = true) -> IconShape.CIRCLE
                else -> IconShape.ORIGINAL
            }

            val output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val scale = maxOf(targetW.toFloat() / src.width.toFloat(), targetH.toFloat() / src.height.toFloat())
            val drawnW = src.width * scale
            val drawnH = src.height * scale
            val left = (targetW - drawnW) / 2f
            val top = (targetH - drawnH) / 2f
            val dstRect = RectF(left, top, left + drawnW, top + drawnH)

            if (effectiveShape != IconShape.ORIGINAL) {
                val clipPath = buildShapePath(targetW.toFloat(), targetH.toFloat(), effectiveShape)
                canvas.save()
                canvas.clipPath(clipPath)
                canvas.drawBitmap(src, null, dstRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                canvas.restore()
            } else {
                canvas.drawBitmap(src, null, dstRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }

            src.recycle()
            encodeBitmap(output, entryName)
        } catch (_: Throwable) {
            null
        }
    }

    override fun bakeShapedIcon(
        foregroundBytes: ByteArray?,
        backgroundBytes: ByteArray?,
        backgroundColorArgb: Int?,
        mode: IconLookMode,
        accentColorArgb: Int,
        tintIntensity: Float,
        shape: IconShape,
        targetSizePx: Int,
        customImageBytes: ByteArray?
    ): ByteArray? {
        val size = targetSizePx.coerceIn(48, 512)
        return try {
            val composite = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(composite)
            val paintFlags = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            // 1. Background layer (solid color -> background bitmap -> dark slate fallback)
            val bgDecoded = backgroundBytes?.let {
                BitmapFactory.decodeByteArray(it, 0, it.size)
            }
            if (backgroundColorArgb != null) {
                composite.eraseColor((0xFF000000.toInt()) or (backgroundColorArgb and 0x00FFFFFF))
            } else if (bgDecoded != null) {
                canvas.drawBitmap(bgDecoded, null, RectF(0f, 0f, size.toFloat(), size.toFloat()), paintFlags)
            } else if (customImageBytes == null) {
                composite.eraseColor(0xFF141B2D.toInt())
            }
            bgDecoded?.recycle()

            // 2. Foreground or custom image layer
            if (customImageBytes != null) {
                val src = BitmapFactory.decodeByteArray(customImageBytes, 0, customImageBytes.size)
                if (src != null) {
                    val scale = maxOf(size.toFloat() / src.width, size.toFloat() / src.height)
                    val dw = src.width * scale
                    val dh = src.height * scale
                    val rect = RectF((size - dw) / 2f, (size - dh) / 2f, (size + dw) / 2f, (size + dh) / 2f)
                    canvas.drawBitmap(src, null, rect, paintFlags)
                    src.recycle()
                }
            } else if (foregroundBytes != null) {
                val fg = BitmapFactory.decodeByteArray(foregroundBytes, 0, foregroundBytes.size)
                if (fg != null) {
                    val scale = minOf(size.toFloat() / fg.width, size.toFloat() / fg.height)
                    val dw = fg.width * scale
                    val dh = fg.height * scale
                    val rect = RectF((size - dw) / 2f, (size - dh) / 2f, (size + dw) / 2f, (size + dh) / 2f)
                    canvas.drawBitmap(fg, null, rect, paintFlags)
                    fg.recycle()
                }
            }

            // 3. Tint or Badge overlay
            applyModeToBitmap(composite, mode, accentColorArgb, tintIntensity)

            // 4. Mask to target geometric shape with genuine transparent corners
            val shaped = if (shape != IconShape.ORIGINAL) {
                val masked = applyShapeMask(composite, shape)
                composite.recycle()
                masked
            } else {
                composite
            }

            encodeBitmap(shaped, "baked.png")
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyModeToBitmap(
        mutable: Bitmap,
        mode: IconLookMode,
        colorArgb: Int,
        tintIntensity: Float
    ) {
        val w = mutable.width.toFloat()
        val h = mutable.height.toFloat()
        val minDim = minOf(w, h)

        when (mode) {
            IconLookMode.NONE, IconLookMode.CUSTOM_IMAGE -> Unit
            IconLookMode.SAFE_ZONE_BADGE -> {
                val canvas = Canvas(mutable)
                val safeMargin = minDim * 0.16f
                val badgeRadius = (minDim * 0.135f).coerceAtLeast(4f)
                val cx = w - safeMargin - badgeRadius * 0.55f
                val cy = h - safeMargin - badgeRadius * 0.55f

                val lum = relativeLuminance(colorArgb)
                val haloColor = if (lum > 0.55f) 0xFF080C1E.toInt() else 0xFFF8FAFC.toInt()

                val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = haloColor
                }
                val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = (badgeRadius * 0.14f).coerceAtLeast(1f)
                    color = if (lum > 0.55f) 0xCC000000.toInt() else 0xCCFFFFFF.toInt()
                }
                val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = (0xFF000000.toInt()) or (colorArgb and 0x00FFFFFF)
                }
                canvas.drawCircle(cx, cy, badgeRadius * 1.20f, outerPaint)
                canvas.drawCircle(cx, cy, badgeRadius * 0.90f, innerPaint)
                canvas.drawCircle(cx, cy, badgeRadius * 0.90f, rimPaint)
            }
            IconLookMode.TINT_RECOLOR -> {
                val width = mutable.width
                val height = mutable.height
                val pixels = IntArray(width * height)
                mutable.getPixels(pixels, 0, width, 0, 0, width, height)
                IconColorizer.recolorPixelsInPlace(
                    argbPixels = pixels,
                    targetArgb = colorArgb,
                    intensity = tintIntensity.coerceIn(0.15f, 1.0f)
                )
                mutable.setPixels(pixels, 0, width, 0, 0, width, height)
            }
        }
    }

    private fun applyShapeMask(source: Bitmap, shape: IconShape): Bitmap {
        return Companion.applyShapeMask(source, shape)
    }

    private fun encodeBitmap(bmp: Bitmap, entryName: String): ByteArray {
        val baos = ByteArrayOutputStream()
        val format = if (entryName.endsWith(".webp", ignoreCase = true)) {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        } else {
            Bitmap.CompressFormat.PNG
        }
        bmp.compress(format, 95, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    private fun resolveTargetDimensions(entryName: String, origEntryBytes: ByteArray?): Pair<Int, Int> {
        if (origEntryBytes != null && origEntryBytes.isNotEmpty()) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(origEntryBytes, 0, origEntryBytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                return opts.outWidth.coerceIn(36, 512) to opts.outHeight.coerceIn(36, 512)
            }
        }
        val lower = entryName.lowercase()
        val dim = when {
            lower.contains("xxxhdpi") -> 192
            lower.contains("xxhdpi") -> 144
            lower.contains("xhdpi") -> 96
            lower.contains("hdpi") -> 72
            lower.contains("mdpi") -> 48
            lower.contains("ldpi") -> 36
            else -> 192
        }
        return dim to dim
    }

    companion object {
        fun buildShapePath(w: Float, h: Float, shape: IconShape): Path {
            return when (shape) {
                IconShape.ORIGINAL -> Path().apply { addRect(0f, 0f, w, h, Path.Direction.CW) }
                IconShape.CIRCLE -> Path().apply {
                    addOval(RectF(0f, 0f, w, h), Path.Direction.CW)
                }
                IconShape.ROUNDED_SQUARE -> Path().apply {
                    val r = minOf(w, h) * 0.22f
                    addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW)
                }
                IconShape.SQUIRCLE -> Path().apply {
                    // Smooth iOS/Samsung-style continuous superellipse (handles guarantee transparent corners)
                    val m = minOf(w, h) * 0.04f
                    val hw = w / 2f
                    val hh = h / 2f
                    val k = 0.08f
                    moveTo(hw, 0f)
                    cubicTo(w - w * k, 0f, w, h * k, w, hh)
                    cubicTo(w, h - h * k, w - w * k, h, hw, h)
                    cubicTo(w * k, h, 0f, h - h * k, 0f, hh)
                    cubicTo(0f, h * k, w * k, 0f, hw, 0f)
                    if (abs(m) < 0f) close()
                    close()
                }
            }
        }

        fun applyShapeMask(source: Bitmap, shape: IconShape): Bitmap {
            if (shape == IconShape.ORIGINAL) {
                return source.copy(Bitmap.Config.ARGB_8888, false)
            }
            val w = source.width
            val h = source.height
            val pixels = IntArray(w * h)
            source.getPixels(pixels, 0, w, 0, 0, w, h)

            val cx = w / 2f
            val cy = h / 2f
            val minDim = minOf(w, h).toFloat()
            val circleR = minOf(cx, cy) - 0.5f
            val cornerR = minDim * 0.22f
            val boxHx = cx - cornerR
            val boxHy = cy - cornerR
            val squircleHalfX = (cx - 0.5f).coerceAtLeast(1f)
            val squircleHalfY = (cy - 0.5f).coerceAtLeast(1f)

            for (y in 0 until h) {
                val py = y + 0.5f
                val dy = abs(py - cy)
                for (x in 0 until w) {
                    val idx = y * w + x
                    val origAlpha = (pixels[idx] ushr 24) and 0xFF
                    if (origAlpha == 0) continue
                    val px = x + 0.5f
                    val dx = abs(px - cx)

                    val signedDist = when (shape) {
                        IconShape.ORIGINAL -> -10f
                        IconShape.CIRCLE -> {
                            kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat() - circleR
                        }
                        IconShape.ROUNDED_SQUARE -> {
                            val qx = maxOf(dx - boxHx, 0f)
                            val qy = maxOf(dy - boxHy, 0f)
                            val outside = kotlin.math.hypot(qx.toDouble(), qy.toDouble()).toFloat()
                            val inside = minOf(maxOf(dx - boxHx, dy - boxHy), 0f)
                            outside + inside - (cornerR - 0.5f)
                        }
                        IconShape.SQUIRCLE -> {
                            val nx = (dx / squircleHalfX).toDouble()
                            val ny = (dy / squircleHalfY).toDouble()
                            val superNorm = Math.pow(Math.pow(nx, 4.2) + Math.pow(ny, 4.2), 1.0 / 4.2)
                            ((superNorm - 1.0) * (minDim * 0.5)).toFloat()
                        }
                    }

                    val coverage = when {
                        signedDist <= -0.5f -> 1f
                        signedDist >= 0.5f -> 0f
                        else -> (0.5f - signedDist).coerceIn(0f, 1f)
                    }
                    val newAlpha = ((origAlpha * coverage) + 0.5f).toInt().coerceIn(0, 255)
                    pixels[idx] = (newAlpha shl 24) or (pixels[idx] and 0x00FFFFFF)
                }
            }

            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.setPixels(pixels, 0, w, 0, 0, w, h)
            return out
        }

        fun relativeLuminance(argb: Int): Float = IconColorizer.relativeLuminance(argb)
    }
}
