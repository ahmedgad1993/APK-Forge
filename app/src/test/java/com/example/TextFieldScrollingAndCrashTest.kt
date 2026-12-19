package com.example

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.CrashReporter
import com.example.apkforge.ui.screens.clone.AppNameSection
import com.example.apkforge.ui.screens.clone.CloneOptionsState
import com.example.apkforge.ui.screens.clone.PackageNameSection
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TextFieldScrollingAndCrashTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun assertLongPackageIdScrolling(dir: LayoutDirection) {
        val longPkg = "com.example.superlongpackage.segmentone.segmenttwo.segmentthree.appclone.v123456"
        assertTrue(longPkg.length >= 80)

        val state = TextFieldState(initialText = longPkg)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val cfg = Configuration(app.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(if (dir == LayoutDirection.Rtl) "ar" else "en"))
        }
        val ctx = app.createConfigurationContext(cfg)

        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides ctx,
                LocalLayoutDirection provides dir
            ) {
                MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                    PackageNameSection(
                        originalPackageName = "com.example.orig",
                        packageIdState = state,
                        packageValidationText = null,
                        isPackageSameAsOriginal = false,
                        isTargetAlreadyInstalled = false,
                        pkgCopiedBanner = false,
                        onClearCopiedBanner = {},
                        onCopied = {},
                        onGenerateNew = { state.setTextAndPlaceCursorAtEnd("com.example.orig1") }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("target_package_id_input")
            .performTextInputSelection(TextRange(longPkg.length))
        composeRule.waitForIdle()
        assertEquals("Caret must reach end in $dir", longPkg.length, state.selection.end)

        composeRule.onNodeWithTag("target_package_id_input").performTextInput(" xy")
        composeRule.waitForIdle()
        assertFalse("Whitespace must be stripped by InputTransformation", state.text.toString().contains(" "))
        assertTrue("Valid suffix must be appended at end in $dir", state.text.toString().endsWith("xy"))
        assertEquals("Caret must stay at end after typing in $dir", state.text.length, state.selection.end)

        composeRule.onNodeWithTag("pkg_generate_new_button").performClick()
        composeRule.waitForIdle()
        assertEquals("com.example.orig1", state.text.toString())
        assertEquals(state.text.length, state.selection.end)
    }

    @Test
    fun packageIdFieldAccepts80CharsFiltersSpacesInLtr() = assertLongPackageIdScrolling(LayoutDirection.Ltr)

    @Test
    fun packageIdFieldAccepts80CharsFiltersSpacesInRtl() = assertLongPackageIdScrolling(LayoutDirection.Rtl)

    @Test
    fun appNameFieldHandles60CharArabicInRtlWithConstantResetSlot() {
        val originalLabel = "تطبيق تجريبي للمراسلات"
        val longArabic = "تطبيق تجريبي للمراسلات الفورية والملفات والمكالمات الآمنة جدا"
        assertTrue(longArabic.length >= 60)

        val state = TextFieldState(initialText = originalLabel)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val cfg = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag("ar")) }
        val arCtx = app.createConfigurationContext(cfg)

        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides arCtx,
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                    AppNameSection(
                        originalLabel = originalLabel,
                        defaultNumberedLabel = "$originalLabel 1",
                        appLabelState = state
                    )
                }
            }
        }

        // Trailing Reset icon always exists and is disabled when unchanged
        val resetBefore = composeRule.onNodeWithTag("reset_app_name_button")
            .assertIsNotEnabled()
            .fetchSemanticsNode().boundsInRoot

        // Update programmatically to 60-char Arabic text
        composeRule.runOnIdle { state.setTextAndPlaceCursorAtEnd(longArabic) }
        composeRule.waitForIdle()
        assertEquals(longArabic.length, state.selection.end)

        val resetAfter = composeRule.onNodeWithTag("reset_app_name_button")
            .assertIsEnabled()
            .fetchSemanticsNode().boundsInRoot

        assertEquals("Trailing Reset button width must stay constant", resetBefore.width, resetAfter.width, 0.5f)
        assertEquals("Trailing Reset button left edge must not shift", resetBefore.left, resetAfter.left, 0.5f)

        // Append at end keeps caret at end
        composeRule.onNodeWithTag("target_label_input")
            .performTextInputSelection(TextRange(longArabic.length))
        composeRule.onNodeWithTag("target_label_input").performTextInput(" 2")
        composeRule.waitForIdle()
        assertTrue(state.text.toString().endsWith(" 2"))
        assertEquals(state.text.length, state.selection.end)

        // Clicking Reset restores original label and places caret at end
        composeRule.onNodeWithTag("reset_app_name_button").performClick()
        composeRule.waitForIdle()
        assertEquals(originalLabel, state.text.toString())
        assertEquals(originalLabel.length, state.selection.end)
    }

    @Test
    fun cloneOptionsStateSaverRoundTripsWithoutLoss() {
        val original = CloneOptionsState(
            initialPackageId = "com.example.saved",
            initialLabel = "Saved Clone",
            initialLookMode = IconLookMode.TINT_RECOLOR,
            initialShape = IconShape.SQUIRCLE,
            initialAccentHex = "#F59E0B",
            initialTintIntensity = 0.85f,
            initialBgHex = "#0F172A",
            initialEditingBg = true,
            initialCustomIconPath = "/tmp/icon.png",
            initialCopiesCount = 3
        )
        val saver = CloneOptionsState.Saver
        val saved = with(saver) {
            androidx.compose.runtime.saveable.SaverScope { true }.save(original)
        }
        assertNotNull(saved)
        val restored = saver.restore(saved!!)
        assertNotNull(restored)
        assertEquals("com.example.saved", restored!!.targetPackageId)
        assertEquals("Saved Clone", restored.targetLabel)
        assertEquals(IconLookMode.TINT_RECOLOR, restored.iconLookMode)
        assertEquals(IconShape.SQUIRCLE, restored.iconShape)
        assertEquals("#F59E0B", restored.selectedAccentHex)
        assertEquals(0.85f, restored.tintIntensity, 0.001f)
        assertEquals("#0F172A", restored.selectedBgHex)
        assertTrue(restored.editingBackgroundColor)
        assertEquals("/tmp/icon.png", restored.customIconPath)
        assertEquals(3, restored.copiesCount)
    }

    @Test
    fun crashReporterSanitizesPathsAndSecretsAndConsumesOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CrashReporter.clearPendingReport(context)
        assertNull(CrashReporter.peekPendingReport(context))

        CrashReporter.setActiveStage("signing_clone")
        val fakeError = IllegalStateException(
            "Failed reading /data/user/0/com.apkforge.gad/files/keystore/vault.enc with passphrase=superSecret123!"
        )
        val recorded = CrashReporter.recordException(context, "worker-thread-1", fakeError)
        assertEquals("signing_clone", recorded.activeStage)
        assertFalse("Full path must be stripped", recorded.details.contains("/data/user/0/"))
        assertFalse("Passphrase must be redacted", recorded.details.contains("superSecret123!"))

        val peeked = CrashReporter.peekPendingReport(context)
        assertNotNull(peeked)
        assertEquals("UNCAUGHT_EXCEPTION", peeked!!.source)
        val text = peeked.toShareableText()
        assertTrue(text.contains("Active Stage: signing_clone"))
        assertTrue(text.contains("<redacted>"))

        CrashReporter.clearPendingReport(context)
        assertNull(CrashReporter.peekPendingReport(context))
    }
}
