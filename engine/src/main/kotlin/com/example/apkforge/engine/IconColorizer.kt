package com.example.apkforge.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM perceptual OKLCH icon recolorizer used as the single source of truth across:
 * - Live Clone Options preview
 * - Raster PNG/WebP icons (including round icons & adaptive layers)
 * - Vector drawables (fillColor, strokeColor, gradient start/center/endColor, item colors)
 * - Launcher-only ARSC @color overrides (never touching <monochrome>)
 *
 * Uses exact Björn Ottosson OKLab/OKLCH matrices and binary-search chroma reduction
 * for sRGB gamut mapping (never clipping channels or RGB-lerping).
 */
object IconColorizer {

    data class Oklab(val l: Double, val a: Double, val b: Double)
    data class Oklch(val l: Double, val c: Double, val hRad: Double)

    private const val TWO_PI = 2.0 * PI
    private const val NEUTRAL_CHROMA_THRESHOLD = 0.025
    private const val ICON_MONOCHROME_MEAN_CHROMA = 0.032

    fun srgbToLinear(c: Double): Double {
        return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    }

    fun linearToSrgb(c: Double): Double {
        val v = c.coerceIn(0.0, 1.0)
        return if (v <= 0.0031308) 12.92 * v else 1.055 * Math.pow(v, 1.0 / 2.4) - 0.055
    }

    fun argbToOklab(argb: Int): Oklab {
        val r = srgbToLinear(((argb ushr 16) and 0xFF) / 255.0)
        val g = srgbToLinear(((argb ushr 8) and 0xFF) / 255.0)
        val b = srgbToLinear((argb and 0xFF) / 255.0)

        val l = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b
        val m = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b
        val s = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b

        val l_ = cbrt(l)
        val m_ = cbrt(m)
        val s_ = cbrt(s)

        return Oklab(
            l = 0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_,
            a = 1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_,
            b = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_
        )
    }

    fun oklabToLinearRgb(l: Double, a: Double, b: Double): Triple<Double, Double, Double> {
        val l_ = l + 0.3963377774 * a + 0.2158037573 * b
        val m_ = l - 0.1055613458 * a - 0.0638541728 * b
        val s_ = l - 0.0894841775 * a - 1.2914855480 * b

        val l3 = l_ * l_ * l_
        val m3 = m_ * m_ * m_
        val s3 = s_ * s_ * s_

        val r = 4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3
        val g = -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3
        val bl = -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3
        return Triple(r, g, bl)
    }

    fun argbToOklch(argb: Int): Oklch {
        val lab = argbToOklab(argb)
        val c = sqrt(lab.a * lab.a + lab.b * lab.b)
        val h = atan2(lab.b, lab.a)
        return Oklch(lab.l, c, if (h < 0) h + TWO_PI else h)
    }

    /**
     * Converts OKLCH to ARGB while gamut-mapping strictly via chroma reduction (binary search),
     * preserving perceptual lightness L and hue h without clipping channels.
     */
    fun oklchToArgb(alpha: Int, l: Double, c: Double, hRad: Double): Int {
        val clampedL = l.coerceIn(0.0, 1.0)
        val cosH = cos(hRad)
        val sinH = sin(hRad)
        val targetC = c.coerceAtLeast(0.0)

        fun inGamut(r: Double, g: Double, b: Double): Boolean {
            return r in -1e-6..1.000001 && g in -1e-6..1.000001 && b in -1e-6..1.000001
        }

        val (tr, tg, tb) = oklabToLinearRgb(clampedL, targetC * cosH, targetC * sinH)
        val (fr, fg, fb) = if (inGamut(tr, tg, tb)) {
            Triple(tr, tg, tb)
        } else {
            var lo = 0.0
            var hi = targetC
            var best = Triple(clampedL, clampedL, clampedL)
            for (i in 0 until 14) {
                val mid = (lo + hi) * 0.5
                val cand = oklabToLinearRgb(clampedL, mid * cosH, mid * sinH)
                if (inGamut(cand.first, cand.second, cand.third)) {
                    best = cand
                    lo = mid
                } else {
                    hi = mid
                }
            }
            best
        }

        val rByte = (linearToSrgb(fr) * 255.0 + 0.5).toInt().coerceIn(0, 255)
        val gByte = (linearToSrgb(fg) * 255.0 + 0.5).toInt().coerceIn(0, 255)
        val bByte = (linearToSrgb(fb) * 255.0 + 0.5).toInt().coerceIn(0, 255)
        return (alpha.coerceIn(0, 255) shl 24) or (rByte shl 16) or (gByte shl 8) or bByte
    }

    /**
     * Computes alpha-and-chroma-weighted dominant hue in radians and mean chroma of opaque pixels.
     */
    fun analyzePalette(argbPixels: IntArray): Pair<Double, Double> {
        var sumCos = 0.0
        var sumSin = 0.0
        var chromaWeightSum = 0.0
        var alphaWeightSum = 0.0
        var chromaTotal = 0.0

        for (px in argbPixels) {
            val a = (px ushr 24) and 0xFF
            if (a == 0) continue
            val af = a / 255.0
            val lch = argbToOklch(px)
            alphaWeightSum += af
            chromaTotal += lch.c * af
            if (lch.c >= NEUTRAL_CHROMA_THRESHOLD && lch.l in 0.08..0.94) {
                val w = af * lch.c
                sumCos += cos(lch.hRad) * w
                sumSin += sin(lch.hRad) * w
                chromaWeightSum += w
            }
        }

        val meanChroma = if (alphaWeightSum > 0.0) chromaTotal / alphaWeightSum else 0.0
        val domHue = if (chromaWeightSum > 1e-6) {
            val h = atan2(sumSin, sumCos)
            if (h < 0) h + TWO_PI else h
        } else {
            0.0
        }
        return domHue to meanChroma
    }

