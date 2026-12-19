package com.example.apkforge.engine

import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Resolves exact launcher icon targets from AndroidManifest.xml + resources.arsc
 * (across <application> and launcher <activity>/<activity-alias> declarations, including
 * all density raster PNG/WebP icons and Android 8+ <adaptive-icon> layers) and applies
 * SAFE_ZONE_BADGE, TINT_RECOLOR, CUSTOM_IMAGE, background color overrides, and IconShape baking.
 */
object LauncherIconEngine {

    private const val ATTR_ID_FILL_COLOR = 0x01010404
    private const val ATTR_ID_PATH_DATA = 0x01010405

    data class IconTransformPlan(
        val rasterIconPaths: Set<String>,
        val vectorBadgePaths: Set<String>,
        val vectorTintPaths: Set<String>,
        val adaptiveXmlTintPaths: Set<String>,
        val xmlToCustomPngPaths: Map<String, String> = emptyMap(),
        val xmlToShapedPngPaths: Map<String, String> = emptyMap(),
        val primaryForegroundRasterPath: String? = null,
        val primaryBackgroundRasterPath: String? = null,
        val primaryAdaptiveBgColorArgb: Int? = null,
        val colorOverrides: Map<Int, Int>,
        val usedFallbackHeuristic: Boolean
    )

