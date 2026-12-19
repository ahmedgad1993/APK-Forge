package com.example.apkforge.ui.screens

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.data.prefs.AppLanguage
import com.example.apkforge.data.prefs.AppLocaleHelper
import com.example.apkforge.data.prefs.ThemeMode
import com.example.apkforge.engine.ContactDeveloperIntentHelper
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.formatFileSize
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    viewModel: ApkForgeViewModel,
    onLanguageChangedRequiresRecreate: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val prefs by viewModel.userPreferences.collectAsState()
    val cacheCleanBytes by viewModel.cacheCleanBytes.collectAsState()
    val versionInfo = remember(context) { ContactDeveloperIntentHelper.readAppVersion(context) }

    val whatsappLabel = stringResource(R.string.contact_whatsapp_label)
    val gmailLabel = stringResource(R.string.contact_gmail_label)
    val whatsappCd = stringResource(R.string.contact_whatsapp_cd, ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY)
    val gmailCd = stringResource(R.string.contact_gmail_cd, ContactDeveloperIntentHelper.DEVELOPER_EMAIL)
    val whatsappCopiedFallback = stringResource(
        R.string.contact_whatsapp_fallback_copied,
        ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY
    )
    val gmailCopiedFallback = stringResource(
        R.string.contact_gmail_fallback_copied,
        ContactDeveloperIntentHelper.DEVELOPER_EMAIL
    )
    val copiedWhatsapp = stringResource(
        R.string.contact_copied_value_fmt,
        ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY
    )
    val copiedEmail = stringResource(
        R.string.contact_copied_value_fmt,
        ContactDeveloperIntentHelper.DEVELOPER_EMAIL
    )

    val backupSuccessFmt = stringResource(R.string.keys_backup_success_fmt)
    val restoreSuccessFmt = stringResource(R.string.keys_restore_success_fmt)
    val backupEmptyPassErr = stringResource(R.string.keys_backup_err_empty_pass)
    val backupFailErr = stringResource(R.string.keys_backup_err_failed)
    val restoreFailErr = stringResource(R.string.keys_restore_err_wrong_pass)

    var pendingBackupMode by remember { mutableStateOf<String?>(null) } // "BACKUP" | "RESTORE"
    var pendingBackupUri by remember { mutableStateOf<Uri?>(null) }
    var passphraseInput by remember { mutableStateOf("") }
    var passphraseError by remember { mutableStateOf<String?>(null) }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { destUri: Uri? ->
        if (destUri != null) {
            pendingBackupUri = destUri
            passphraseInput = ""
            passphraseError = null
            pendingBackupMode = "BACKUP"
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { srcUri: Uri? ->
        if (srcUri != null) {
            pendingBackupUri = srcUri
            passphraseInput = ""
            passphraseError = null
            pendingBackupMode = "RESTORE"
        }
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.clearCacheCleanMessage() }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .padding(horizontal = 16.dp)
                    .testTag("settings_lazy_list"),
                contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("settings_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                                tint = cosmic.textPrimary
                            )
                        }
                        Text(
                            text = stringResource(R.string.settings_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = cosmic.textPrimary
                        )
                    }
                }

                // Appearance & Dynamic Color
                item {
                    GalaxyGlassCard(accentColor = cosmic.violet) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Palette,
                                contentDescription = null,
                                tint = cosmic.violet,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.settings_appearance_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = cosmic.violet,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val themes = listOf(
                                ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
                                ThemeMode.DARK to stringResource(R.string.settings_theme_dark),
                                ThemeMode.LIGHT to stringResource(R.string.settings_theme_light)
                            )
                            themes.forEach { (mode, label) ->
                                val selected = prefs.themeMode == mode
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.setThemeMode(mode) },
                                    label = { Text(label, fontSize = 12.sp) },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_theme_${mode.name.lowercase()}"),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = cosmic.violet.copy(alpha = 0.22f),
                                        selectedLabelColor = cosmic.textPrimary
                                    ),
                                    border = BorderStroke(1.dp, if (selected) cosmic.violet else cosmic.glassBorder)
                                )
                            }
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_dynamic_color),
                                    fontSize = 13.sp,
                                    color = cosmic.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = prefs.dynamicColor,
                                    onCheckedChange = { viewModel.setDynamicColor(it) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = cosmic.cyan),
                                    modifier = Modifier.testTag("settings_dynamic_color_switch")
                                )
                            }
                        }
                    }
                }

                // Language (System / English / Arabic RTL)
                item {
                    GalaxyGlassCard(accentColor = cosmic.gold) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Translate,
                                contentDescription = null,
                                tint = cosmic.gold,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.settings_language_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = cosmic.gold,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val langs = listOf(
                                AppLanguage.SYSTEM to stringResource(R.string.settings_lang_system),
                                AppLanguage.EN to stringResource(R.string.settings_lang_en),
                                AppLanguage.AR to stringResource(R.string.settings_lang_ar)
                            )
                            langs.forEach { (lang, label) ->
                                val selected = prefs.appLanguage == lang
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        viewModel.setAppLanguage(lang)
                                        val needsRecreate = AppLocaleHelper.applyLanguage(context, lang)
                                        if (needsRecreate) onLanguageChangedRequiresRecreate()
                                    },
                                    label = { Text(label, fontSize = 12.sp) },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_lang_${lang.name.lowercase()}"),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = cosmic.gold.copy(alpha = 0.22f),
                                        selectedLabelColor = cosmic.textPrimary
                                    ),
                                    border = BorderStroke(1.dp, if (selected) cosmic.gold else cosmic.glassBorder)
                                )
                            }
                        }
                    }
                }

                // Temporary Cache Cleaner
                item {
                    GalaxyGlassCard(accentColor = cosmic.violet) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.CleaningServices,
                                contentDescription = null,
                                tint = cosmic.violet,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.storage_clean_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = cosmic.violet,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.storage_clean_desc),
                            fontSize = 12.sp,
                            color = cosmic.textSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        CosmicOutlinedButton(
                            text = stringResource(R.string.storage_clean_btn),
                            icon = Icons.Default.CleaningServices,
                            accentColor = cosmic.violet,
                            onClick = { viewModel.clearTempWorkspace() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("clear_cache_button")
                        )
                        cacheCleanBytes?.let { freed ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (freed > 0L) {
                                    stringResource(R.string.storage_clean_result_fmt, formatFileSize(freed))
                                } else {
                                    stringResource(R.string.storage_clean_already_clean)
                                },
                                fontSize = 12.sp,
                                color = cosmic.green,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // Clone Signing Keys Backup / Restore
                item {
                    GalaxyGlassCard(accentColor = cosmic.cyan) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Key,
                                contentDescription = null,
                                tint = cosmic.cyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.settings_keys_backup_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = cosmic.cyan,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.settings_keys_backup_desc),
                            fontSize = 12.sp,
                            color = cosmic.textSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CosmicOutlinedButton(
                                text = stringResource(R.string.settings_keys_backup_btn),
                                accentColor = cosmic.cyan,
                                enabled = true,
                                onClick = { createBackupLauncher.launch("apkforge-keys-backup.json") },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_backup_keys_button")
                            )
                            CosmicOutlinedButton(
                                text = stringResource(R.string.settings_keys_restore_btn),
                                accentColor = cosmic.gold,
                                enabled = true,
                                onClick = { openBackupLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*")) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_restore_keys_button")
                            )
                        }
                    }
                }

                // Digits formatting preference
                item {
                    GalaxyGlassCard(accentColor = cosmic.cyan) {
                        Text(
                            text = stringResource(R.string.settings_digits_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = cosmic.cyan,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val styles = listOf(
                                com.example.apkforge.data.prefs.DigitStyle.AUTO to stringResource(R.string.settings_digits_auto),
                                com.example.apkforge.data.prefs.DigitStyle.WESTERN to stringResource(R.string.settings_digits_western),
                                com.example.apkforge.data.prefs.DigitStyle.ARABIC_INDIC to stringResource(R.string.settings_digits_arabic)
                            )
                            styles.forEach { (style, label) ->
                                val selected = prefs.digitStyle == style
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.setDigitStyle(style) },
                                    label = { Text(label, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = cosmic.cyan.copy(alpha = 0.22f),
                                        selectedLabelColor = cosmic.textPrimary
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_digits_${style.name.lowercase()}")
                                )
                            }
                        }
                    }
                }

                // In-App GitHub Releases Updater Settings
                item {
                    val updateState by com.example.apkforge.updater.UpdateStateBus.state.collectAsState()
                    val lastCheckedText = if (prefs.lastUpdateCheckMs > 0L) {
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                            .format(java.util.Date(prefs.lastUpdateCheckMs))
                    } else {
                        stringResource(R.string.updater_never_checked)
                    }
                    GalaxyGlassCard(accentColor = cosmic.violet) {
                        Text(
                            text = stringResource(R.string.updater_settings_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = cosmic.violet,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.updater_settings_auto_check),
                                    fontSize = 13.sp,
                                    color = cosmic.textPrimary
                                )
                                Text(
                                    text = if (prefs.lastUpdateCheckMs > 0L) {
                                        stringResource(R.string.updater_last_checked_fmt, lastCheckedText)
                                    } else lastCheckedText,
                                    fontSize = 12.sp,
                                    color = cosmic.textMuted
                                )
                            }
                            Switch(
                                checked = prefs.autoCheckUpdates,
                                onCheckedChange = { viewModel.setAutoCheckUpdates(it) },
                                modifier = Modifier.testTag("settings_auto_check_updates_switch")
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.updater_settings_wifi_only),
                                fontSize = 13.sp,
                                color = cosmic.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = prefs.updateWifiOnly,
                                onCheckedChange = { viewModel.setUpdateWifiOnly(it) },
                                modifier = Modifier.testTag("settings_wifi_only_updates_switch")
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.updater_settings_prereleases),
                                fontSize = 13.sp,
                                color = cosmic.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = prefs.includePrereleases,
                                onCheckedChange = { viewModel.setIncludePrereleases(it) },
                                modifier = Modifier.testTag("settings_prereleases_switch")
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        CosmicOutlinedButton(
                            text = if (updateState.isChecking) {
                                stringResource(R.string.tool_working)
                            } else {
                                stringResource(R.string.updater_settings_check_now)
                            },
                            accentColor = cosmic.violet,
                            enabled = !updateState.isChecking,
                            onClick = { viewModel.checkForAppUpdatesNow() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_check_updates_button")
                        )
                        updateState.statusMessage?.let { msg ->
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(msg, fontSize = 12.sp, color = cosmic.green)
                        }
                        updateState.errorMessage?.let { err ->
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(err, fontSize = 12.sp, color = cosmic.rose)
                        }
                    }
                }

                // Contact the Developer directly at bottom of Settings
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                    ) {
                        HorizontalDivider(
                            color = cosmic.glassBorder.copy(alpha = 0.55f),
                            thickness = 1.dp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(R.string.contact_dev_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = cosmic.textPrimary,
                            modifier = Modifier.testTag("contact_dev_title")
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.contact_dev_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = cosmic.textSecondary
                        )
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ContactChannelCard(
                            appLabel = whatsappLabel,
                            contactValue = ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY,
                            iconRes = R.drawable.ic_whatsapp,
                            accentColor = Color(0xFF25D366),
                            forceLtrValue = true,
                            accessibilityDescription = whatsappCd,
                            testTag = "contact_whatsapp_card",
                            onClick = {
                                val launched = ContactDeveloperIntentHelper.launchWhatsApp(context)
                                if (!launched) {
                                    ContactDeveloperIntentHelper.copyToClipboard(
                                        context,
                                        whatsappLabel,
                                        ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY
                                    )
                                    scope.launch {
                                        snackbarHostState.showSnackbar(whatsappCopiedFallback)
                                    }
                                }
                            },
                            onLongClick = {
                                ContactDeveloperIntentHelper.copyToClipboard(
                                    context,
                                    whatsappLabel,
                                    ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar(copiedWhatsapp)
                                }
                            }
                        )

                        ContactChannelCard(
                            appLabel = gmailLabel,
                            contactValue = ContactDeveloperIntentHelper.DEVELOPER_EMAIL,
                            iconRes = R.drawable.ic_gmail,
                            accentColor = Color(0xFFEA4335),
                            forceLtrValue = true,
                            accessibilityDescription = gmailCd,
                            testTag = "contact_gmail_card",
                            onClick = {
                                val launched = ContactDeveloperIntentHelper.launchEmail(context, versionInfo)
                                if (!launched) {
                                    ContactDeveloperIntentHelper.copyToClipboard(
                                        context,
                                        gmailLabel,
                                        ContactDeveloperIntentHelper.DEVELOPER_EMAIL
                                    )
                                    scope.launch {
                                        snackbarHostState.showSnackbar(gmailCopiedFallback)
                                    }
                                }
                            },
                            onLongClick = {
                                ContactDeveloperIntentHelper.copyToClipboard(
                                    context,
                                    gmailLabel,
                                    ContactDeveloperIntentHelper.DEVELOPER_EMAIL
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar(copiedEmail)
                                }
                            }
                        )
                    }
                }

                // Developer photo: complete 768x780 JPEG, no crop/clip/tint/blur/overlay/scrim/caption
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.developer_photo),
                            contentDescription = stringResource(R.string.contact_dev_photo_cd),
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(768f / 780f)
                                .testTag("contact_developer_photo")
                        )
                    }
                }

                // App version directly beneath the photo (dynamically read from PackageManager)
                item {
                    Text(
                        text = stringResource(
                            R.string.contact_app_version_fmt,
                            versionInfo.versionName,
                            versionInfo.versionCode
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = ForgeMonoFontFamily,
                        color = cosmic.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("contact_app_version")
                    )
                }
            }
        }
    }

    val activeBackupMode = pendingBackupMode
    val activeBackupUri = pendingBackupUri
    if (activeBackupMode != null && activeBackupUri != null) {
        androidx.compose.runtime.DisposableEffect(context) {
            val window = (context as? android.app.Activity)?.window
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            onDispose {
                window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        AlertDialog(
            onDismissRequest = {
                pendingBackupMode = null
                pendingBackupUri = null
                passphraseInput = ""
                passphraseError = null
            },
            containerColor = cosmic.dialogSurface,
            title = {
                Text(
                    text = stringResource(
                        if (activeBackupMode == "BACKUP") R.string.keys_backup_passphrase_title
                        else R.string.keys_restore_passphrase_title
                    ),
                    color = cosmic.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = passphraseInput,
                        onValueChange = {
                            passphraseInput = it
                            passphraseError = null
                        },
                        label = { Text(stringResource(R.string.keys_backup_passphrase_hint)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        isError = passphraseError != null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("keys_backup_passphrase_input")
                    )
                    passphraseError?.let { err ->
                        Text(err, fontSize = 12.sp, color = cosmic.rose)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (passphraseInput.length < 6) {
                            passphraseError = backupEmptyPassErr
                            return@TextButton
                        }
                        val chars = passphraseInput.toCharArray()
                        passphraseInput = ""
                        val mode = activeBackupMode
                        val uri = activeBackupUri
                        pendingBackupMode = null
                        pendingBackupUri = null
                        passphraseError = null
                        if (mode == "BACKUP") {
                            viewModel.exportKeysBackup(chars, uri) { result ->
                                scope.launch {
                                    result.fold(
                                        onSuccess = { count ->
                                            snackbarHostState.showSnackbar(String.format(backupSuccessFmt, count))
                                        },
                                        onFailure = {
                                            snackbarHostState.showSnackbar(backupFailErr)
                                        }
                                    )
                                }
                            }
                        } else {
                            viewModel.importKeysBackup(chars, uri) { result ->
                                scope.launch {
                                    result.fold(
                                        onSuccess = { count ->
                                            snackbarHostState.showSnackbar(String.format(restoreSuccessFmt, count))
                                        },
                                        onFailure = {
                                            snackbarHostState.showSnackbar(restoreFailErr)
                                        }
                                    )
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("keys_backup_confirm_button")
                ) {
                    Text(
                        text = stringResource(
                            if (activeBackupMode == "BACKUP") R.string.settings_keys_backup_btn
                            else R.string.settings_keys_restore_btn
                        ),
                        color = cosmic.cyan,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingBackupMode = null
                        pendingBackupUri = null
                        passphraseInput = ""
                        passphraseError = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = cosmic.textSecondary)
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContactChannelCard(
    appLabel: String,
    contactValue: String,
    iconRes: Int,
    accentColor: Color,
    forceLtrValue: Boolean,
    accessibilityDescription: String,
    testTag: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val cosmic = CosmicTheme.colors
    val shape = RoundedCornerShape(18.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale = if (isPressed) 0.985f else 1f

    val fillBrush = remember(accentColor, cosmic) {
        val bottom = if (cosmic.isDark) accentColor.copy(alpha = 0.11f) else cosmic.glassSurface.copy(alpha = 0.95f)
        Brush.verticalGradient(listOf(cosmic.glassElevated, bottom))
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .heightIn(min = 72.dp)
            .clip(shape)
            .background(fillBrush, shape)
            .border(BorderStroke(1.dp, accentColor.copy(alpha = if (cosmic.isDark) 0.50f else 0.36f)), shape)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDescription
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(color = accentColor),
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(accentColor.copy(alpha = 0.14f))
                    .border(1.dp, accentColor.copy(alpha = 0.40f), RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp)
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = appLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = cosmic.textPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                if (forceLtrValue) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = contactValue,
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontFamily = ForgeMonoFontFamily,
                                color = cosmic.textSecondary,
                                textDirection = TextDirection.Ltr
                            )
                        )
                    }
                } else {
                    Text(
                        text = contactValue,
                        fontSize = 14.sp,
                        fontFamily = ForgeMonoFontFamily,
                        color = cosmic.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
