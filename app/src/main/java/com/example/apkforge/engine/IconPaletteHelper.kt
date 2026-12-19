package com.example.apkforge.engine

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Android UI/Bitmap utilities for:
 * - Extracting the source app's launcher icon (supporting adaptive vectors + raster icons)
 * - Quantizing dominant/vibrant colors from the original icon for one-tap palette suggestions
 * - Rendering the live Clone Options icon preview (Shape + Look + HSV Tint + Background Color)
 * - WCAG contrast & HSV <-> Hex conversions
 */
object IconPaletteHelper {

    fun decodeBitmapFromBytes(bytes: ByteArray?, targetSizePx: Int = 192): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (isUniformSolidColor(bmp)) {
            bmp.recycle()
            return null
        }
        val scaled = if (bmp.width == targetSizePx && bmp.height == targetSizePx) bmp
        else Bitmap.createScaledBitmap(bmp, targetSizePx, targetSizePx, true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    @Suppress("DEPRECATION")
    fun extractSourceIconBitmap(
        context: Context,
        apkFile: File,
        targetSizePx: Int = 192,
        preExtractedIconBytes: ByteArray? = null
    ): Bitmap? {
        decodeBitmapFromBytes(preExtractedIconBytes, targetSizePx)?.let { return it }
        if (!apkFile.exists() || apkFile.length() == 0L) return null
        val pm = context.packageManager

        // 1. Fast scan ZIP entries for raster ic_launcher icon (avoids 500ms+ PackageManager APK asset parse)
        val zipRaster = runCatching {
            ZipCompat.openZip(apkFile).use { zip ->
                val candidates = zip.entries.toList()
                    .filter { !it.isDirectory }
                    .filter {
                        val low = it.name.lowercase(Locale.US)
                        (low.endsWith(".png") && !low.endsWith(".9.png") || low.endsWith(".webp")) &&
                            (low.startsWith("res/mipmap") || low.startsWith("res/drawable")) &&
                            (low.contains("ic_launcher") || low.contains("icon"))
                    }
                    .sortedByDescending { entry ->
                        val low = entry.name.lowercase(Locale.US)
                        var score = 0
                        if (low.contains("ic_launcher") && !low.contains("round")) score += 100
                        if (low.contains("xxxhdpi")) score += 60
                        else if (low.contains("xxhdpi")) score += 50
                        else if (low.contains("xhdpi")) score += 40
                        else if (low.contains("hdpi")) score += 30
                        else if (low.contains("mdpi")) score += 20
                        score
                    }

                for (entry in candidates) {
                    val bytes = zip.getInputStream(entry).use { ZipSafety.readBytesBounded(it, 2 * 1024 * 1024) }
                    val bmp = decodeBitmapFromBytes(bytes, targetSizePx)
                    if (bmp != null) return@use bmp
                }
                null
            }
        }.getOrNull()
        if (zipRaster != null) return zipRaster

        // 2. Fallback: Android PackageManager resource resolution (handles XML adaptive-icon & vectors cleanly)
        return runCatching {
            val flags = PackageManager.GET_META_DATA
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            }
            val appInfo = info?.applicationInfo ?: return@runCatching null
            appInfo.sourceDir = apkFile.absolutePath
            appInfo.publicSourceDir = apkFile.absolutePath
            val drawable = appInfo.loadIcon(pm)
            drawableToBitmap(drawable, targetSizePx)
        }.getOrNull()
    }

