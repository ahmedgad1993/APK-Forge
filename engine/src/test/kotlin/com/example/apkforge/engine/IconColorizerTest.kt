package com.example.apkforge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class IconColorizerTest {

    private fun hsvToArgb(hDeg: Float, s: Float, v: Float): Int {
        val c = v * s
        val x = c * (1f - abs((hDeg / 60f) % 2f - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            hDeg < 60f -> Triple(c, x, 0f)
            hDeg < 120f -> Triple(x, c, 0f)
            hDeg < 180f -> Triple(0f, c, x)
            hDeg < 240f -> Triple(0f, x, c)
            hDeg < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    @Test
    fun oklchRoundTripIsAccurate() {
        val samples = listOf(
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFF22D3EE.toInt(),
            0xFFFBBF24.toInt(),
            0xFFA855F7.toInt(),
            0xFFFFFFFF.toInt(),
            0xFF101828.toInt()
        )
        for (px in samples) {
            val lch = IconColorizer.argbToOklch(px)
            val back = IconColorizer.oklchToArgb(0xFF, lch.l, lch.c, lch.hRad)
            val de = IconColorizer.deltaE(px, back)
            assertTrue("Expected OKLCH round-trip deltaE < 1.0 for #${px.toUInt().toString(16)}, got $de", de < 1.0)
        }
    }

    @Test
    fun fullHueSweepPreservesLightnessAndHitsTargetHue() {
        val baseBlue = 0xFF2563EB.toInt()
        val baseGreen = 0xFF16A34A.toInt()
        val white = 0xFFFFFFFF.toInt()
        val transparent = 0x00000000

        for (hue in 0 until 360 step 30) {
            val target = hsvToArgb(hue.toFloat(), 0.85f, 0.85f)
            val pixels = intArrayOf(
                baseBlue, baseBlue, baseBlue, baseGreen,
                white, white, transparent, 0x802563EB.toInt()
            )
            val origL = IconColorizer.argbToOklch(baseBlue).l

            IconColorizer.recolorPixelsInPlace(pixels, target, intensity = 1.0f)

            val origDomHueRad = IconColorizer.analyzePalette(
                intArrayOf(baseBlue, baseBlue, baseBlue, baseGreen, white, white, transparent, 0x802563EB.toInt())
            ).first
            val origSpacing = IconColorizer.hueDifferenceDegrees(baseBlue, baseGreen)
            val newSpacing = IconColorizer.hueDifferenceDegrees(pixels[0], pixels[3])
            assertTrue("Hue $hue° multi-hue spacing drifted: $origSpacing° -> $newSpacing°", abs(newSpacing - origSpacing) <= 3.0)

            // Dominant hue shifts cleanly by the exact rotation delta (target - origDomHue) on the anchor pixel
            val targetHueRad = IconColorizer.argbToOklch(target).hRad
            val expectedBlueHueRad = (IconColorizer.argbToOklch(baseBlue).hRad + (targetHueRad - origDomHueRad) + 4.0 * Math.PI) % (2.0 * Math.PI)
            val actualBlueHueRad = IconColorizer.argbToOklch(pixels[0]).hRad
            var blueDiff = abs(actualBlueHueRad - expectedBlueHueRad) % (2.0 * Math.PI)
            if (blueDiff > Math.PI) blueDiff = 2.0 * Math.PI - blueDiff
            val blueHueErr = blueDiff * (180.0 / Math.PI)
            assertTrue("Hue $hue° multi-hue rotation delta error too large: $blueHueErr°", blueHueErr <= 2.5)

            // Pure single-hue icon must track target hue tightly (<= 2.0 degrees)
            val singleBuf = intArrayOf(baseBlue, baseBlue, white)
            IconColorizer.recolorPixelsInPlace(singleBuf, target, intensity = 1.0f)
            val singleHueErr = IconColorizer.hueDifferenceDegrees(singleBuf[0], target)
            assertTrue("Hue $hue° single-hue error too large: $singleHueErr°", singleHueErr <= 2.0)

            // Perceptual lightness preserved (<= 0.05)
            val newL = IconColorizer.argbToOklch(pixels[0]).l
            assertTrue("Hue $hue° lightness shifted too far: $origL -> $newL", abs(newL - origL) <= 0.05)

            // White stays crisp near-white
            assertEquals("White pixel altered at hue $hue°", white, pixels[4])
            // Alpha preserved untouched
            assertEquals("Transparent alpha altered", 0, (pixels[6] ushr 24) and 0xFF)
            assertEquals("Semi-transparent alpha altered", 0x80, (pixels[7] ushr 24) and 0xFF)
        }
    }

    @Test
    fun monochromeIconGetsTintedWhileKeepingWhiteAndBlackCrisp() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF0A0A0A.toInt()
        val midGrey = 0xFF808080.toInt()
        val targetCyan = 0xFF06B6D4.toInt()

        val pixels = intArrayOf(white, midGrey, midGrey, black)
        IconColorizer.recolorPixelsInPlace(pixels, targetCyan, intensity = 0.85f)

        assertEquals(white, pixels[0])
        assertEquals(black, pixels[3])
        val tintedChroma = IconColorizer.argbToOklch(pixels[1]).c
        assertTrue("Expected monochrome mid-grey to gain chroma, got $tintedChroma", tintedChroma > 0.04)
        val hueErr = IconColorizer.hueDifferenceDegrees(pixels[1], targetCyan)
        assertTrue("Expected monochrome tint hue error <= 4°, got $hueErr°", hueErr <= 4.0)
    }

    @Test
    fun darkIconPreservesLowLightness() {
        val darkNavy = 0xFF1E293B.toInt()
        val darkCrimson = 0xFF7F1D1D.toInt()
        val targetAmber = 0xFFF59E0B.toInt()

        val origAvgL = (IconColorizer.argbToOklch(darkNavy).l + IconColorizer.argbToOklch(darkCrimson).l) / 2.0
        val pixels = intArrayOf(darkNavy, darkCrimson)
        IconColorizer.recolorPixelsInPlace(pixels, targetAmber, intensity = 1.0f)
        val newAvgL = (IconColorizer.argbToOklch(pixels[0]).l + IconColorizer.argbToOklch(pixels[1]).l) / 2.0

        assertTrue("Dark icon lightness shifted too much: $origAvgL -> $newAvgL", abs(newAvgL - origAvgL) <= 0.05)
    }

    @Test
    fun singleColorAndPixelsAgreeExactly() {
        val orig = 0xFF3B82F6.toInt()
        val target = 0xFFEC4899.toInt()
        val single = IconColorizer.recolorSingleColor(orig, target, intensity = 0.72f)
        val buf = intArrayOf(orig)
        IconColorizer.recolorPixelsInPlace(buf, target, intensity = 0.72f)
        assertEquals(buf[0], single)
    }
}
