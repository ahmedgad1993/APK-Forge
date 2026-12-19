package com.example

import com.example.apkforge.data.prefs.DigitStyle
import com.example.apkforge.ui.ForgeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ForgeFormatterTest {

    @Test
    fun westernStyle_keepsLatinDigitsInArabicLocale() {
        val ar = Locale.forLanguageTag("ar")
        assertEquals("\u20661,234\u2069", ForgeFormatter.formatNumber(1234L, DigitStyle.WESTERN, ar))
        assertEquals("\u20661.5 MB\u2069", ForgeFormatter.formatBytes(1536L * 1024L, DigitStyle.WESTERN, ar))
        assertEquals("\u206642%\u2069", ForgeFormatter.formatPercent(0.42f, DigitStyle.WESTERN, ar))
    }

    @Test
    fun arabicIndicStyle_convertsDigitsAndIsolatesLtr() {
        val en = Locale.US
        assertEquals("\u2066١,٢٣٤\u2069", ForgeFormatter.formatNumber(1234L, DigitStyle.ARABIC_INDIC, en))
        assertEquals("\u2066٤٢%\u2069", ForgeFormatter.formatPercent(0.42f, DigitStyle.ARABIC_INDIC, en))
        assertEquals("\u2066١m ٥s\u2069", ForgeFormatter.formatDurationSeconds(65L, DigitStyle.ARABIC_INDIC, en))
    }

    @Test
    fun autoStyle_followsActiveLocale() {
        assertEquals("\u20662m 5s\u2069", ForgeFormatter.formatDurationSeconds(125L, DigitStyle.AUTO, Locale.US))
        assertEquals("\u2066٢m ٥s\u2069", ForgeFormatter.formatDurationSeconds(125L, DigitStyle.AUTO, Locale.forLanguageTag("ar")))
    }

    @Test
    fun isolateLtr_wrapsOnceWithoutDoubleWrapping() {
        val once = ForgeFormatter.isolateLtr("com.example.app")
        assertEquals("\u2066com.example.app\u2069", once)
        assertEquals(once, ForgeFormatter.isolateLtr(once))
        assertTrue(ForgeFormatter.formatPackageOrVersion(" 1.0.1 ").startsWith("\u2066"))
    }
}
