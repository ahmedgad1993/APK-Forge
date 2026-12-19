package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.screens.DashboardScreen
import com.example.apkforge.updater.GitHubReleaseInfo
import com.example.apkforge.updater.UpdateStateBus
import com.example.ui.theme.MyApplicationTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UpdaterBannerUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val sampleRelease = GitHubReleaseInfo(
        tagName = "v1.0.2",
        versionName = "1.0.2",
        changelogShort = "Bug fixes\nFaster Quick Clone",
        htmlUrl = "https://github.com/wekagad1993/apk-forge/releases/tag/v1.0.2",
        apkAssetName = "APK-Forge-1.0.2.apk",
        apkDownloadUrl = "https://github.com/wekagad1993/apk-forge/releases/download/v1.0.2/APK-Forge-1.0.2.apk",
        apkSizeBytes = 15L * 1024L * 1024L,
        expectedSha256Hex = null,
        sha256AssetUrl = null
    )

    @After
    fun tearDown() {
        UpdateStateBus.resetForTests()
    }

    @Test
    fun availableState_showsUpdateCardAndDownloadButton() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = ApkForgeViewModel(app)
        UpdateStateBus.setAvailable(sampleRelease)

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                DashboardScreen(viewModel = vm, onNavigate = {}, onOpenSettings = {})
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("dashboard_lazy_list").performScrollToNode(hasTestTag("home_update_card"))
        composeTestRule.onNodeWithTag("home_update_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("updater_download_button").assertIsDisplayed()
    }

    @Test
    fun downloadedReadyState_showsInstallButton() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = ApkForgeViewModel(app)
        val dummyApk = File.createTempFile("upd_ready_", ".apk").apply { writeText("apk") }
        try {
            UpdateStateBus.setAvailable(sampleRelease)
            UpdateStateBus.setDownloadedFile(dummyApk)
            composeTestRule.setContent {
                MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                    DashboardScreen(viewModel = vm, onNavigate = {}, onOpenSettings = {})
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("dashboard_lazy_list").performScrollToNode(hasTestTag("home_update_card"))
            composeTestRule.onNodeWithTag("home_update_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("updater_install_button").assertIsDisplayed()
        } finally {
            dummyApk.delete()
        }
    }
}
