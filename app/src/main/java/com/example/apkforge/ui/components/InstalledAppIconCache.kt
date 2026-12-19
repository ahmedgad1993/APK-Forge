package com.example.apkforge.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Memory-bounded LruCache of installed app launcher icons (sized by bitmap byte count).
 * Always decodes/rasterizes off the main thread so fast LazyColumn scrolling stays 60 fps.
 */
object InstalledAppIconCache {

    private const val MAX_CACHE_BYTES = 12 * 1024 * 1024 // 12 MB
    private const val ICON_SIZE_PX = 144

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun cacheKey(packageName: String, versionCode: Long, lastUpdateTime: Long): String =
        "$packageName@$versionCode@$lastUpdateTime"

    fun getCached(packageName: String, versionCode: Long, lastUpdateTime: Long): Bitmap? =
        cache.get(cacheKey(packageName, versionCode, lastUpdateTime))

    suspend fun loadIcon(
        context: Context,
        packageName: String,
        versionCode: Long,
        lastUpdateTime: Long
    ): Bitmap? {
        val key = cacheKey(packageName, versionCode, lastUpdateTime)
        cache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            cache.get(key)?.let { return@withContext it }
            val loaded = runCatching {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                drawableToBitmap(drawable, ICON_SIZE_PX)
            }.getOrNull()
            if (loaded != null) {
                cache.put(key, loaded)
            }
            loaded
        }
    }

    fun clear() {
        cache.evictAll()
    }

    private fun drawableToBitmap(drawable: Drawable, targetPx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            val bmp = drawable.bitmap
            if (bmp.width <= targetPx * 2 && bmp.height <= targetPx * 2) {
                return bmp
            }
            return Bitmap.createScaledBitmap(bmp, targetPx, targetPx, true)
        }
        val out = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        drawable.setBounds(0, 0, targetPx, targetPx)
        drawable.draw(canvas)
        return out
    }
}
