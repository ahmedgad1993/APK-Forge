package com.example.apkforge.ui.screens.clone

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape

/**
 * Configuration state holder for Clone Options, persisted cleanly through a [Saver]
 * with zero writes during composition.
 */
@Stable
class CloneOptionsState(
    initialPackageId: String,
    initialLabel: String,
    initialLookMode: IconLookMode,
    initialShape: IconShape,
    initialAccentHex: String,
    initialTintIntensity: Float,
    initialBgHex: String?,
    initialEditingBg: Boolean = false,
    initialCustomIconPath: String? = null,
    initialCopiesCount: Int = 1
) {
    val packageIdState: TextFieldState = TextFieldState(initialText = initialPackageId)
    val appLabelState: TextFieldState = TextFieldState(initialText = initialLabel)

    var targetPackageId: String
        get() = packageIdState.text.toString()
        set(value) {
            if (packageIdState.text.toString() != value) {
                packageIdState.setTextAndPlaceCursorAtEnd(value)
            }
        }

    var targetLabel: String
        get() = appLabelState.text.toString()
        set(value) {
            if (appLabelState.text.toString() != value) {
                appLabelState.setTextAndPlaceCursorAtEnd(value)
            }
        }

    var iconLookMode by mutableStateOf(initialLookMode)
    var iconShape by mutableStateOf(initialShape)
    var selectedAccentHex by mutableStateOf(initialAccentHex)
    var tintIntensity by mutableFloatStateOf(initialTintIntensity)
    var selectedBgHex by mutableStateOf(initialBgHex)
    var editingBackgroundColor by mutableStateOf(initialEditingBg)
    var customIconPath by mutableStateOf(initialCustomIconPath)
    var copiesCount by mutableIntStateOf(initialCopiesCount.coerceIn(1, 20))
    var startIndex by mutableIntStateOf(1)
    var useDotCloneSuffix by mutableStateOf(false)
    var autoVaryHue by mutableStateOf(true)
    var sharedKeyForBatch by mutableStateOf(false)
    var installAfterBuild by mutableStateOf(false)

    fun setPackageIdProgrammatic(value: String) {
        packageIdState.setTextAndPlaceCursorAtEnd(value)
    }

    fun setLabelProgrammatic(value: String) {
        appLabelState.setTextAndPlaceCursorAtEnd(value)
    }

    companion object {
        val Saver: Saver<CloneOptionsState, Any> = listSaver(
            save = { state ->
                listOf(
                    state.packageIdState.text.toString(),
                    state.appLabelState.text.toString(),
                    state.iconLookMode.name,
                    state.iconShape.name,
                    state.selectedAccentHex,
                    state.tintIntensity,
                    state.selectedBgHex.orEmpty(),
                    state.editingBackgroundColor,
                    state.customIconPath.orEmpty(),
                    state.copiesCount,
                    state.startIndex,
                    state.useDotCloneSuffix,
                    state.autoVaryHue,
                    state.sharedKeyForBatch,
                    state.installAfterBuild
                )
            },
            restore = { saved ->
                CloneOptionsState(
                    initialPackageId = saved[0] as String,
                    initialLabel = saved[1] as String,
                    initialLookMode = runCatching { IconLookMode.valueOf(saved[2] as String) }
                        .getOrDefault(IconLookMode.SAFE_ZONE_BADGE),
                    initialShape = runCatching { IconShape.valueOf(saved[3] as String) }
                        .getOrDefault(IconShape.ORIGINAL),
                    initialAccentHex = saved[4] as String,
                    initialTintIntensity = saved[5] as Float,
                    initialBgHex = (saved[6] as String).ifEmpty { null },
                    initialEditingBg = saved[7] as Boolean,
                    initialCustomIconPath = (saved[8] as String).ifEmpty { null },
                    initialCopiesCount = (saved.getOrNull(9) as? Int) ?: 1
                ).apply {
                    startIndex = (saved.getOrNull(10) as? Int)?.coerceIn(1, 999) ?: 1
                    useDotCloneSuffix = (saved.getOrNull(11) as? Boolean) ?: false
                    autoVaryHue = (saved.getOrNull(12) as? Boolean) ?: true
                    sharedKeyForBatch = (saved.getOrNull(13) as? Boolean) ?: false
                    installAfterBuild = (saved.getOrNull(14) as? Boolean) ?: false
                }
            }
        )
    }
}

@Composable
fun rememberCloneOptionsState(
    pkgKey: String,
    initialPackageId: String,
    initialLabel: String,
    initialLookMode: IconLookMode = IconLookMode.SAFE_ZONE_BADGE,
    initialShape: IconShape = IconShape.ORIGINAL,
    initialAccentHex: String = "#22D3EE",
    initialTintIntensity: Float = 0.72f,
    initialBgHex: String? = null
): CloneOptionsState {
    return rememberSaveable(pkgKey, saver = CloneOptionsState.Saver) {
        CloneOptionsState(
            initialPackageId = initialPackageId,
            initialLabel = initialLabel,
            initialLookMode = initialLookMode,
            initialShape = initialShape,
            initialAccentHex = initialAccentHex,
            initialTintIntensity = initialTintIntensity,
            initialBgHex = initialBgHex
        )
    }
}