    fun buildTransformPlan(
        inZip: ApacheZipFile,
        iconResIds: Set<Int>,
        arscBytes: ByteArray?,
        mode: IconLookMode,
        accentColorArgb: Int,
        tintIntensity: Float = 0.72f,
        customBgColorArgb: Int? = null,
        shape: IconShape = IconShape.ORIGINAL
    ): IconTransformPlan {
        if (mode == IconLookMode.NONE && shape == IconShape.ORIGINAL && customBgColorArgb == null) {
            return IconTransformPlan(
                rasterIconPaths = emptySet(),
                vectorBadgePaths = emptySet(),
                vectorTintPaths = emptySet(),
                adaptiveXmlTintPaths = emptySet(),
                xmlToCustomPngPaths = emptyMap(),
                xmlToShapedPngPaths = emptyMap(),
                colorOverrides = emptyMap(),
                usedFallbackHeuristic = false
            )
        }

        val resolvedTopPaths = LinkedHashSet<String>()
        if (arscBytes != null && iconResIds.isNotEmpty()) {
            for (resId in iconResIds) {
                resolvedTopPaths.addAll(ArscParser.resolveFileResourcePaths(arscBytes, resId))
            }
        }

        val rasterPaths = LinkedHashSet<String>()
        val vectorBadgePaths = LinkedHashSet<String>()
        val vectorTintPaths = LinkedHashSet<String>()
        val adaptiveXmlTintPaths = LinkedHashSet<String>()
        val xmlToCustomPngPaths = LinkedHashMap<String, String>()
        val xmlToShapedPngPaths = LinkedHashMap<String, String>()
        val backgroundColorIds = LinkedHashSet<Int>()
        val monochromeColorIds = LinkedHashSet<Int>()
        var primaryForegroundRasterPath: String? = null
        var primaryBackgroundRasterPath: String? = null
        var primaryAdaptiveBgColorArgb: Int? = customBgColorArgb

        for (path in resolvedTopPaths) {
            val lower = path.lowercase(Locale.US)
            when {
                isRasterFile(lower) && !lower.contains("monochrome") -> {
                    rasterPaths.add(path)
                    if (primaryForegroundRasterPath == null) primaryForegroundRasterPath = path
                }
                lower.endsWith(".xml") -> {
                    val entry = inZip.getEntry(path) ?: continue
                    val xmlBytes = inZip.getInputStream(entry).use { ZipSafety.readBytesBounded(it) }
                    if (!runCatching { ResXmlDocument.isResXmlBlock(xmlBytes) }.getOrDefault(false)) continue

                    val doc = ResXmlDocument().apply { readBytes(ByteArrayInputStream(xmlBytes)) }
                    val root = doc.documentElement ?: continue
                    when (root.name) {
                        "adaptive-icon" -> {
                            var hasInlineBgColor = false
                            var inlineBgData: Int? = null
                            val children = root.elements
                            while (children.hasNext()) {
                                val child = children.next()
                                val drawableAttr = child.searchAttributeByName("drawable") ?: continue
                                when (child.name) {
                                    "foreground" -> {
                                        if (drawableAttr.valueType == ValueType.REFERENCE && drawableAttr.data != 0) {
                                            val fgPaths = ArscParser.resolveFileResourcePaths(arscBytes, drawableAttr.data)
                                            for (fg in fgPaths) {
                                                val fgLow = fg.lowercase(Locale.US)
                                                if (isRasterFile(fgLow)) {
                                                    rasterPaths.add(fg)
                                                    if (primaryForegroundRasterPath == null) {
                                                        primaryForegroundRasterPath = fg
                                                    } else if (fgLow.contains("xxxhdpi") || fgLow.contains("xxhdpi")) {
                                                        primaryForegroundRasterPath = fg
                                                    }
                                                } else if (fgLow.endsWith(".xml")) {
                                                    when (mode) {
                                                        IconLookMode.SAFE_ZONE_BADGE -> vectorBadgePaths.add(fg)
                                                        IconLookMode.TINT_RECOLOR -> vectorTintPaths.add(fg)
                                                        IconLookMode.CUSTOM_IMAGE -> {
                                                            xmlToCustomPngPaths[fg] = fg.substringBeforeLast('.') + ".png"
                                                        }
                                                        IconLookMode.NONE -> Unit
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    "background" -> {
                                        if (drawableAttr.valueType == ValueType.REFERENCE && drawableAttr.data != 0) {
                                            val bgPaths = ArscParser.resolveFileResourcePaths(arscBytes, drawableAttr.data)
                                            if (bgPaths.isEmpty()) {
                                                backgroundColorIds.add(drawableAttr.data)
                                            } else {
                                                for (bg in bgPaths) {
                                                    val bgLow = bg.lowercase(Locale.US)
                                                    if (isRasterFile(bgLow) && primaryBackgroundRasterPath == null) {
                                                        primaryBackgroundRasterPath = bg
                                                    }
                                                    if (mode == IconLookMode.TINT_RECOLOR || customBgColorArgb != null) {
                                                        if (isRasterFile(bgLow)) {
                                                            rasterPaths.add(bg)
                                                        } else if (bgLow.endsWith(".xml")) {
                                                            vectorTintPaths.add(bg)
                                                        }
                                                    }
                                                }
                                            }
                                        } else if (drawableAttr.valueType?.isColor == true) {
                                            inlineBgData = normalizeOpaqueColor(drawableAttr.valueType, drawableAttr.data)
                                            if (mode == IconLookMode.TINT_RECOLOR || customBgColorArgb != null) {
                                                hasInlineBgColor = true
                                            }
                                        }
                                    }
                                    "monochrome" -> {
                                        if (drawableAttr.valueType == ValueType.REFERENCE && drawableAttr.data != 0) {
                                            monochromeColorIds.add(drawableAttr.data)
                                        }
                                    }
                                }
                            }
                            if (primaryAdaptiveBgColorArgb == null && inlineBgData != null) {
                                primaryAdaptiveBgColorArgb = inlineBgData
                            }
                            if (shape != IconShape.ORIGINAL) {
                                xmlToShapedPngPaths[path] = path.substringBeforeLast('.') + ".png"
                            } else if (hasInlineBgColor) {
                                adaptiveXmlTintPaths.add(path)
                            }
                        }
                        "vector" -> {
                            if (shape != IconShape.ORIGINAL) {
                                xmlToShapedPngPaths[path] = path.substringBeforeLast('.') + ".png"
                            } else {
                                when (mode) {
                                    IconLookMode.SAFE_ZONE_BADGE -> vectorBadgePaths.add(path)
                                    IconLookMode.TINT_RECOLOR -> vectorTintPaths.add(path)
                                    IconLookMode.CUSTOM_IMAGE -> {
                                        xmlToCustomPngPaths[path] = path.substringBeforeLast('.') + ".png"
                                    }
                                    IconLookMode.NONE -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }

        // Fallback only when no ARSC/manifest icon paths resolved at all
        var usedFallback = false
        if (rasterPaths.isEmpty() && vectorBadgePaths.isEmpty() && vectorTintPaths.isEmpty() &&
            adaptiveXmlTintPaths.isEmpty() && xmlToCustomPngPaths.isEmpty() &&
            xmlToShapedPngPaths.isEmpty() && backgroundColorIds.isEmpty()
        ) {
            usedFallback = true
            for (e in inZip.entries) {
                if (e.isDirectory) continue
                val low = e.name.lowercase(Locale.US)
                if (isRasterFile(low) &&
                    low.contains("ic_launcher") &&
                    !low.contains("monochrome") &&
                    (low.startsWith("res/mipmap") || low.startsWith("res/drawable"))
                ) {
                    rasterPaths.add(e.name)
                    if (primaryForegroundRasterPath == null || low.contains("xxxhdpi")) {
                        primaryForegroundRasterPath = e.name
                    }
                }
            }
        }

        // Compute ARSC @color overrides for adaptive icon backgrounds (excluding any IDs shared with <monochrome>)
        val colorOverrides = LinkedHashMap<Int, Int>()
        if (arscBytes != null && ArscParser.isValidArscTable(arscBytes) && backgroundColorIds.isNotEmpty()) {
            val table = TableBlock.load(ByteArrayInputStream(arscBytes))
            for (colorId in backgroundColorIds) {
                if (colorId in monochromeColorIds) continue
                val entries = table.resolveReference(colorId) ?: continue
                val sample = entries.firstOrNull { !it.isNull && it.valueType?.isColor == true } ?: continue
                val origColor = normalizeOpaqueColor(sample.valueType, sample.resValue?.data ?: 0)
                if (primaryAdaptiveBgColorArgb == null) {
                    primaryAdaptiveBgColorArgb = origColor
                }
                if (customBgColorArgb != null) {
                    colorOverrides[colorId] = customBgColorArgb
                } else if (mode == IconLookMode.TINT_RECOLOR) {
                    colorOverrides[colorId] = IconColorizer.recolorSingleColor(
                        origArgb = origColor,
                        targetArgb = accentColorArgb,
                        intensity = tintIntensity.coerceIn(0.15f, 1.0f)
                    )
                }
            }
        }

        return IconTransformPlan(
            rasterIconPaths = rasterPaths,
            vectorBadgePaths = vectorBadgePaths,
            vectorTintPaths = vectorTintPaths,
            adaptiveXmlTintPaths = adaptiveXmlTintPaths,
            xmlToCustomPngPaths = xmlToCustomPngPaths,
            xmlToShapedPngPaths = xmlToShapedPngPaths,
            primaryForegroundRasterPath = primaryForegroundRasterPath,
            primaryBackgroundRasterPath = primaryBackgroundRasterPath,
            primaryAdaptiveBgColorArgb = customBgColorArgb ?: primaryAdaptiveBgColorArgb,
            colorOverrides = colorOverrides,
            usedFallbackHeuristic = usedFallback
        )
    }

    fun transformVectorOrAdaptiveXml(
        xmlBytes: ByteArray,
        entryName: String,
        plan: IconTransformPlan,
        mode: IconLookMode,
        accentColorArgb: Int,
        tintIntensity: Float = 0.72f,
        customBgColorArgb: Int? = null
    ): ByteArray? {
        val shouldBadge = entryName in plan.vectorBadgePaths && mode == IconLookMode.SAFE_ZONE_BADGE
        val shouldTintVector = entryName in plan.vectorTintPaths && mode == IconLookMode.TINT_RECOLOR
        val shouldTintAdaptive = entryName in plan.adaptiveXmlTintPaths &&
            (mode == IconLookMode.TINT_RECOLOR || customBgColorArgb != null)
        if (!shouldBadge && !shouldTintVector && !shouldTintAdaptive) return null
        if (!runCatching { ResXmlDocument.isResXmlBlock(xmlBytes) }.getOrDefault(false)) return null

        val doc = ResXmlDocument().apply { readBytes(ByteArrayInputStream(xmlBytes)) }
        val root = doc.documentElement ?: return null
        var modified = false

        if (shouldTintAdaptive && root.name == "adaptive-icon") {
            val bgIter = root.getElements("background")
            while (bgIter.hasNext()) {
                val bg = bgIter.next()
                val attr = bg.searchAttributeByName("drawable") ?: continue
                if (attr.valueType?.isColor == true) {
                    attr.setValueType(ValueType.COLOR_ARGB8)
                    val target = customBgColorArgb
                        ?: IconColorizer.recolorSingleColor(
                            origArgb = attr.data,
                            targetArgb = accentColorArgb,
                            intensity = tintIntensity.coerceIn(0.15f, 1.0f)
                        )
                    attr.setData(target)
                    modified = true
                }
            }
        }

        if (shouldTintVector && root.name == "vector") {
            // Collect all color attributes first so we compute one consistent dominant hue for the whole vector
            val colorAttrs = mutableListOf<com.reandroid.arsc.chunk.xml.ResXmlAttribute>()
            val attrIter = doc.recursiveAttributes()
            while (attrIter.hasNext()) {
                val attr = attrIter.next()
                if (attr.valueType?.isColor == true) {
                    val name = attr.getName(false)
                    if (name == "fillColor" || name == "strokeColor" ||
                        name == "startColor" || name == "centerColor" || name == "endColor" ||
                        name == "color" || name == "tint"
                    ) {
                        colorAttrs.add(attr)
                    }
                }
            }
            if (colorAttrs.isNotEmpty()) {
                val samplePixels = IntArray(colorAttrs.size) { idx ->
                    normalizeOpaqueColor(colorAttrs[idx].valueType, colorAttrs[idx].data)
                }
                val (domHue, meanChroma) = IconColorizer.analyzePalette(samplePixels)
                val isMono = meanChroma < 0.032
                val strength = tintIntensity.coerceIn(0.15f, 1.0f)
                for (attr in colorAttrs) {
                    val normalizedOrig = normalizeOpaqueColor(attr.valueType, attr.data)
                    attr.setValueType(ValueType.COLOR_ARGB8)
                    attr.setData(
                        IconColorizer.recolorSingleColor(
                            origArgb = normalizedOrig,
                            targetArgb = accentColorArgb,
                            intensity = strength,
                            dominantHueRad = domHue,
                            isMonochromeContext = isMono
                        )
                    )
                    modified = true
                }
            }
        }

        if (shouldBadge && root.name == "vector") {
            if (appendSafeZoneBadgeToVector(root, accentColorArgb)) {
                modified = true
            }
        }

        if (!modified) return null
        doc.refreshFull()
        return writeXmlDoc(doc)
    }

    private fun normalizeOpaqueColor(valueType: ValueType?, rawData: Int): Int {
        return if (valueType == ValueType.COLOR_RGB8 || ((rawData ushr 24) and 0xFF) == 0) {
            (0xFF000000.toInt()) or (rawData and 0x00FFFFFF)
        } else {
            rawData
        }
    }

    private fun appendSafeZoneBadgeToVector(vectorRoot: ResXmlElement, accentColorArgb: Int): Boolean {
        val vw = readFloatAttr(vectorRoot, "viewportWidth") ?: 108f
        val vh = readFloatAttr(vectorRoot, "viewportHeight") ?: 108f
        if (vw <= 0f || vh <= 0f) return false

        // Central 66% safe zone lower-right quadrant (33%..83% -> center ~70%)
        val minDim = minOf(vw, vh)
        val cx = vw * 0.70f
        val cy = vh * 0.70f
        val outerR = minDim * 0.125f
        val innerR = minDim * 0.095f

        val outerPath = circleSvgPath(cx, cy, outerR)
        val innerPath = circleSvgPath(cx, cy, innerR)

        // Contrast-aware ring backing so badge stays readable over any background
        val haloColor = if (relativeLuminance(accentColorArgb) > 0.55f) 0xFF080C1E.toInt() else 0xFFF8FAFC.toInt()

        val outerElem = vectorRoot.newElement("path")
        outerElem.getOrCreateAndroidAttribute("fillColor", ATTR_ID_FILL_COLOR).apply {
            setValueType(ValueType.COLOR_ARGB8)
            setData(haloColor)
        }
        outerElem.getOrCreateAndroidAttribute("pathData", ATTR_ID_PATH_DATA).apply {
            setValueAsString(outerPath)
        }

        val innerElem = vectorRoot.newElement("path")
        innerElem.getOrCreateAndroidAttribute("fillColor", ATTR_ID_FILL_COLOR).apply {
            setValueType(ValueType.COLOR_ARGB8)
            setData((0xFF000000.toInt()) or (accentColorArgb and 0x00FFFFFF))
        }
        innerElem.getOrCreateAndroidAttribute("pathData", ATTR_ID_PATH_DATA).apply {
            setValueAsString(innerPath)
        }
        return true
    }

    private fun relativeLuminance(argb: Int): Float = IconColorizer.relativeLuminance(argb)

    private fun readFloatAttr(el: ResXmlElement, name: String): Float? {
        val attr = el.searchAttributeByName(name) ?: return null
        return when (attr.valueType) {
            ValueType.FLOAT -> java.lang.Float.intBitsToFloat(attr.data)
            ValueType.DEC -> attr.data.toFloat()
            ValueType.STRING -> attr.valueAsString?.toFloatOrNull()
            else -> null
        }
    }

    private fun circleSvgPath(cx: Float, cy: Float, r: Float): String {
        val startX = formatCoord(cx - r)
        val startY = formatCoord(cy)
        val rf = formatCoord(r)
        val diam = formatCoord(2f * r)
        val negDiam = formatCoord(-2f * r)
        return "M$startX,$startY a$rf,$rf 0 1,0 $diam,0 a$rf,$rf 0 1,0 $negDiam,0 Z"
    }

    private fun formatCoord(v: Float): String {
        val rounded = (v * 100f).roundToInt() / 100f
        return if (abs(rounded - rounded.toInt()) < 0.005f) {
            rounded.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", rounded)
        }
    }

    private fun writeXmlDoc(doc: ResXmlDocument): ByteArray {
        val tmp = File.createTempFile("vec_icon_", ".xml")
        return try {
            doc.writeBytes(tmp)
            tmp.readBytes()
        } finally {
            tmp.delete()
        }
    }

    private fun isRasterFile(lowerPath: String): Boolean {
        return (lowerPath.endsWith(".png") && !lowerPath.endsWith(".9.png")) || lowerPath.endsWith(".webp")
    }
}
