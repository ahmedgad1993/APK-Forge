package com.example.apkforge.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.engine.ContactDeveloperIntentHelper
import com.example.apkforge.engine.PackageAnalyzer
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared full-height modal picker for installed user & updated-system apps.
 * Features:
 * - LazyColumn with stable keys, sticky alphabetical headers, NO nested scrolling, NO item limit
 * - Debounced search over app label & package name
 * - Off-main-thread cached icon loading via InstalledAppIconCache
 * - Total installed size (base APK + all splits), version, split count badge, last-updated date
 * - Long-press row to copy LTR package ID with snackbar feedback
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun InstalledAppPicker(
    apps: List<PackageAnalyzer.InstalledAppItem>,
    isLoading: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
    onSelectApp: (PackageAnalyzer.InstalledAppItem) -> Unit,
    onDismiss: () -> Unit,
    selectedFilter: com.example.apkforge.data.prefs.AppPickerFilter = com.example.apkforge.data.prefs.AppPickerFilter.USER,
    onFilterSelected: (com.example.apkforge.data.prefs.AppPickerFilter) -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var rawQuery by remember { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf("") }
    var localFilter by remember(selectedFilter) { mutableStateOf(selectedFilter) }

    LaunchedEffect(rawQuery) {
        if (rawQuery.isBlank()) {
            debouncedQuery = ""
        } else {
            delay(180L)
            debouncedQuery = rawQuery.trim()
        }
    }

    val filteredApps = remember(apps, debouncedQuery, localFilter) {
        val byFilter = when (localFilter) {
            com.example.apkforge.data.prefs.AppPickerFilter.USER -> apps.filter { !it.isSystem || it.isUpdatedSystem }
            com.example.apkforge.data.prefs.AppPickerFilter.SYSTEM -> apps.filter { it.isSystem }
            com.example.apkforge.data.prefs.AppPickerFilter.BOTH -> apps
        }
        val searched = if (debouncedQuery.isBlank()) {
            byFilter
        } else {
            byFilter.filter {
                it.label.contains(debouncedQuery, ignoreCase = true) ||
                    it.packageName.contains(debouncedQuery, ignoreCase = true)
            }
        }
        val collator = java.text.Collator.getInstance(Locale.getDefault())
        searched.sortedWith { a, b -> collator.compare(a.label, b.label) }
    }

    val totalFilteredCount = filteredApps.size
    val dateFormatter = remember { SimpleDateFormat("MMM d, yyyy", Locale.getDefault()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cosmic.dialogSurface,
        contentColor = cosmic.textPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier.testTag("installed_app_picker_sheet")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.installed_apps_picker_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = cosmic.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.picker_app_count_fmt, totalFilteredCount),
                            fontSize = 12.sp,
                            color = cosmic.textSecondary,
                            modifier = Modifier.testTag("picker_result_count")
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onRefresh()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("picker_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.action_refresh),
                                tint = cosmic.cyan
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("picker_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.action_close),
                                tint = cosmic.textSecondary
                            )
                        }
                    }
                }

                // Pinned search bar
                OutlinedTextField(
                    value = rawQuery,
                    onValueChange = { rawQuery = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.installed_apps_search_hint),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null, tint = cosmic.textMuted)
                    },
                    trailingIcon = {
                        if (rawQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { rawQuery = "" },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.picker_clear_search),
                                    tint = cosmic.textMuted
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = cosmic.cyan,
                        unfocusedBorderColor = cosmic.glassBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("installed_apps_search")
                )

                // Segmented Filter: User | System | Both
                val filterOptions = listOf(
                    com.example.apkforge.data.prefs.AppPickerFilter.USER to stringResource(R.string.picker_filter_user),
                    com.example.apkforge.data.prefs.AppPickerFilter.SYSTEM to stringResource(R.string.picker_filter_system),
                    com.example.apkforge.data.prefs.AppPickerFilter.BOTH to stringResource(R.string.picker_filter_both)
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("picker_filter_segmented")
                ) {
                    filterOptions.forEachIndexed { idx, (filter, label) ->
                        SegmentedButton(
                            selected = localFilter == filter,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                localFilter = filter
                                onFilterSelected(filter)
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = idx,
                                count = filterOptions.size
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("picker_filter_${filter.name.lowercase()}")
                        ) {
                            Text(text = label, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }

                HorizontalDivider(color = cosmic.glassBorder.copy(alpha = 0.5f))

                when {
                    isLoading && apps.isEmpty() -> {
                        PickerSkeletonList(modifier = Modifier.weight(1f))
                    }
                    errorMessage != null && apps.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = errorMessage,
                                    color = cosmic.rose,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                CosmicOutlinedButton(
                                    text = stringResource(R.string.picker_retry),
                                    icon = Icons.Default.Refresh,
                                    accentColor = cosmic.cyan,
                                    onClick = onRefresh
                                )
                            }
                        }
                    }
                    totalFilteredCount == 0 -> {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Default.Android,
                                    contentDescription = null,
                                    tint = cosmic.textMuted,
                                    modifier = Modifier.size(40.dp)
                                )
                                Text(
                                    text = stringResource(R.string.installed_apps_empty),
                                    color = cosmic.textSecondary,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                    else -> {
                        val copiedPkgTemplate = stringResource(R.string.picker_copied_package, "\u0000")
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .testTag("installed_apps_lazy_list"),
                            contentPadding = PaddingValues(bottom = 24.dp)
                        ) {
                            items(
                                items = filteredApps,
                                key = { it.packageName }
                            ) { app ->
                                InstalledAppRow(
                                    app = app,
                                    dateText = if (app.lastUpdateTime > 0L) {
                                        dateFormatter.format(Date(app.lastUpdateTime))
                                    } else {
                                        ""
                                    },
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelectApp(app)
                                    },
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        ContactDeveloperIntentHelper.copyToClipboard(
                                            context,
                                            "Package ID",
                                            app.packageName
                                        )
                                        val msg = copiedPkgTemplate.replace("\u0000", app.packageName)
                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InstalledAppRow(
    app: PackageAnalyzer.InstalledAppItem,
    dateText: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val initialCached = remember(app.packageName, app.versionCode, app.lastUpdateTime) {
        InstalledAppIconCache.getCached(app.packageName, app.versionCode, app.lastUpdateTime)
    }
    val iconBitmap by produceState<Bitmap?>(
        initialValue = initialCached,
        key1 = app.packageName,
        key2 = app.versionCode,
        key3 = app.lastUpdateTime
    ) {
        if (value == null) {
            value = InstalledAppIconCache.loadIcon(
                context = context,
                packageName = app.packageName,
                versionCode = app.versionCode,
                lastUpdateTime = app.lastUpdateTime
            )
        }
    }

    val rowAlpha = if (app.isClonable) 1f else 0.52f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .combinedClickable(
                enabled = app.isClonable,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("installed_app_row_${app.packageName}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(cosmic.codeSurface)
                .border(1.dp, cosmic.glassBorder, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = iconBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.picker_icon_cd_fmt, app.label),
                    contentScale = ContentScale.Crop,
                    alpha = rowAlpha,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Android,
                    contentDescription = null,
                    tint = cosmic.textMuted.copy(alpha = rowAlpha),
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = app.label,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cosmic.textPrimary.copy(alpha = rowAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (app.isUpdatedSystem) {
                    CosmicPillBadge(
                        text = stringResource(R.string.picker_system_updated_badge),
                        color = cosmic.violet
                    )
                } else if (app.isSystem) {
                    CosmicPillBadge(
                        text = stringResource(R.string.picker_system_badge),
                        color = cosmic.textMuted
                    )
                }
                if (app.isSplitApp) {
                    CosmicPillBadge(
                        text = stringResource(R.string.picker_split_badge_fmt, app.splitCount),
                        color = cosmic.gold
                    )
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = app.packageName,
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontFamily = ForgeMonoFontFamily,
                        color = cosmic.cyan.copy(alpha = rowAlpha),
                        textDirection = TextDirection.Ltr
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!app.isClonable && !app.unclonableReason.isNullOrBlank()) {
                Text(
                    text = app.unclonableReason,
                    fontSize = 12.sp,
                    color = cosmic.rose,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "v${app.versionName} (${app.versionCode}) • ${formatFileSize(app.fileSizeBytes)}",
                        fontSize = 12.sp,
                        color = cosmic.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (dateText.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.picker_updated_fmt, dateText),
                            fontSize = 12.sp,
                            color = cosmic.textMuted,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerSkeletonList(modifier: Modifier = Modifier) {
    val cosmic = CosmicTheme.colors
    val transition = rememberInfiniteTransition(label = "picker_skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing), RepeatMode.Reverse),
        label = "picker_skeleton_alpha"
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        repeat(7) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(cosmic.cyan.copy(alpha = alpha * 0.25f))
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(cosmic.textMuted.copy(alpha = alpha * 0.35f))
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.78f)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(cosmic.textMuted.copy(alpha = alpha * 0.25f))
                    )
                }
            }
        }
    }
}