    /**
     * Recolors an ARGB pixel buffer in place using OKLCH hue rotation scaled by intensity,
     * preserving lightness, alpha, and near-white/near-black neutrals.
     */
    fun recolorPixelsInPlace(
        argbPixels: IntArray,
        targetArgb: Int,
        intensity: Float
    ) {
        val strength = intensity.coerceIn(0.0f, 1.0f).toDouble()
        if (strength <= 0.0) return

        val targetLch = argbToOklch(targetArgb)
        val (dominantHue, meanChroma) = analyzePalette(argbPixels)
        val isMonochromeIcon = meanChroma < ICON_MONOCHROME_MEAN_CHROMA
        val hueDelta = wrapAngleRadians(targetLch.hRad - dominantHue)

        for (i in argbPixels.indices) {
            val px = argbPixels[i]
            val alpha = (px ushr 24) and 0xFF
            if (alpha == 0) continue
            argbPixels[i] = recolorPixelInternal(
                px = px,
                alpha = alpha,
                targetLch = targetLch,
                hueDelta = hueDelta,
                strength = strength,
                isMonochromeContext = isMonochromeIcon
            )
        }
    }

    /**
     * Recolors a single color (vector fill/stroke/gradient stop or adaptive background color)
     * using the same OKLCH transform as raster icons.
     */
    fun recolorSingleColor(
        origArgb: Int,
        targetArgb: Int,
        intensity: Float,
        dominantHueRad: Double? = null,
        isMonochromeContext: Boolean = false
    ): Int {
        val alpha = (origArgb ushr 24) and 0xFF
        val effectiveAlpha = if (alpha == 0) 0xFF else alpha
        val strength = intensity.coerceIn(0.0f, 1.0f).toDouble()
        if (strength <= 0.0) return (effectiveAlpha shl 24) or (origArgb and 0x00FFFFFF)

        val origLch = argbToOklch(origArgb)
        val targetLch = argbToOklch(targetArgb)
        val mono = isMonochromeContext || origLch.c < NEUTRAL_CHROMA_THRESHOLD
        val domH = dominantHueRad ?: origLch.hRad
        val hueDelta = wrapAngleRadians(targetLch.hRad - domH)

        return recolorPixelInternal(
            px = origArgb,
            alpha = effectiveAlpha,
            targetLch = targetLch,
            hueDelta = hueDelta,
            strength = strength,
            isMonochromeContext = mono
        )
    }

    private fun recolorPixelInternal(
        px: Int,
        alpha: Int,
        targetLch: Oklch,
        hueDelta: Double,
        strength: Double,
        isMonochromeContext: Boolean
    ): Int {
        val lch = argbToOklch(px)

        // Preserve pure white highlights and deep black shadows so glyphs stay crisp
        val isNearWhite = lch.l >= 0.92 && lch.c < 0.045
        val isNearBlack = lch.l <= 0.16 && lch.c < 0.045
        if (isNearWhite || isNearBlack) return px

        return if (isMonochromeContext) {
            // Neutral/monochrome icon: impart target hue smoothly on mid-tones while keeping lightness L
            val chromaFactor = when {
                lch.l > 0.85 -> ((0.92 - lch.l) / 0.07).coerceIn(0.0, 1.0)
                lch.l < 0.24 -> ((lch.l - 0.16) / 0.08).coerceIn(0.0, 1.0)
                else -> 1.0
            }
            val newC = (targetLch.c * strength * 0.92 * chromaFactor).coerceAtLeast(lch.c)
            oklchToArgb(alpha, lch.l, newC, targetLch.hRad)
        } else {
            // Colorful icon: keep neutral greys/whites untouched; rotate chromatic hues by scaled delta
            if (lch.c < NEUTRAL_CHROMA_THRESHOLD) {
                return px
            }
            val newHue = wrapPositiveRadians(lch.hRad + hueDelta * strength)
            // Keep original perceptual lightness strictly preserved; ensure faint chroma doesn't lose target tint
            val newC = if (targetLch.c < 0.02) {
                lch.c * (1.0 - strength)
            } else {
                lch.c
            }
            oklchToArgb(alpha, lch.l, newC, newHue)
        }
    }

    /**
     * Euclidean distance in OKLab scaled x100 (approximates perceptual JND / deltaE scale).
     */
    fun deltaE(argbA: Int, argbB: Int): Double {
        val a = argbToOklab(argbA)
        val b = argbToOklab(argbB)
        val dl = a.l - b.l
        val da = a.a - b.a
        val db = a.b - b.b
        return sqrt(dl * dl + da * da + db * db) * 100.0
    }

    fun hueDifferenceDegrees(argbA: Int, argbB: Int): Double {
        val ha = argbToOklch(argbA).hRad
        val hb = argbToOklch(argbB).hRad
        return abs(wrapAngleRadians(ha - hb)) * (180.0 / PI)
    }

    fun relativeLuminance(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    private fun wrapAngleRadians(angle: Double): Double {
        var a = angle % TWO_PI
        if (a > PI) a -= TWO_PI
        if (a < -PI) a += TWO_PI
        return a
    }

    private fun wrapPositiveRadians(angle: Double): Double {
        var a = angle % TWO_PI
        if (a < 0) a += TWO_PI
        return a
    }
}
