package com.example.apkforge.ui.screens

import kotlinx.serialization.Serializable

@Serializable
sealed interface AppRoute {
    @Serializable
    data object Home : AppRoute

    @Serializable
    data object CloneWizard : AppRoute

    @Serializable
    data object MyClones : AppRoute

    @Serializable
    data object Settings : AppRoute

    @Serializable
    data object AllTools : AppRoute

    @Serializable
    data object ToolMergeSplits : AppRoute

    @Serializable
    data object ToolExtractApk : AppRoute

    @Serializable
    data object ToolInstallBundle : AppRoute

    @Serializable
    data object ToolResignAlign : AppRoute

    @Serializable
    data object ToolInspector : AppRoute

    @Serializable
    data object ToolArchiveBrowser : AppRoute

    @Serializable
    data object ToolCompareApks : AppRoute

    @Serializable
    data object ToolResourceViewer : AppRoute

    @Serializable
    data object ToolCertManager : AppRoute

    @Serializable
    data object ToolManifestEditor : AppRoute

    @Serializable
    data object ToolOptimizer : AppRoute

    @Serializable
    data object ToolInstalledBrowser : AppRoute

    @Serializable
    data object ToolIconStudio : AppRoute
}
