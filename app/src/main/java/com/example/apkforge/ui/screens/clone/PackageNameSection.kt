package com.example.apkforge.ui.screens.clone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.delete
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.engine.ContactDeveloperIntentHelper
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * InputTransformation allowing only valid Android package identifier characters
 * (ASCII letters, digits, '.', '_') without whitespace or caret jumps.
 */
internal val PackageIdInputTransformation = InputTransformation {
    val src = asCharSequence()
    var i = src.length - 1
    while (i >= 0) {
        val ch = src[i]
        val allowed = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '.' || ch == '_'
        if (!allowed) {
            delete(i, i + 1)
        }
        i--
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PackageNameSection(
    originalPackageName: String,
    packageIdState: TextFieldState,
    packageValidationText: String?,
    isPackageSameAsOriginal: Boolean,
    isTargetAlreadyInstalled: Boolean,
    pkgCopiedBanner: Boolean,
    onClearCopiedBanner: () -> Unit,
    onCopied: () -> Unit,
    onGenerateNew: () -> Unit
) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val targetPackageId = packageIdState.text.toString()

    GalaxyGlassCard(accentColor = cosmic.gold) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.clone_identity_section),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = cosmic.gold
            )

            // Always isolate package ID input as LTR so horizontal caret scrolling works inside RTL locales.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(
                    state = packageIdState,
                    inputTransformation = PackageIdInputTransformation,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = { Text(stringResource(R.string.clone_target_id_label)) },
                    isError = packageValidationText != null || isPackageSameAsOriginal,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Ascii
                    ),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val current = packageIdState.text.toString()
                                if (current.isNotBlank()) {
                                    ContactDeveloperIntentHelper.copyToClipboard(
                                        context,
                                        "Package ID",
                                        current
                                    )
                                    onCopied()
                                }
                            },
                            modifier = Modifier.testTag("copy_package_id_button")
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = stringResource(R.string.clone_copy_package_id),
                                tint = cosmic.cyan
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .bringIntoViewRequester(bringIntoViewRequester)
                        .onFocusEvent { fs ->
                            if (fs.isFocused) {
                                onClearCopiedBanner()
                                scope.launch { bringIntoViewRequester.bringIntoView() }
                            }
                        }
                        .testTag("target_package_id_input"),
                    textStyle = TextStyle(
                        fontFamily = ForgeMonoFontFamily,
                        textDirection = TextDirection.Ltr,
                        textAlign = TextAlign.Left,
                        color = cosmic.textPrimary
                    ),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = cosmic.gold,
                        unfocusedBorderColor = cosmic.glassBorder
                    )
                )
            }
            when {
                pkgCopiedBanner -> Text(stringResource(R.string.clone_pkg_copied), color = cosmic.cyan, fontSize = 12.sp)
                packageValidationText != null -> Text(packageValidationText, color = cosmic.rose, fontSize = 12.sp)
                isPackageSameAsOriginal -> Text(stringResource(R.string.clone_pkg_must_differ), color = cosmic.rose, fontSize = 12.sp)
                isTargetAlreadyInstalled -> Text(stringResource(R.string.clone_pkg_already_installed, targetPackageId), color = cosmic.gold, fontSize = 12.sp)
                else -> Text(stringResource(R.string.clone_pkg_ready), color = cosmic.green, fontSize = 12.sp)
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CosmicOutlinedButton(
                    text = stringResource(R.string.clone_pkg_generate_new),
                    accentColor = cosmic.green,
                    onClick = {
                        onClearCopiedBanner()
                        onGenerateNew()
                    },
                    modifier = Modifier.testTag("pkg_generate_new_button")
                )
                CosmicOutlinedButton(
                    text = "+.clone",
                    accentColor = cosmic.cyan,
                    onClick = {
                        onClearCopiedBanner()
                        packageIdState.setTextAndPlaceCursorAtEnd("${originalPackageName}.clone")
                    }
                )
                CosmicOutlinedButton(
                    text = "+.dual",
                    accentColor = cosmic.violet,
                    onClick = {
                        onClearCopiedBanner()
                        packageIdState.setTextAndPlaceCursorAtEnd("${originalPackageName}.dual")
                    }
                )
                CosmicOutlinedButton(
                    text = "+rand",
                    accentColor = cosmic.gold,
                    onClick = {
                        onClearCopiedBanner()
                        val randomSuffix = UUID.randomUUID().toString().replace("-", "").take(4)
                        packageIdState.setTextAndPlaceCursorAtEnd("${originalPackageName}.c$randomSuffix")
                    }
                )
            }
        }
    }
}
