package com.example

import android.app.Application
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.engine.ContactDeveloperIntentHelper
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.screens.CloneWizardScreen
import com.example.apkforge.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ComposeFlowUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun loadFixture(name: String, destDir: File): File {
        val out = File(destDir, name)
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "Missing fixture fixtures/$name"
        }
        stream.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    @Test
    fun mainActivityNavigatesHomeToSettingsWithBottomContactSection() {
        val scenario = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        try {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("open_settings_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            // Neither separate contact launcher card nor "Zero Cloud Telemetry" card should exist
            assertEquals(
                0,
                composeRule.onAllNodesWithTag("open_contact_developer_card").fetchSemanticsNodes().size
            )
            assertEquals(
                0,
                composeRule.onAllNodesWithText("Zero Cloud Telemetry", substring = true, ignoreCase = true)
                    .fetchSemanticsNodes().size
            )

            // Scroll to bottom Contact the Developer section directly inside Settings
            composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_dev_title"))
            composeRule.onNodeWithTag("contact_dev_title").assertIsDisplayed()

            composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_whatsapp_card"))
            composeRule.onNodeWithTag("contact_whatsapp_card").assertIsDisplayed()
            composeRule.onNodeWithText(ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY).assertIsDisplayed()

            composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_gmail_card"))
            composeRule.onNodeWithTag("contact_gmail_card").assertIsDisplayed()
            composeRule.onNodeWithText(ContactDeveloperIntentHelper.DEVELOPER_EMAIL).assertIsDisplayed()

            composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_developer_photo"))
            composeRule.onNodeWithTag("contact_developer_photo").assertExists()

            composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_app_version"))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("contact_app_version").assertIsDisplayed()
            composeRule.onNodeWithText("Version 1.0.1 (2)").assertIsDisplayed()
        } finally {
            scenario.close()
        }
    }

    @Test
    fun settingsBottomContactArabicRtlPreservesLtrPhoneAndEmail() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val arCfg = Configuration(app.resources.configuration).apply { setLocale(Locale("ar")) }
        val arContext = app.createConfigurationContext(arCfg)
        val vm = ApkForgeViewModel(app)
        val stubRegistryOwner = object : androidx.activity.result.ActivityResultRegistryOwner {
            override val activityResultRegistry = object : androidx.activity.result.ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: androidx.activity.result.contract.ActivityResultContract<I, O>,
                    input: I,
                    options: androidx.core.app.ActivityOptionsCompat?
                ) = Unit
            }
        }

        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides arContext,
                LocalLayoutDirection provides LayoutDirection.Rtl,
                androidx.activity.compose.LocalActivityResultRegistryOwner provides stubRegistryOwner
            ) {
                MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                    SettingsScreen(
                        viewModel = vm,
                        onLanguageChangedRequiresRecreate = {},
                        onNavigateBack = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule.onAllNodesWithText("خصوصية كاملة", substring = true)
                .fetchSemanticsNodes().size
        )

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_dev_title"))
        composeRule.onNodeWithText("التواصل مع مطور التطبيق").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_whatsapp_card"))
        composeRule.onNodeWithText(ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY).assertIsDisplayed()

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_gmail_card"))
        composeRule.onNodeWithText(ContactDeveloperIntentHelper.DEVELOPER_EMAIL).assertIsDisplayed()

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_developer_photo"))
        composeRule.onNodeWithTag("contact_developer_photo").assertExists()

        composeRule.onNodeWithTag("settings_lazy_list").performScrollToNode(hasTestTag("contact_app_version"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("contact_app_version").assertIsDisplayed()
        composeRule.onNodeWithText(
            arContext.getString(R.string.contact_app_version_fmt, "1.0.1", 2)
        ).assertIsDisplayed()
    }

    @Test
    fun cloneWizardConfigureHasLivePreviewColorPickerShapesAndNoRemovedControls() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "ui_clone_cfg_${System.nanoTime()}").apply { mkdirs() }
        try {
            val fixture = loadFixture("sample_universal.apk", tempDir)
            val vm = ApkForgeViewModel(app)
            vm.analyzeUri(Uri.fromFile(fixture), "sample_universal.apk", targetRouteAfterAnalyze = null)
            val deadline = System.currentTimeMillis() + 10_000L
            while (vm.isAnalyzing.value && System.currentTimeMillis() < deadline) {
                Thread.sleep(40)
            }
            assertNotNull("Expected currentAnalysis to succeed", vm.currentAnalysis.value)

            composeRule.setContent {
                MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                    CloneWizardScreen(viewModel = vm, onNavigateBack = {})
                }
            }

            composeRule.waitForIdle()

            // Pinned Live Preview + Reset + Pinned Bottom Clone button visible immediately without scrolling
            composeRule.onNodeWithTag("clone_live_preview_card").assertIsDisplayed()
            composeRule.onNodeWithTag("reset_clone_options_button").assertIsDisplayed()
            composeRule.onNodeWithTag("execute_clone_button").assertIsDisplayed().assertIsEnabled()

            // Scroll form fields while Live Preview & Clone button remain pinned
            composeRule.onNodeWithTag("clone_wizard_list").performScrollToNode(hasTestTag("target_package_id_input"))
            composeRule.onNodeWithTag("target_package_id_input").assertIsDisplayed()
            composeRule.onNodeWithTag("clone_wizard_list").performScrollToNode(hasTestTag("target_label_input"))
            composeRule.onNodeWithTag("target_label_input").assertIsDisplayed()

            // Scroll down to Icon Look & Shape & Slider/Swatch Color Picker (no hex input!)
            composeRule.onNodeWithTag("clone_wizard_list").performScrollToNode(hasTestTag("icon_look_tint_recolor"))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("clone_live_preview_card").assertIsDisplayed()
            composeRule.onNodeWithTag("icon_look_tint_recolor").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("clone_wizard_list").performScrollToNode(hasTestTag("icon_shape_squircle"))
            composeRule.onNodeWithTag("icon_shape_squircle").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("clone_wizard_list").performScrollToNode(hasTestTag("tint_intensity_slider"))
            composeRule.onNodeWithTag("tint_intensity_slider").assertExists()
            assertEquals(
                "Hex color text input must be removed",
                0,
                composeRule.onAllNodesWithTag("color_hex_input").fetchSemanticsNodes().size
            )
            composeRule.onNodeWithTag("execute_clone_button").assertIsDisplayed().assertIsEnabled()

            // Tap pinned Reset without scrolling back -> App Name reverts to "Notes Sample"
            composeRule.onNodeWithTag("reset_clone_options_button").performClick()
            composeRule.waitForIdle()
            assertTrue(
                composeRule.onAllNodesWithText("Notes Sample", substring = true).fetchSemanticsNodes().isNotEmpty()
            )

            // Verify dead/unwanted options are completely gone
            val forbiddenTexts = listOf(
                "Remap Provider Authorities",
                "Target CPU Architecture",
                "Advanced Options",
                "I confirm I own",
                "Version Name",
                "Version Code"
            )
            forbiddenTexts.forEach { removedLabel ->
                assertEquals(
                    "Unwanted option '$removedLabel' must not appear on Clone Options",
                    0,
                    composeRule.onAllNodesWithText(removedLabel, substring = true, ignoreCase = true)
                        .fetchSemanticsNodes().size
                )
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun homeIsStreamlinedWithoutRecentClonesAndWorksAt200PercentFontScale() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ApkForgeViewModel(app)

        composeRule.setContent {
            val baseDensity = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
                    density = baseDensity.density,
                    fontScale = 2.0f
                )
            ) {
                MyApplicationTheme(darkTheme = false, dynamicColor = false) {
                    com.example.apkforge.ui.screens.DashboardScreen(
                        viewModel = vm,
                        onNavigate = {},
                        onOpenSettings = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hero_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag("action_clone_file").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("action_clone_installed").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("open_my_clones_button").assertIsDisplayed()
        composeRule.onNodeWithTag("open_settings_button").assertIsDisplayed()

        // Streamlined Home: Recent Clones section must not exist
        assertEquals(
            0,
            composeRule.onAllNodesWithText("Recent Clones", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().size
        )
    }

    @Test
    fun stageAAnalysisCardDisplaysProgressAndCancelButton() {
        var cancelled = false
        composeRule.setContent {
            MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                com.example.apkforge.ui.components.AnalysisStageCard(
                    stageLabel = "Reading package",
                    elapsedMs = 2000L,
                    progressFraction = 0.45f,
                    showSlowHint = false,
                    onCancel = { cancelled = true },
                    cardTestTag = "home_analysis_progress_card",
                    cancelButtonTestTag = "cancel_analysis_button"
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_analysis_progress_card").assertIsDisplayed()
        composeRule.onNodeWithText("Reading package").assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_analysis_button").assertIsDisplayed().performClick()
        assertTrue(cancelled)
    }
}

