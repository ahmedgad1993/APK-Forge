package com.example.apkforge.data.prefs

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.apkforge.engine.IconPaletteHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Locale

private val Context.apkForgeDataStore: DataStore<Preferences> by preferencesDataStore(name = "apkforge_prefs")

enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT
}

enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    EN("en"),
    AR("ar")
}

enum class DigitStyle {
    AUTO,
    WESTERN,
    ARABIC_INDIC
}

enum class AppPickerFilter {
    USER,
    SYSTEM,
    BOTH
}

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val digitStyle: DigitStyle = DigitStyle.WESTERN,
    val recentColors: List<String> = emptyList(),
    val appPickerFilter: AppPickerFilter = AppPickerFilter.USER,
    val lastIconLookMode: String = "SAFE_ZONE_BADGE",
    val lastIconShape: String = "ORIGINAL",
    val lastAccentColorHex: String = "#22D3EE",
    val lastBgColorHex: String? = null,
    val lastTintIntensity: Float = 0.72f,
    val autoCheckUpdates: Boolean = true,
    val updateWifiOnly: Boolean = false,
    val includePrereleases: Boolean = false,
    val lastUpdateCheckMs: Long = 0L,
    val dismissedUpdateVersion: String = "",
    val updateEtag: String = "",
    val cachedAvailableUpdateJson: String = "",
    val downloadedUpdateApkPath: String = "",
    val downloadedUpdateVersion: String = "",
    val lastInstalledVersionCode: Long = 0L,
    val lastQuickClonePackage: String = "",
    val lastQuickCloneLabel: String = ""
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val DIGIT_STYLE = stringPreferencesKey("digit_style")
        val RECENT_COLORS = stringPreferencesKey("recent_colors")
        val APP_PICKER_FILTER = stringPreferencesKey("app_picker_filter")
        val LAST_ICON_LOOK_MODE = stringPreferencesKey("last_icon_look_mode")
        val LAST_ICON_SHAPE = stringPreferencesKey("last_icon_shape")
        val LAST_ACCENT_COLOR_HEX = stringPreferencesKey("last_accent_color_hex")
        val LAST_BG_COLOR_HEX = stringPreferencesKey("last_bg_color_hex")
        val LAST_TINT_INTENSITY = stringPreferencesKey("last_tint_intensity")
        val AUTO_CHECK_UPDATES = booleanPreferencesKey("auto_check_updates")
        val UPDATE_WIFI_ONLY = booleanPreferencesKey("update_wifi_only")
        val INCLUDE_PRERELEASES = booleanPreferencesKey("include_prereleases")
        val LAST_UPDATE_CHECK_MS = longPreferencesKey("last_update_check_ms")
        val DISMISSED_UPDATE_VERSION = stringPreferencesKey("dismissed_update_version")
        val UPDATE_ETAG = stringPreferencesKey("update_etag")
        val CACHED_AVAILABLE_UPDATE_JSON = stringPreferencesKey("cached_available_update_json")
        val DOWNLOADED_UPDATE_APK_PATH = stringPreferencesKey("downloaded_update_apk_path")
        val DOWNLOADED_UPDATE_VERSION = stringPreferencesKey("downloaded_update_version")
        val LAST_INSTALLED_VERSION_CODE = longPreferencesKey("last_installed_version_code")
        val LAST_QUICK_CLONE_PACKAGE = stringPreferencesKey("last_quick_clone_package")
        val LAST_QUICK_CLONE_LABEL = stringPreferencesKey("last_quick_clone_label")
    }

    val preferencesFlow: Flow<UserPreferences> = context.apkForgeDataStore.data.map { prefs ->
        val theme = runCatching {
            ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
        }.getOrDefault(ThemeMode.SYSTEM)
        val dynamic = prefs[Keys.DYNAMIC_COLOR] ?: true
        val lang = runCatching {
            AppLanguage.valueOf(prefs[Keys.APP_LANGUAGE] ?: AppLanguage.SYSTEM.name)
        }.getOrDefault(AppLanguage.SYSTEM)
        val digitStyle = runCatching {
            DigitStyle.valueOf(prefs[Keys.DIGIT_STYLE] ?: DigitStyle.WESTERN.name)
        }.getOrDefault(DigitStyle.WESTERN)
        val pickerFilter = runCatching {
            AppPickerFilter.valueOf(prefs[Keys.APP_PICKER_FILTER] ?: AppPickerFilter.USER.name)
        }.getOrDefault(AppPickerFilter.USER)
        val colors = prefs[Keys.RECENT_COLORS]
            ?.split(',')
            ?.mapNotNull { hex -> IconPaletteHelper.parseHexOrNull(hex)?.let { IconPaletteHelper.argbToHex(it) } }
            ?.distinct()
            ?.take(MAX_RECENT_COLORS)
            .orEmpty()
        val lastAccent = IconPaletteHelper.parseHexOrNull(prefs[Keys.LAST_ACCENT_COLOR_HEX])
            ?.let { IconPaletteHelper.argbToHex(it) }
            ?: "#22D3EE"
        val lastBg = IconPaletteHelper.parseHexOrNull(prefs[Keys.LAST_BG_COLOR_HEX])
            ?.let { IconPaletteHelper.argbToHex(it) }
        val lastTint = prefs[Keys.LAST_TINT_INTENSITY]?.toFloatOrNull()?.coerceIn(0.2f, 1.0f) ?: 0.72f
        UserPreferences(
            themeMode = theme,
            dynamicColor = dynamic,
            appLanguage = lang,
            digitStyle = digitStyle,
            recentColors = colors,
            appPickerFilter = pickerFilter,
            lastIconLookMode = prefs[Keys.LAST_ICON_LOOK_MODE] ?: "SAFE_ZONE_BADGE",
            lastIconShape = prefs[Keys.LAST_ICON_SHAPE] ?: "ORIGINAL",
            lastAccentColorHex = lastAccent,
            lastBgColorHex = lastBg,
            lastTintIntensity = lastTint,
            autoCheckUpdates = prefs[Keys.AUTO_CHECK_UPDATES] ?: true,
            updateWifiOnly = prefs[Keys.UPDATE_WIFI_ONLY] ?: false,
            includePrereleases = prefs[Keys.INCLUDE_PRERELEASES] ?: false,
            lastUpdateCheckMs = prefs[Keys.LAST_UPDATE_CHECK_MS] ?: 0L,
            dismissedUpdateVersion = prefs[Keys.DISMISSED_UPDATE_VERSION].orEmpty(),
            updateEtag = prefs[Keys.UPDATE_ETAG].orEmpty(),
            cachedAvailableUpdateJson = prefs[Keys.CACHED_AVAILABLE_UPDATE_JSON].orEmpty(),
            downloadedUpdateApkPath = prefs[Keys.DOWNLOADED_UPDATE_APK_PATH].orEmpty(),
            downloadedUpdateVersion = prefs[Keys.DOWNLOADED_UPDATE_VERSION].orEmpty(),
            lastInstalledVersionCode = prefs[Keys.LAST_INSTALLED_VERSION_CODE] ?: 0L,
            lastQuickClonePackage = prefs[Keys.LAST_QUICK_CLONE_PACKAGE].orEmpty(),
            lastQuickCloneLabel = prefs[Keys.LAST_QUICK_CLONE_LABEL].orEmpty()
        )
    }

    suspend fun getSnapshot(): UserPreferences = preferencesFlow.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.APP_LANGUAGE] = language.name }
    }

    suspend fun setDigitStyle(style: DigitStyle) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.DIGIT_STYLE] = style.name }
    }

    suspend fun setAppPickerFilter(filter: AppPickerFilter) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.APP_PICKER_FILTER] = filter.name }
    }

    suspend fun setAutoCheckUpdates(enabled: Boolean) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.AUTO_CHECK_UPDATES] = enabled }
    }

    suspend fun setUpdateWifiOnly(enabled: Boolean) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.UPDATE_WIFI_ONLY] = enabled }
    }

    suspend fun setIncludePrereleases(enabled: Boolean) {
        context.apkForgeDataStore.edit { prefs -> prefs[Keys.INCLUDE_PRERELEASES] = enabled }
    }

    suspend fun recordUpdateCheck(timestampMs: Long, etag: String?) {
        context.apkForgeDataStore.edit { prefs ->
            prefs[Keys.LAST_UPDATE_CHECK_MS] = timestampMs
            if (etag != null) {
                prefs[Keys.UPDATE_ETAG] = etag
            }
        }
    }

    suspend fun saveAvailableUpdateJson(json: String, etag: String?, timestampMs: Long) {
        context.apkForgeDataStore.edit { prefs ->
            prefs[Keys.CACHED_AVAILABLE_UPDATE_JSON] = json
            prefs[Keys.LAST_UPDATE_CHECK_MS] = timestampMs
            if (etag != null) prefs[Keys.UPDATE_ETAG] = etag
        }
    }

    suspend fun clearAvailableUpdate(etag: String?, timestampMs: Long) {
        context.apkForgeDataStore.edit { prefs ->
            prefs.remove(Keys.CACHED_AVAILABLE_UPDATE_JSON)
            prefs.remove(Keys.DOWNLOADED_UPDATE_APK_PATH)
            prefs.remove(Keys.DOWNLOADED_UPDATE_VERSION)
            prefs[Keys.LAST_UPDATE_CHECK_MS] = timestampMs
            if (etag != null) prefs[Keys.UPDATE_ETAG] = etag
        }
    }

    suspend fun recordDownloadedUpdate(version: String, apkPath: String) {
        context.apkForgeDataStore.edit { prefs ->
            prefs[Keys.DOWNLOADED_UPDATE_VERSION] = version
            prefs[Keys.DOWNLOADED_UPDATE_APK_PATH] = apkPath
        }
    }

    suspend fun clearDownloadedUpdate() {
        context.apkForgeDataStore.edit { prefs ->
            prefs.remove(Keys.DOWNLOADED_UPDATE_APK_PATH)
            prefs.remove(Keys.DOWNLOADED_UPDATE_VERSION)
        }
    }

    suspend fun setLastInstalledVersionCode(versionCode: Long) {
        context.apkForgeDataStore.edit { prefs ->
            prefs[Keys.LAST_INSTALLED_VERSION_CODE] = versionCode
        }
    }

    suspend fun setDismissedUpdateVersion(version: String) {
        context.apkForgeDataStore.edit { prefs ->
            prefs[Keys.DISMISSED_UPDATE_VERSION] = version
        }
    }

    suspend fun recordLastQuickClone(packageName: String, label: String) {
        context.apkForgeDataStore.edit { prefs ->
            prefs[Keys.LAST_QUICK_CLONE_PACKAGE] = packageName
            prefs[Keys.LAST_QUICK_CLONE_LABEL] = label
        }
    }

    suspend fun saveLastIconStyle(
        lookMode: String,
        shape: String,
        accentHex: String?,
        bgHex: String?,
        tintIntensity: Float
    ) {
        context.apkForgeDataStore.edit { prefs ->
            prefs[Keys.LAST_ICON_LOOK_MODE] = lookMode
            prefs[Keys.LAST_ICON_SHAPE] = shape
            if (accentHex != null) {
                IconPaletteHelper.parseHexOrNull(accentHex)?.let {
                    prefs[Keys.LAST_ACCENT_COLOR_HEX] = IconPaletteHelper.argbToHex(it)
                }
            }
            if (bgHex != null) {
                IconPaletteHelper.parseHexOrNull(bgHex)?.let {
                    prefs[Keys.LAST_BG_COLOR_HEX] = IconPaletteHelper.argbToHex(it)
                }
            } else {
                prefs.remove(Keys.LAST_BG_COLOR_HEX)
            }
            prefs[Keys.LAST_TINT_INTENSITY] = tintIntensity.coerceIn(0.2f, 1.0f).toString()
        }
    }

    suspend fun recordRecentColor(hex: String) {
        val parsed = IconPaletteHelper.parseHexOrNull(hex) ?: return
        val normalized = IconPaletteHelper.argbToHex(parsed)
        context.apkForgeDataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_COLORS]
                ?.split(',')
                ?.mapNotNull { h -> IconPaletteHelper.parseHexOrNull(h)?.let { IconPaletteHelper.argbToHex(it) } }
                .orEmpty()
            val updated = (listOf(normalized) + current.filterNot { it == normalized }).take(MAX_RECENT_COLORS)
            prefs[Keys.RECENT_COLORS] = updated.joinToString(",")
        }
    }

    companion object {
        const val MAX_RECENT_COLORS = 8
    }
}

object AppLocaleHelper {

    fun applyLanguage(context: Context, language: AppLanguage): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = context.getSystemService(LocaleManager::class.java)
            val targetList = if (language == AppLanguage.SYSTEM || language.tag.isBlank()) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(language.tag)
            }
            localeManager?.applicationLocales = targetList
            false
        } else {
            applyLegacyResourcesLocale(context, language)
            true
        }
    }

    @Suppress("DEPRECATION")
    fun applyLegacyResourcesLocale(context: Context, language: AppLanguage) {
        if (language == AppLanguage.SYSTEM || language.tag.isBlank()) return
        val locale = Locale.forLanguageTag(language.tag)
        Locale.setDefault(locale)
        val config = context.resources.configuration
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        context.resources.updateConfiguration(config, context.resources.displayMetrics)
    }
}
