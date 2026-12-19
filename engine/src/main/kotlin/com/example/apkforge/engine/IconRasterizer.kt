package com.example.apkforge.engine

import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape

/**
 * Pure-JVM abstraction for raster launcher icon transformation (PNG / WebP) and baked shape masks.
 * Implemented on Android using BitmapFactory/Canvas in :app so :engine stays 100% pure JVM.
 */
interface IconRasterizer {
    fun transformIcon(
        rawBytes: ByteArray,
        entryName: String,
        mode: IconLookMode,
        colorArgb: Int,
        tintIntensity: Float = 0.72f,
        shape: IconShape = IconShape.ORIGINAL
    ): ByteArray?

    fun renderCustomIcon(
        customImageBytes: ByteArray,
        entryName: String,
        origEntryBytes: ByteArray? = null,
        shape: IconShape = IconShape.ORIGINAL
    ): ByteArray? = null

    fun bakeShapedIcon(
        foregroundBytes: ByteArray?,
        backgroundBytes: ByteArray?,
        backgroundColorArgb: Int?,
        mode: IconLookMode,
        accentColorArgb: Int,
        tintIntensity: Float = 0.72f,
        shape: IconShape = IconShape.ORIGINAL,
        targetSizePx: Int = 192,
        customImageBytes: ByteArray? = null
    ): ByteArray? = null
}
