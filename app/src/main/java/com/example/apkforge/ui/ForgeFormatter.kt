package com.example.apkforge.ui

import android.content.Context
import com.example.apkforge.data.prefs.DigitStyle
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Unified number, byte-size, duration, percent, and bidi-safe identifier formatter.
 * Default digit style is WESTERN ("0-9") so sizes, versions, hashes, and counts stay crisp
 * and aligned in both English and Arabic UIs unless the user opts into AUTO or ARABIC_INDIC.
 */
object ForgeFormatter {

    private const val LRI = "\u2066"
    private const val PDI = "\u2069"

    @Volatile
    private var globalDigitStyle: DigitStyle = DigitStyle.WESTERN

    fun setGlobalDigitStyle(style: DigitStyle) {
        globalDigitStyle = style
    }

    fun currentDigitStyle(): DigitStyle = globalDigitStyle

    fun isolateLtr(value: String): String {
        if (value.isEmpty()) return value
        return if (value.startsWith(LRI) && value.endsWith(PDI)) value else "$LRI$value$PDI"
    }

    fun formatPackageOrVersion(value: String): String = isolateLtr(value.trim())

    fun localizeDigits(input: String, style: DigitStyle = globalDigitStyle, locale: Locale = Locale.getDefault()): String {
        val useArabicIndic = when (style) {
            DigitStyle.WESTERN -> false
            DigitStyle.ARABIC_INDIC -> true
            DigitStyle.AUTO -> locale.language.equals("ar", ignoreCase = true)
        }
        if (!useArabicIndic) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '0'..'9') {
                sb.append(('٠'.code + (ch - '0')).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun formatNumber(
        value: Long,
        style: DigitStyle = globalDigitStyle,
        locale: Locale = Locale.getDefault()
    ): String {
        val raw = DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US)).format(value)
        return isolateLtr(localizeDigits(raw, style, locale))
    }

    fun formatPercent(
        fraction: Float,
        style: DigitStyle = globalDigitStyle,
        locale: Locale = Locale.getDefault()
    ): String {
        val pct = (fraction.coerceIn(0f, 1f) * 100f).toInt()
        return isolateLtr(localizeDigits("$pct%", style, locale))
    }

    fun formatBytes(
        bytes: Long,
        style: DigitStyle = globalDigitStyle,
        locale: Locale = Locale.getDefault()
    ): String {
        if (bytes < 0L) return isolateLtr(localizeDigits("0 B", style, locale))
        if (bytes < 1024L) return isolateLtr(localizeDigits("$bytes B", style, locale))
        val symbols = DecimalFormatSymbols.getInstance(Locale.US)
        val df = DecimalFormat("0.##", symbols).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 2
        }
        val kb = bytes / 1024.0
        val raw = when {
            kb < 1024.0 -> "${df.format(kb)} KB"
            kb < 1024.0 * 1024.0 -> "${df.format(kb / 1024.0)} MB"
            else -> "${df.format(kb / (1024.0 * 1024.0))} GB"
        }
        return isolateLtr(localizeDigits(raw, style, locale))
    }

    fun formatBytes(
        @Suppress("UNUSED_PARAMETER") context: Context,
        bytes: Long,
        style: DigitStyle = globalDigitStyle
    ): String {
        return formatBytes(bytes, style, Locale.getDefault())
    }

    fun formatDurationSeconds(
        totalSeconds: Long,
        style: DigitStyle = globalDigitStyle,
        locale: Locale = Locale.getDefault()
    ): String {
        val s = totalSeconds.coerceAtLeast(0L)
        val raw = when {
            s < 60L -> "${s}s"
            s < 3600L -> {
                val m = s / 60L
                val rem = s % 60L
                if (rem == 0L) "${m}m" else "${m}m ${rem}s"
            }
            else -> {
                val h = s / 3600L
                val m = (s % 3600L) / 60L
                if (m == 0L) "${h}h" else "${h}h ${m}m"
            }
        }
        return isolateLtr(localizeDigits(raw, style, locale))
    }
}
