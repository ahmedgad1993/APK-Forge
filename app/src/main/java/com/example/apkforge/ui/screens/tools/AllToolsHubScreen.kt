package com.example.apkforge.ui.screens.tools

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.ui.components.CosmicSectionHeader
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.screens.AppRoute
import com.example.ui.theme.CosmicTheme

private data class ToolHubEntry(
    val groupRes: Int,
    val titleRes: Int,
    val descRes: Int,
    val route: AppRoute,
    val accent: Color
)

@Composable
fun AllToolsHubScreen(
    onNavigate: (AppRoute) -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    var query by remember { mutableStateOf("") }

    val allEntries = remember(cosmic) {
        listOf(
            // Inspect
            ToolHubEntry(R.string.tools_group_inspect, R.string.tool_inspector, R.string.tool_inspector_desc, AppRoute.ToolInspector, cosmic.cyan),
            ToolHubEntry(R.string.tools_group_inspect, R.string.tool_archive_browser, R.string.tool_archive_browser_desc, AppRoute.ToolArchiveBrowser, cosmic.gold),
            ToolHubEntry(R.string.tools_group_inspect, R.string.tool_compare_apks, R.string.tool_compare_apks_desc, AppRoute.ToolCompareApks, cosmic.cyan),
            ToolHubEntry(R.string.tools_group_inspect, R.string.tool_resource_viewer, R.string.tool_resource_viewer_desc, AppRoute.ToolResourceViewer, cosmic.violet),
            ToolHubEntry(R.string.tools_group_inspect, R.string.tool_installed_browser, R.string.tool_installed_browser_desc, AppRoute.ToolInstalledBrowser, cosmic.green),
            // Build
            ToolHubEntry(R.string.tools_group_build, R.string.tool_merge_splits, R.string.tool_merge_splits_desc, AppRoute.ToolMergeSplits, cosmic.gold),
            ToolHubEntry(R.string.tools_group_build, R.string.tool_manifest_editor, R.string.tool_manifest_editor_desc, AppRoute.ToolManifestEditor, cosmic.violet),
            ToolHubEntry(R.string.tools_group_build, R.string.tool_optimizer, R.string.tool_optimizer_desc, AppRoute.ToolOptimizer, cosmic.green),
            ToolHubEntry(R.string.tools_group_build, R.string.tool_icon_studio, R.string.tool_icon_studio_desc, AppRoute.ToolIconStudio, cosmic.gold),
            // Sign
            ToolHubEntry(R.string.tools_group_sign, R.string.tool_resign_align, R.string.tool_resign_align_desc, AppRoute.ToolResignAlign, cosmic.violet),
            ToolHubEntry(R.string.tools_group_sign, R.string.tool_cert_manager, R.string.tool_cert_manager_desc, AppRoute.ToolCertManager, cosmic.cyan),
            // Convert / Install / Extract
            ToolHubEntry(R.string.tools_group_convert, R.string.tool_extract_apk, R.string.tool_extract_apk_desc, AppRoute.ToolExtractApk, cosmic.green),
            ToolHubEntry(R.string.tools_group_convert, R.string.tool_install_bundle, R.string.tool_install_bundle_desc, AppRoute.ToolInstallBundle, cosmic.cyan)
        )
    }

    val needle = query.trim().lowercase()
    val groupOrder = listOf(
        R.string.tools_group_inspect,
        R.string.tools_group_build,
        R.string.tools_group_sign,
        R.string.tools_group_convert
    )

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = cosmic.textPrimary
                    )
                }
                Text(
                    text = stringResource(R.string.tools_all_button),
                    style = MaterialTheme.typography.titleLarge,
                    color = cosmic.textPrimary
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text(stringResource(R.string.tool_search_hint)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("all_tools_search_input")
            )
            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                groupOrder.forEach { groupRes ->
                    item(key = "group_$groupRes") {
                        val matching = allEntries.filter { entry ->
                            if (entry.groupRes != groupRes) return@filter false
                            val t = stringResource(entry.titleRes).lowercase()
                            val d = stringResource(entry.descRes).lowercase()
                            needle.isBlank() || t.contains(needle) || d.contains(needle)
                        }
                        if (matching.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                CosmicSectionHeader(title = stringResource(groupRes), accentColor = matching.first().accent)
                                matching.chunked(2).forEach { pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        pair.forEach { item ->
                                            GalaxyGlassCard(
                                                accentColor = item.accent,
                                                contentPadding = 12.dp,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 86.dp)
                                                    .clip(RoundedCornerShape(16.dp))
                                                    .clickable { onNavigate(item.route) }
                                                    .testTag("hub_tool_${item.route::class.simpleName}")
                                            ) {
                                                Text(
                                                    text = stringResource(item.titleRes),
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = cosmic.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = stringResource(item.descRes),
                                                    fontSize = 12.sp,
                                                    color = cosmic.textSecondary,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        if (pair.size == 1) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