    private fun drawableToBitmap(drawable: Drawable?, sizePx: Int): Bitmap? {
        if (drawable == null) return null
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val b = drawable.bitmap
            return if (b.width == sizePx && b.height == sizePx) b.copy(Bitmap.Config.ARGB_8888, false)
            else Bitmap.createScaledBitmap(b, sizePx, sizePx, true)
        }
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && drawable is AdaptiveIconDrawable) {
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
        } else {
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
        }
        return out
    }

    private fun isUniformSolidColor(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 4 || h < 4) return true
        val first = bitmap.getPixel(w / 2, h / 2)
        var diffs = 0
        for (y in 0 until h step (h / 6).coerceAtLeast(1)) {
            for (x in 0 until w step (w / 6).coerceAtLeast(1)) {
                if (bitmap.getPixel(x, y) != first) diffs++
                if (diffs >= 3) return false
            }
        }
        return true
    }

    fun extractSuggestedColors(bitmap: Bitmap?, maxColors: Int = 5): List<String> {
        val defaults = listOf("#22D3EE", "#FBBF24", "#A855F7", "#34D399", "#FB7185")
        if (bitmap == null) return defaults

        val small = Bitmap.createScaledBitmap(bitmap, 48, 48, true)
        val pixels = IntArray(48 * 48)
        small.getPixels(pixels, 0, 48, 0, 0, 48, 48)
        if (small !== bitmap) small.recycle()

        val hsv = FloatArray(3)
        // Quantize Hue into 18 buckets (20 deg each) weighted by saturation & non-extreme lightness
        val bucketCounts = HashMap<Int, MutableList<Int>>()
        for (px in pixels) {
            if (Color.alpha(px) < 120) continue
            Color.colorToHSV(px, hsv)
            if (hsv[2] < 0.14f) continue // skip near-black shadows
            if (hsv[1] < 0.15f && hsv[2] > 0.90f) continue // skip pure white highlights
            val hBucket = ((hsv[0] / 20f).toInt().coerceIn(0, 17))
            val sBucket = if (hsv[1] > 0.55f) 1 else 0
            val key = hBucket * 2 + sBucket
            bucketCounts.getOrPut(key) { mutableListOf() }.add(px)
        }

        val ranked = bucketCounts.entries
            .sortedByDescending { (_, list) ->
                val sample = list.first()
                Color.colorToHSV(sample, hsv)
                list.size * (0.4f + hsv[1])
            }
            .mapNotNull { (_, list) ->
                var rSum = 0L
                var gSum = 0L
                var bSum = 0L
                for (px in list) {
                    rSum += Color.red(px)
                    gSum += Color.green(px)
                    bSum += Color.blue(px)
                }
                val n = list.size
                val avg = Color.rgb((rSum / n).toInt(), (gSum / n).toInt(), (bSum / n).toInt())
                argbToHex(avg)
            }

        val distinct = mutableListOf<String>()
        for (hex in ranked) {
            val argb = parseHexOrNull(hex) ?: continue
            val tooClose = distinct.any { existing ->
                val eArgb = parseHexOrNull(existing) ?: return@any false
                abs(Color.red(argb) - Color.red(eArgb)) +
                    abs(Color.green(argb) - Color.green(eArgb)) +
                    abs(Color.blue(argb) - Color.blue(eArgb)) < 55
            }
            if (!tooClose) {
                distinct.add(hex)
                if (distinct.size >= maxColors) break
            }
        }
        return if (distinct.isNotEmpty()) distinct else defaults
    }

    fun renderLiveCloneIconBitmap(
        sourceBitmap: Bitmap?,
        customBitmap: Bitmap?,
        mode: IconLookMode,
        shape: IconShape,
        accentArgb: Int,
        tintIntensity: Float,
        backgroundArgb: Int?,
        sizePx: Int = 192
    ): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val flags = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val outPixels = IntArray(sizePx * sizePx) { idx ->
            if (backgroundArgb != null) (0xFF000000.toInt()) or (backgroundArgb and 0x00FFFFFF)
            else 0
        }

        val baseBitmap = if (mode == IconLookMode.CUSTOM_IMAGE && customBitmap != null) {
            customBitmap
        } else {
            sourceBitmap
        }

        if (baseBitmap != null) {
            val scale = if (mode == IconLookMode.CUSTOM_IMAGE && customBitmap != null) {
                max(sizePx.toFloat() / baseBitmap.width, sizePx.toFloat() / baseBitmap.height)
            } else {
                min(sizePx.toFloat() / baseBitmap.width, sizePx.toFloat() / baseBitmap.height)
            }
            val dw = (baseBitmap.width * scale).toInt().coerceAtLeast(1)
            val dh = (baseBitmap.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (dw == baseBitmap.width && dh == baseBitmap.height) baseBitmap
            else Bitmap.createScaledBitmap(baseBitmap, dw, dh, true)
            val srcPixels = IntArray(dw * dh)
            scaled.getPixels(srcPixels, 0, dw, 0, 0, dw, dh)
            if (scaled !== baseBitmap) scaled.recycle()

            val offX = (sizePx - dw) / 2
            val offY = (sizePx - dh) / 2
            for (sy in 0 until dh) {
                val dy = offY + sy
                if (dy !in 0 until sizePx) continue
                for (sx in 0 until dw) {
                    val dx = offX + sx
                    if (dx !in 0 until sizePx) continue
                    val src = srcPixels[sy * dw + sx]
                    val sa = (src ushr 24) and 0xFF
                    if (sa == 0) continue
                    val dstIdx = dy * sizePx + dx
                    if (sa == 255) {
                        outPixels[dstIdx] = src
                    } else {
                        val dst = outPixels[dstIdx]
                        val da = (dst ushr 24) and 0xFF
                        if (da == 0) {
                            outPixels[dstIdx] = src
                        } else {
                            val invSa = 255 - sa
                            val sr = (src ushr 16) and 0xFF
                            val sg = (src ushr 8) and 0xFF
                            val sb = src and 0xFF
                            val dr = (dst ushr 16) and 0xFF
                            val dg = (dst ushr 8) and 0xFF
                            val db = dst and 0xFF
                            val outA = (sa + (da * invSa) / 255).coerceIn(0, 255)
                            val outR = ((sr * sa + dr * invSa) / 255).coerceIn(0, 255)
                            val outG = ((sg * sa + dg * invSa) / 255).coerceIn(0, 255)
                            val outB = ((sb * sa + db * invSa) / 255).coerceIn(0, 255)
                            outPixels[dstIdx] = (outA shl 24) or (outR shl 16) or (outG shl 8) or outB
                        }
                    }
                }
            }
        } else if (backgroundArgb == null) {
            outPixels.fill(0xFF141B2D.toInt())
        }
        out.setPixels(outPixels, 0, sizePx, 0, 0, sizePx, sizePx)

        // Apply look transformation
        when (mode) {
            IconLookMode.NONE, IconLookMode.CUSTOM_IMAGE -> Unit
            IconLookMode.SAFE_ZONE_BADGE -> {
                val minDim = sizePx.toFloat()
                val safeMargin = minDim * 0.16f
                val badgeRadius = minDim * 0.135f
                val cx = minDim - safeMargin - badgeRadius * 0.55f
                val cy = minDim - safeMargin - badgeRadius * 0.55f
                val lum = AndroidIconRasterizer.relativeLuminance(accentArgb)
                val haloColor = if (lum > 0.55f) 0xFF080C1E.toInt() else 0xFFF8FAFC.toInt()
                val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = haloColor }
                val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = (badgeRadius * 0.14f).coerceAtLeast(1f)
                    color = if (lum > 0.55f) 0xCC000000.toInt() else 0xCCFFFFFF.toInt()
                }
                val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = (0xFF000000.toInt()) or (accentArgb and 0x00FFFFFF)
                }
                canvas.drawCircle(cx, cy, badgeRadius * 1.20f, outerPaint)
                canvas.drawCircle(cx, cy, badgeRadius * 0.90f, innerPaint)
                canvas.drawCircle(cx, cy, badgeRadius * 0.90f, rimPaint)
            }
            IconLookMode.TINT_RECOLOR -> {
                val pixels = IntArray(sizePx * sizePx)
                out.getPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
                IconColorizer.recolorPixelsInPlace(
                    argbPixels = pixels,
                    targetArgb = accentArgb,
                    intensity = tintIntensity.coerceIn(0.15f, 1.0f)
                )
                out.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            }
        }

        if (shape == IconShape.ORIGINAL) return out
        val masked = AndroidIconRasterizer.applyShapeMask(out, shape)
        out.recycle()
        return masked
    }

    fun hsvToArgb(hue: Float, saturation: Float, value: Float): Int {
        return Color.HSVToColor(
            0xFF,
            floatArrayOf(
                hue.coerceIn(0f, 360f),
                saturation.coerceIn(0f, 1f),
                value.coerceIn(0f, 1f)
            )
        )
    }

    fun argbToHsv(argb: Int): Triple<Float, Float, Float> {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        return Triple(hsv[0], hsv[1], hsv[2])
    }

    fun argbToHex(argb: Int): String {
        return String.format(Locale.US, "#%06X", argb and 0x00FFFFFF)
    }

    fun parseHexOrNull(raw: String?): Int? {
        val clean = raw?.trim()?.removePrefix("#")?.uppercase(Locale.US) ?: return null
        if (clean.length != 6 || !clean.all { it in '0'..'9' || it in 'A'..'F' }) return null
        return runCatching { (0xFF000000L or clean.toLong(16)).toInt() }.getOrNull()
    }

    fun contrastRatio(fgArgb: Int, bgArgb: Int): Float {
        val l1 = linearRelativeLuminance(fgArgb)
        val l2 = linearRelativeLuminance(bgArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    private fun linearRelativeLuminance(argb: Int): Float {
        fun ch(c: Int): Float {
            val s = c / 255f
            return if (s <= 0.03928f) s / 12.92f else Math.pow(((s + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        }
        val r = ch((argb ushr 16) and 0xFF)
        val g = ch((argb ushr 8) and 0xFF)
        val b = ch(argb and 0xFF)
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}
