package com.example

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.apkforge.data.prefs.AppLocaleHelper
import com.example.apkforge.data.prefs.ThemeMode
import com.example.apkforge.engine.ArchiveDetector
import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.components.CosmicBackdrop
import com.example.apkforge.ui.screens.AppRoute
import com.example.apkforge.ui.screens.CloneWizardScreen
import com.example.apkforge.ui.screens.DashboardScreen
import com.example.apkforge.ui.screens.OutputManagerScreen
import com.example.apkforge.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {

    private val viewModel: ApkForgeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        handleIncomingIntent(intent)

        setContent {
            val prefs by viewModel.userPreferences.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkTheme = when (prefs.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            LaunchedEffect(useDarkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (useDarkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (useDarkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    }
                )
            }

            LaunchedEffect(prefs.appLanguage) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    AppLocaleHelper.applyLegacyResourcesLocale(this@MainActivity, prefs.appLanguage)
                }
            }

            LaunchedEffect(prefs.digitStyle) {
                com.example.apkforge.ui.ForgeFormatter.setGlobalDigitStyle(prefs.digitStyle)
            }

            LaunchedEffect(prefs.autoCheckUpdates) {
                com.example.apkforge.updater.UpdateCheckWorker.schedulePeriodic(
                    this@MainActivity,
                    prefs.autoCheckUpdates
                )
            }

            // Safely launch Android PackageInstaller confirmation dialog when at least STARTED;
            // otherwise retain intent + post notification so the user is never dropped.
            val installSessionState by InstallSessionBus.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(installSessionState.pendingConfirmIntent, installSessionState.confirmLaunchFailed) {
                val confirmIntent = installSessionState.pendingConfirmIntent ?: return@LaunchedEffect
                if (installSessionState.confirmLaunchFailed) return@LaunchedEffect
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    val launchRes = runCatching { startActivity(confirmIntent) }
                    if (launchRes.isSuccess) {
                        InstallSessionBus.consumePendingConfirmIntent()
                    } else {
                        val cause = launchRes.exceptionOrNull()
                        val err = com.example.apkforge.UiError(
                            userMessage = getString(R.string.err_install_confirm_launch_failed),
                            technicalDetails = com.example.apkforge.CrashReporter.sanitizeDiagnostics(
                                "${cause?.javaClass?.simpleName}: ${cause?.message}"
                            ),
                            messageRes = R.string.err_install_confirm_launch_failed
                        )
                        InstallSessionBus.setPendingConfirmForRetry(confirmIntent, installSessionState.targetPackageName, err)
                        postInstallConfirmNotification(confirmIntent, installSessionState.targetPackageName)
                    }
                } else {
                    postInstallConfirmNotification(confirmIntent, installSessionState.targetPackageName)
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        val pending = InstallSessionBus.uiState.value.pendingConfirmIntent
                        if (pending != null && !InstallSessionBus.uiState.value.confirmLaunchFailed) {
                            val launchRes = runCatching { startActivity(pending) }
                            if (launchRes.isSuccess) {
                                InstallSessionBus.consumePendingConfirmIntent()
                            } else {
                                val cause = launchRes.exceptionOrNull()
                                val err = com.example.apkforge.UiError(
                                    userMessage = getString(R.string.err_install_confirm_launch_failed),
                                    technicalDetails = com.example.apkforge.CrashReporter.sanitizeDiagnostics(
                                        "${cause?.javaClass?.simpleName}: ${cause?.message}"
                                    ),
                                    messageRes = R.string.err_install_confirm_launch_failed
                                )
                                InstallSessionBus.setPendingConfirmForRetry(pending, InstallSessionBus.uiState.value.targetPackageName, err)
                            }
                        }
                    }
                }
            }

            // Reconcile stale sessions, resume pending install & check clone updates on foreground
            LaunchedEffect(Unit) {
                viewModel.reconcileInstallSessionsAndUpdates()
            }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                viewModel.resumePendingInstallIfPermitted()
                viewModel.refreshUpdateStatuses()
            }

            // Detect installed source app updates while APK Forge is open
            DisposableEffect(this@MainActivity) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        if (intent?.action == Intent.ACTION_PACKAGE_REPLACED) {
                            viewModel.refreshUpdateStatuses()
                            viewModel.loadInstalledApps()
                        }
                    }
                }
                val filter = IntentFilter(Intent.ACTION_PACKAGE_REPLACED).apply {
                    addDataScheme("package")
                }
                ContextCompat.registerReceiver(
                    this@MainActivity,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                onDispose {
                    runCatching { unregisterReceiver(receiver) }
                }
            }

            MyApplicationTheme(
                darkTheme = useDarkTheme,
                dynamicColor = prefs.dynamicColor
            ) {
                val navController = rememberNavController()

                fun navigateRoute(route: AppRoute) {
                    if (route == AppRoute.Home) {
                        navController.popBackStack(AppRoute.Home, inclusive = false)
                    } else {
                        navController.navigate(route) {
                            launchSingleTop = true
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    viewModel.navigationEvents.collect { route ->
                        navigateRoute(route)
                    }
                }

                var pendingCrashReport by androidx.compose.runtime.remember {
                    androidx.compose.runtime.mutableStateOf(
                        com.example.apkforge.CrashReporter.peekPendingReport(this@MainActivity)
                    )
                }
                pendingCrashReport?.let { crash ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {
                            com.example.apkforge.CrashReporter.clearPendingReport(this@MainActivity)
                            pendingCrashReport = null
                        },
                        title = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.crash_report_title)) },
                        text = {
                            androidx.compose.material3.Text(
                                text = crash.summary,
                                maxLines = 4
                            )
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "APK Forge Crash Report")
                                        putExtra(Intent.EXTRA_TEXT, crash.toShareableText())
                                    }
                                    runCatching { startActivity(Intent.createChooser(shareIntent, getString(R.string.crash_report_share))) }
                                    com.example.apkforge.CrashReporter.clearPendingReport(this@MainActivity)
                                    pendingCrashReport = null
                                }
                            ) {
                                androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.crash_report_share))
                            }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    com.example.apkforge.CrashReporter.clearPendingReport(this@MainActivity)
                                    pendingCrashReport = null
                                }
                            ) {
                                androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.action_dismiss))
                            }
                        }
                    )
                }

                CosmicBackdrop {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        containerColor = Color.Transparent
                    ) { innerPadding ->
                        NavHost(
                            navController = navController,
                            startDestination = AppRoute.Home,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                            enterTransition = {
                                slideIntoContainer(
                                    towards = AnimatedContentTransitionScope.SlideDirection.Start,
                                    animationSpec = tween(240, easing = FastOutSlowInEasing),
                                    initialOffset = { it / 8 }
                                ) + fadeIn(tween(200))
                            },
                            exitTransition = {
                                slideOutOfContainer(
                                    towards = AnimatedContentTransitionScope.SlideDirection.Start,
                                    animationSpec = tween(200, easing = FastOutSlowInEasing),
                                    targetOffset = { it / 10 }
                                ) + fadeOut(tween(150))
                            },
                            popEnterTransition = {
                                slideIntoContainer(
                                    towards = AnimatedContentTransitionScope.SlideDirection.End,
                                    animationSpec = tween(240, easing = FastOutSlowInEasing),
                                    initialOffset = { it / 10 }
                                ) + fadeIn(tween(200))
                            },
                            popExitTransition = {
                                slideOutOfContainer(
                                    towards = AnimatedContentTransitionScope.SlideDirection.End,
                                    animationSpec = tween(200, easing = FastOutSlowInEasing),
                                    targetOffset = { it / 8 }
                                ) + fadeOut(tween(150))
                            }
                        ) {
                            composable<AppRoute.Home> {
                                DashboardScreen(
                                    viewModel = viewModel,
                                    onNavigate = ::navigateRoute,
                                    onOpenSettings = { navigateRoute(AppRoute.Settings) },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            composable<AppRoute.CloneWizard> {
                                CloneWizardScreen(
                                    viewModel = viewModel,
                                    onNavigateBack = { navController.popBackStack() },
                                    onNavigateHome = {
                                        val popped = navController.popBackStack(AppRoute.Home, inclusive = false)
                                        if (!popped) {
                                            navController.navigate(AppRoute.Home) {
                                                popUpTo(0) { inclusive = true }
                                                launchSingleTop = true
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            composable<AppRoute.MyClones> {
                                OutputManagerScreen(
                                    viewModel = viewModel,
                                    onNavigateBack = { navController.popBackStack() },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            composable<AppRoute.Settings> {
                                SettingsScreen(
                                    viewModel = viewModel,
                                    onLanguageChangedRequiresRecreate = { recreate() },
                                    onNavigateBack = { navController.popBackStack() },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            composable<AppRoute.AllTools> {
                                com.example.apkforge.ui.screens.tools.AllToolsHubScreen(
                                    onNavigate = ::navigateRoute,
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolMergeSplits> {
                                com.example.apkforge.ui.screens.tools.MergeSplitsToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolExtractApk> {
                                com.example.apkforge.ui.screens.tools.ExtractApkToolScreen(
                                    viewModel = viewModel,
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolInstallBundle> {
                                com.example.apkforge.ui.screens.tools.InstallBundleToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolResignAlign> {
                                com.example.apkforge.ui.screens.tools.ResignAlignToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolInspector> {
                                com.example.apkforge.ui.screens.tools.ApkInspectorToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolArchiveBrowser> {
                                com.example.apkforge.ui.screens.tools.ArchiveBrowserToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolCompareApks> {
                                com.example.apkforge.ui.screens.tools.CompareApksToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolResourceViewer> {
                                com.example.apkforge.ui.screens.tools.ResourceViewerToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolCertManager> {
                                com.example.apkforge.ui.screens.tools.CertManagerToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolManifestEditor> {
                                com.example.apkforge.ui.screens.tools.ManifestEditorToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolOptimizer> {
                                com.example.apkforge.ui.screens.tools.OptimizerToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolInstalledBrowser> {
                                com.example.apkforge.ui.screens.tools.InstalledBrowserToolScreen(
                                    viewModel = viewModel,
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            composable<AppRoute.ToolIconStudio> {
                                com.example.apkforge.ui.screens.tools.IconStudioToolScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_INTENT_CONSUMED, false)) return

        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) {
                    intent.putExtra(EXTRA_INTENT_CONSUMED, true)
                    val displayName = ArchiveDetector.resolveDisplayName(this, uri, "shared.apk")
                    viewModel.analyzeUri(uri, displayName, targetRouteAfterAnalyze = AppRoute.CloneWizard)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) {
                    intent.putExtra(EXTRA_INTENT_CONSUMED, true)
                    viewModel.analyzeMultipleUris(uris, targetRouteAfterAnalyze = AppRoute.CloneWizard)
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                intent.putExtra(EXTRA_INTENT_CONSUMED, true)
                val displayName = ArchiveDetector.resolveDisplayName(this, uri, "imported.apk")
                viewModel.analyzeUri(uri, displayName, targetRouteAfterAnalyze = AppRoute.CloneWizard)
            }
            "com.apkforge.gad.ACTION_SHORTCUT_CLONE" -> {
                intent.putExtra(EXTRA_INTENT_CONSUMED, true)
                viewModel.navigateTo(AppRoute.CloneWizard)
            }
            "com.apkforge.gad.ACTION_SHORTCUT_QUICK_CLONE_LAST" -> {
                intent.putExtra(EXTRA_INTENT_CONSUMED, true)
                val lastPkg = viewModel.userPreferences.value.lastQuickClonePackage
                val match = viewModel.installedApps.value.firstOrNull { it.packageName == lastPkg }
                if (match != null) {
                    viewModel.analyzeInstalledApp(match, targetRouteAfterAnalyze = AppRoute.CloneWizard)
                } else {
                    viewModel.navigateTo(AppRoute.CloneWizard)
                }
            }
        }
    }

    private fun postInstallConfirmNotification(confirmIntent: Intent, targetPkg: String) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "apkforge_installs"
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        channelId,
                        getString(R.string.notification_channel_builds),
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getActivity(this, 4210, confirmIntent, flags)
            val notification = NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(
                    if (targetPkg.isNotBlank()) "${getString(R.string.install_status_confirm)} ($targetPkg)"
                    else getString(R.string.install_status_confirm)
                )
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pi)
                .build()
            nm.notify(4210, notification)
        }
    }

    companion object {
        private const val EXTRA_INTENT_CONSUMED = "apkforge_intent_consumed"
    }
}
