package com.example.apkforge.ui.components

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CosmicTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Process-wide LRU cache for APK / installed-clone launcher icons keyed by
 * package ID or APK path + lastModified timestamp. Loaded strictly off-main-thread.
 */
object CloneApkIconCache {
    private val cache = object : LruCache<String, Bitmap>(48) {}

    fun get(key: String): Bitmap? = cache.get(key)

    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }

    fun clear() {
        cache.evictAll()
    }

    suspend fun loadIconBitmap(
        context: Context,
        apkPath: String?,
        packageName: String,
        sizePx: Int = 160
    ): Bitmap? = withContext(Dispatchers.IO) {
        val file = apkPath?.takeIf { it.isNotBlank() }?.let { File(it) }
        val lastMod = if (file != null && file.exists()) file.lastModified() else 0L
        val key = "${packageName}|${apkPath.orEmpty()}|$lastMod"
        cache.get(key)?.let { cached ->
            if (!cached.isRecycled) return@withContext cached
        }

        val pm = context.packageManager
        val drawable: Drawable? = runCatching {
            if (packageName.isNotBlank()) {
                pm.getApplicationIcon(packageName)
            } else {
                null
            }
        }.getOrNull() ?: runCatching {
            if (file != null && file.exists() && file.length() > 0L) {
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageArchiveInfo(
                        file.absolutePath,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(file.absolutePath, 0)
                }
                val appInfo = pkgInfo?.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = file.absolutePath
                    appInfo.publicSourceDir = file.absolutePath
                    appInfo.loadIcon(pm)
                } else {
                    null
                }
            } else {
                null
            }
        }.getOrNull()

        val rendered = drawable?.let { d -> drawableToBitmap(d, sizePx) }
        if (rendered != null) {
            cache.put(key, rendered)
        }
        rendered
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap? = runCatching {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        bmp
    }.getOrNull()
}

/**
 * Shared rounded-mask app icon rendered from an installed clone or built APK file.
 * Used in both ResultStep header and My Clones list cards.
 */
@Composable
fun CloneAppIcon(
    apkPath: String?,
    packageName: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    cornerRadius: Dp = 12.dp
) {
    val context = LocalContext.current
    val cosmic = CosmicTheme.colors
    val iconBitmap by produceState<Bitmap?>(initialValue = null, apkPath, packageName) {
        value = CloneApkIconCache.loadIconBitmap(
            context = context,
            apkPath = apkPath,
            packageName = packageName
        )
    }

    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(cosmic.codeSurface)
            .border(1.dp, cosmic.glassBorder, shape),
        contentAlignment = Alignment.Center
    ) {
        val bmp = iconBitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Default.Android,
                contentDescription = contentDescription,
                tint = cosmic.cyan,
                modifier = Modifier.size(size * 0.56f)
            )
        }
    }
}
