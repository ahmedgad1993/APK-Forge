package com.example.apkforge.engine

import com.example.apkforge.model.CloneRisk
import com.example.apkforge.model.ProviderDeclaration
import com.example.apkforge.model.RiskLevel
import com.reandroid.apk.AndroidManifestBlockMerger
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlAttribute
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * Production Android Binary XML (AXML) and Resources.arsc (TableBlock) parser, decoder,
 * and identity rewriter powered by REAndroid ARSCLib.
 */
class BinaryXmlEngine {

    companion object {
        const val RES_NULL_TYPE = 0x0000
        const val RES_STRING_POOL_TYPE = 0x0001
        const val RES_TABLE_TYPE = 0x0002
        const val RES_XML_TYPE = 0x0003

        const val RES_XML_START_NAMESPACE_TYPE = 0x0100
        const val RES_XML_END_NAMESPACE_TYPE = 0x0101
        const val RES_XML_START_ELEMENT_TYPE = 0x0102
        const val RES_XML_END_ELEMENT_TYPE = 0x0103
        const val RES_XML_CDATA_TYPE = 0x0104
        const val RES_XML_RESOURCE_MAP_TYPE = 0x0180

        const val SORTED_FLAG = 1 shl 0
        const val UTF8_FLAG = 1 shl 8

        const val TYPE_REFERENCE = 0x01
        const val TYPE_STRING = 0x03
        const val TYPE_FLOAT = 0x04
        const val TYPE_DIMENSION = 0x05
        const val TYPE_FRACTION = 0x06
        const val TYPE_INT_DEC = 0x10
        const val TYPE_INT_HEX = 0x11
        const val TYPE_INT_BOOLEAN = 0x12

        private const val ACTION_MAIN = "android.intent.action.MAIN"
        private const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"

        private val SPLIT_MANIFEST_ATTRS = setOf(
            "split", "isSplitRequired", "isFeatureSplit", "isolatedSplits",
            "requiredSplitTypes", "splitTypes", "configForSplit"
        )
        private val SPLIT_APP_ATTRS = setOf(
            "isSplitRequired", "requiredSplitTypes", "splitTypes", "isolatedSplits"
        )
        private val SPLIT_META_DATA_PREFIXES = listOf(
            "com.android.vending.splits",
            "com.android.stamp"
        )
        private val SPLIT_META_DATA_EXACT = setOf(
            "com.android.vending.derived.apk.id",
            "com.android.dynamic.apk.fused.modules"
        )
        private val PROCESS_OR_AFFINITY_TAGS = setOf(
            "application", "activity", "activity-alias", "service", "receiver", "provider"
        )
        private val PERM_DECL_TAGS = setOf(
            "permission", "permission-group", "permission-tree"
        )
        private val PERM_USE_TAGS = setOf(
            "uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m"
        )
    }

    data class ParsedManifest(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val minSdk: Int,
        val targetSdk: Int,
        val splitName: String?,
        val appLabel: String,
        val permissions: List<String>,
        val activities: List<String>,
        val services: List<String>,
        val providers: List<ProviderDeclaration>,
        val receivers: List<String>,
        val cloneRisks: List<CloneRisk>,
        val isSplitRequired: Boolean = false,
        val sharedUserId: String? = null,
        val compileSdkVersion: Int? = null,
        val debuggable: Boolean = false,
        val allowBackup: Boolean = true,
        val usesCleartextTraffic: Boolean? = null,
        val installLocation: String? = null,
        val usesFeatures: List<String> = emptyList(),
        val minSdkDeclared: Boolean = true,
        val iconResId: Int = 0,
        val roundIconResId: Int = 0,
        val declaredPermissions: List<String> = emptyList(),
        val labelResId: Int = 0,
        val iconResIds: Set<Int> = emptySet(),
        val hasAutoVerifyAppLinks: Boolean = false,
        val usesSplitNames: List<String> = emptyList(),
        val configForSplit: String? = null,
        val isFeatureSplit: Boolean = false,
        val extractNativeLibs: Boolean? = null,
        val hasSignaturePermission: Boolean = false
    )

    data class RewriteConfig(
        val oldPackageName: String,
        val newPackageName: String,
        val rewriteAuthorities: Boolean = true,
        val stripSplitMetadata: Boolean = false,
        val customLabel: String? = null,
        val newVersionName: String? = null,
        val newVersionCode: Long? = null,
        val stripSharedUserId: Boolean = true,
        val removePermissions: Set<String> = emptySet(),
        val expandRelativeClasses: Boolean = true,
        val remapCustomActions: Boolean = true,
        val forcedAuthorityRemaps: Map<String, String> = emptyMap(),
        val forcedPermissionRemaps: Map<String, String> = emptyMap()
    )

    data class ManifestRewriteResult(
        val bytes: ByteArray,
        val referencedStringIds: Set<Int> = emptySet(),
        val authorityStringIds: Set<Int> = emptySet()
    )

    data class XmlRewriteResult(
        val bytes: ByteArray?,
        val referencedStringIds: Set<Int> = emptySet(),
        val authorityStringIds: Set<Int> = emptySet()
    )

    fun parse(inputStream: InputStream, arscBytes: ByteArray? = null): ParsedManifest {
        val bytes = inputStream.readBytes()
        if (bytes.size < 8) throw IllegalArgumentException("AXML buffer too small")

        val manifest = AndroidManifestBlock.load(ByteArrayInputStream(bytes))
        val manifestElem = manifest.manifestElement ?: manifest.documentElement
            ?: throw IllegalArgumentException("Missing <manifest> root element in AndroidManifest.xml")

        val packageName = attrString(manifestElem, "package")
            ?: manifest.packageName.orEmpty()
        val versionLow = attrInt(manifestElem, "versionCode")?.toLong()?.and(0xFFFFFFFFL) ?: 1L
        val versionMajor = attrInt(manifestElem, "versionCodeMajor")?.toLong() ?: 0L
        val versionCode = (versionMajor shl 32) or versionLow
        val versionName = attrString(manifestElem, "versionName") ?: "1.0"
        val splitName = attrString(manifestElem, "split")?.takeIf { it.isNotBlank() }
        val configForSplit = findAttr(manifestElem, "configForSplit")?.let { attr ->
            if (attr.valueType == ValueType.STRING) attr.valueAsString.orEmpty() else null
        }
        val isFeatureSplit = attrBool(manifestElem, "isFeatureSplit") == true
        val sharedUserId = attrString(manifestElem, "sharedUserId")?.takeIf { it.isNotBlank() }
        val compileSdkVersion = attrInt(manifestElem, "compileSdkVersion")
        val installLocation = when (attrInt(manifestElem, "installLocation")) {
            0 -> "auto"
            1 -> "internalOnly"
            2 -> "preferExternal"
            else -> attrString(manifestElem, "installLocation")?.takeIf { it.isNotBlank() }
        }

        var isSplitRequired = attrBool(manifestElem, "isSplitRequired") == true
        var minSdk = 1
        var minSdkDeclared = false
        var targetSdk = 0
        var appLabel = ""
        var debuggable = false
        var allowBackup = true
        var usesCleartextTraffic: Boolean? = null
        var extractNativeLibs: Boolean? = null
        var iconResId = 0
        var roundIconResId = 0
        var labelResId = 0
        val allIconResIds = LinkedHashSet<Int>()

        val permissions = mutableListOf<String>()
        val declaredPermissions = mutableListOf<String>()
        val activities = mutableListOf<String>()
        val services = mutableListOf<String>()
        val providers = mutableListOf<ProviderDeclaration>()
        val receivers = mutableListOf<String>()
        val usesFeatures = mutableListOf<String>()
        val usesSplitNames = mutableListOf<String>()
        val cloneRisks = mutableListOf<CloneRisk>()
        var hasAutoVerifyAppLinks = false
        var hasSignaturePermission = false

        if (!sharedUserId.isNullOrBlank()) {
            cloneRisks.add(
                CloneRisk(
                    title = "sharedUserId ($sharedUserId) — Auto-Repaired",
                    level = RiskLevel.LOW,
                    description = "Original app declares sharedUserId. APK Forge automatically strips sharedUserId & sharedUserLabel during clone so the clone can install independently.",
                    recommendation = "Stripped automatically; only problematic if this app relied on reading another app's private data via shared UID."
                )
            )
        }

        val elemIter = manifest.recursiveElements()
        while (elemIter.hasNext()) {
            val el = elemIter.next()
            when (el.name) {
                "uses-sdk" -> {
                    attrInt(el, "minSdkVersion")?.let {
                        if (it > 0) {
                            minSdk = it
                            minSdkDeclared = true
                        }
                    }
                    attrInt(el, "targetSdkVersion")?.let {
                        if (it > 0) targetSdk = it
                    }
                }
                "application" -> {
                    if (attrBool(el, "debuggable") == true) debuggable = true
                    if (attrBool(el, "allowBackup") == false) allowBackup = false
                    attrBool(el, "usesCleartextTraffic")?.let { usesCleartextTraffic = it }
                    attrBool(el, "extractNativeLibs")?.let { extractNativeLibs = it }
                    if (attrBool(el, "isSplitRequired") == true) isSplitRequired = true

                    val labelAttr = findAttr(el, "label")
                    if (labelAttr?.valueType == ValueType.REFERENCE) {
                        labelResId = labelAttr.data
                    }
                    appLabel = resolveLabelAttribute(labelAttr, arscBytes).orEmpty()
                    iconResId = attrRef(el, "icon")
                    roundIconResId = attrRef(el, "roundIcon")
                    if (iconResId != 0) allIconResIds.add(iconResId)
                    if (roundIconResId != 0) allIconResIds.add(roundIconResId)
                }
                "meta-data" -> {
                    val mName = attrString(el, "name") ?: ""
                    if (mName == "com.android.vending.splits.required" && attrBool(el, "value") == true) {
                        isSplitRequired = true
                    }
                }
                in PERM_USE_TAGS -> {
                    val pName = attrString(el, "name")
                    if (!pName.isNullOrBlank() && !permissions.contains(pName)) {
                        permissions.add(pName)
                    }
                }
                in PERM_DECL_TAGS -> {
                    val pName = attrString(el, "name")
                    if (!pName.isNullOrBlank() && !declaredPermissions.contains(pName)) {
                        declaredPermissions.add(pName)
                    }
                    if (el.name == "permission") {
                        val level = attrInt(el, "protectionLevel") ?: 0
                        if ((level and 0x0f) == 0x02) {
                            hasSignaturePermission = true
                        }
                    }
                }
                "uses-feature" -> {
                    val fName = attrString(el, "name")
                        ?: attrInt(el, "glEsVersion")?.let { "OpenGL ES 0x${it.toString(16)}" }
                    if (!fName.isNullOrBlank()) {
                        val req = attrBool(el, "required")
                        val formatted = if (req == false) "$fName (optional)" else fName
                        if (!usesFeatures.contains(formatted)) usesFeatures.add(formatted)
                    }
                }
                "activity", "activity-alias" -> {
                    attrString(el, "name")?.takeIf { it.isNotBlank() }?.let { activities.add(it) }
                    if (isLauncherComponent(el)) {
                        attrRef(el, "icon").takeIf { it != 0 }?.let { allIconResIds.add(it) }
                        attrRef(el, "roundIcon").takeIf { it != 0 }?.let { allIconResIds.add(it) }
                    }
                }
                "service" -> {
                    attrString(el, "name")?.takeIf { it.isNotBlank() }?.let { services.add(it) }
                }
                "receiver" -> {
                    attrString(el, "name")?.takeIf { it.isNotBlank() }?.let { receivers.add(it) }
                }
                "uses-split" -> {
                    attrString(el, "name")?.takeIf { it.isNotBlank() }?.let { sName ->
                        if (!usesSplitNames.contains(sName)) usesSplitNames.add(sName)
                    }
                }
                "intent-filter" -> {
                    if (attrBool(el, "autoVerify") == true) {
                        hasAutoVerifyAppLinks = true
                    }
                }
                "provider" -> {
                    val pName = attrString(el, "name").orEmpty()
                    val pAuth = resolveLabelAttribute(findAttr(el, "authorities"), arscBytes).orEmpty()
                    val pExported = attrBool(el, "exported") == true
                    if (pName.isNotBlank() || pAuth.isNotBlank()) {
                        providers.add(ProviderDeclaration(pName, pAuth, pExported))
                    }
                }
            }
        }

        val resolvedTargetSdk = if (targetSdk > 0) targetSdk else minSdk.coerceAtLeast(1)
        val displayLabel = if (appLabel.startsWith("@") || appLabel.isBlank()) {
            packageName.substringAfterLast('.').ifBlank { "App" }.replaceFirstChar { it.uppercase() }
        } else {
            appLabel
        }

        return ParsedManifest(
            packageName = packageName,
            versionCode = versionCode,
            versionName = versionName,
            minSdk = minSdk,
            targetSdk = resolvedTargetSdk,
            splitName = splitName,
            appLabel = displayLabel,
            permissions = permissions,
            activities = activities,
            services = services,
            providers = providers,
            receivers = receivers,
            cloneRisks = cloneRisks,
            isSplitRequired = isSplitRequired,
            sharedUserId = sharedUserId,
            compileSdkVersion = compileSdkVersion,
            debuggable = debuggable,
            allowBackup = allowBackup,
            usesCleartextTraffic = usesCleartextTraffic,
            installLocation = installLocation,
            usesFeatures = usesFeatures,
            minSdkDeclared = minSdkDeclared,
            iconResId = iconResId,
            roundIconResId = roundIconResId,
            declaredPermissions = declaredPermissions,
            labelResId = labelResId,
            iconResIds = allIconResIds,
            hasAutoVerifyAppLinks = hasAutoVerifyAppLinks,
            usesSplitNames = usesSplitNames,
            configForSplit = configForSplit,
            isFeatureSplit = isFeatureSplit,
            extractNativeLibs = extractNativeLibs,
            hasSignaturePermission = hasSignaturePermission
        )
    }

    fun decodeToXml(inputBytes: ByteArray, arscBytes: ByteArray? = null): String {
        if (inputBytes.size < 8) return "<!-- Invalid AXML buffer -->"
        return runCatching {
            val doc = ResXmlDocument().apply {
                readBytes(ByteArrayInputStream(inputBytes))
            }
            val root = doc.documentElement ?: return@runCatching decodeRawAxmlFallback(inputBytes, arscBytes)
                ?: "<!-- Empty binary XML document -->"
            val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            renderResXmlElement(root, arscBytes, sb, indent = 0)
            val result = sb.toString()
            if (result.contains("<")) result else (decodeRawAxmlFallback(inputBytes, arscBytes) ?: result)
        }.getOrElse { err ->
            decodeRawAxmlFallback(inputBytes, arscBytes)
                ?: "<!-- Failed to decode binary XML: ${err.message} -->"
        }
    }

    private fun renderResXmlElement(
        element: ResXmlElement,
        arscBytes: ByteArray?,
        sb: StringBuilder,
        indent: Int
    ) {
        val prefix = "  ".repeat(indent)
        val tagName = element.getName(true)?.takeIf { it.isNotBlank() }
            ?: element.name?.takeIf { it.isNotBlank() }
            ?: "element"
        sb.append(prefix).append('<').append(tagName)

        val nsIter = element.namespaces
        while (nsIter.hasNext()) {
            val ns = nsIter.next()
            val uri = ns.uri.orEmpty()
            val nsPrefix = ns.prefix.orEmpty()
            if (uri.isNotBlank()) {
                sb.append(' ')
                if (nsPrefix.isNotBlank()) {
                    sb.append("xmlns:").append(nsPrefix)
                } else {
                    sb.append("xmlns")
                }
                sb.append("=\"").append(escapeXmlAttr(uri)).append('"')
            }
        }

        val attrIter = element.attributes
        while (attrIter.hasNext()) {
            val attr = attrIter.next()
            val attrName = attr.getName(true)?.takeIf { it.isNotBlank() }
                ?: attr.decodeName(true)?.takeIf { it.isNotBlank() }
                ?: continue
            val valStr = formatAttributeValue(attr, arscBytes)
            sb.append(' ').append(attrName).append("=\"").append(escapeXmlAttr(valStr)).append('"')
        }

        val children = buildList {
            val childIter = element.elements
            while (childIter.hasNext()) add(childIter.next())
        }
        if (children.isEmpty()) {
            sb.append(" />\n")
        } else {
            sb.append(">\n")
            for (child in children) {
                renderResXmlElement(child, arscBytes, sb, indent + 1)
            }
            sb.append(prefix).append("</").append(tagName).append(">\n")
        }
    }

    private fun formatAttributeValue(attr: ResXmlAttribute, arscBytes: ByteArray?): String {
        val vt = attr.valueType
        if (vt != null && vt.isColor) {
            return "#%08x".format(attr.data)
        }
        return when (vt) {
            ValueType.STRING -> attr.valueAsString.orEmpty()
            ValueType.REFERENCE -> ArscParser.resolveStringResource(arscBytes, attr.data)
                ?: "@0x%08x".format(attr.data)
            ValueType.DEC -> attr.data.toString()
            ValueType.HEX -> "0x%08x".format(attr.data)
            ValueType.BOOLEAN -> if (attr.valueAsBoolean) "true" else "false"
            else -> attr.valueAsString ?: attr.data.toString()
        }
    }

    private fun escapeXmlAttr(raw: String): String {
        val out = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    private fun decodeRawAxmlFallback(inputBytes: ByteArray, arscBytes: ByteArray?): String? {
        return runCatching {
            val buffer = java.nio.ByteBuffer.wrap(inputBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val rootType = buffer.short.toInt() and 0xFFFF
            val rootHeaderSize = buffer.short.toInt() and 0xFFFF
            val rootSize = buffer.int
            if (rootType != RES_XML_TYPE) return null

            var stringPool: List<String> = emptyList()
            val nsPrefixes = mutableMapOf<String, String>()
            val pendingNsAttrs = mutableListOf<Pair<String, String>>()
            val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            var indent = 0
            var pos = rootHeaderSize
            val endPos = inputBytes.size.coerceAtMost(rootSize)

            while (pos + 8 <= endPos) {
                buffer.position(pos)
                val chunkType = buffer.short.toInt() and 0xFFFF
                val chunkHeaderSize = buffer.short.toInt() and 0xFFFF
                val chunkSize = buffer.int
                if (chunkSize < 8 || pos + chunkSize > inputBytes.size) break
                when (chunkType) {
                    RES_STRING_POOL_TYPE -> stringPool = ArscParser.parseStringPool(inputBytes, pos, chunkSize)
                    RES_XML_START_NAMESPACE_TYPE -> {
                        buffer.int; buffer.int
                        val p = stringPool.getOrElse(buffer.int) { "" }
                        val u = stringPool.getOrElse(buffer.int) { "" }
                        if (u.isNotBlank()) {
                            nsPrefixes[u] = p
                            pendingNsAttrs.add(p to u)
                        }
                    }
                    RES_XML_START_ELEMENT_TYPE -> {
                        buffer.int; buffer.int
                        val nsIdx = buffer.int
                        val nameIdx = buffer.int
                        val attrStart = buffer.short.toInt() and 0xFFFF
                        val attrSize = (buffer.short.toInt() and 0xFFFF).coerceAtLeast(20)
                        val attrCount = buffer.short.toInt() and 0xFFFF
                        val elemNs = if (nsIdx >= 0) nsPrefixes[stringPool.getOrElse(nsIdx) { "" }] else null
                        val elemName = stringPool.getOrElse(nameIdx) { "" }
                        val tag = if (!elemNs.isNullOrBlank()) "$elemNs:$elemName" else elemName
                        sb.append("  ".repeat(indent)).append('<').append(tag)
                        if (pendingNsAttrs.isNotEmpty()) {
                            for ((p, u) in pendingNsAttrs) {
                                sb.append(' ').append(if (p.isNotBlank()) "xmlns:$p" else "xmlns").append("=\"").append(u).append('"')
                            }
                            pendingNsAttrs.clear()
                        }
                        val firstAttrOffset = if (attrStart >= 36) pos + attrStart else pos + chunkHeaderSize + attrStart
                        for (i in 0 until attrCount) {
                            val off = firstAttrOffset + i * attrSize
                            if (off + 20 > inputBytes.size) break
                            buffer.position(off)
                            val aNsIdx = buffer.int
                            val aNameIdx = buffer.int
                            val aRaw = buffer.int
                            val aType = (buffer.int ushr 24) and 0xFF
                            val aData = buffer.int
                            val nsUri = if (aNsIdx >= 0) stringPool.getOrElse(aNsIdx) { "" } else ""
                            val nsP = nsPrefixes[nsUri] ?: if (nsUri.contains("android")) "android" else ""
                            val aName = stringPool.getOrElse(aNameIdx) { "" }
                            val full = if (nsP.isNotBlank()) "$nsP:$aName" else aName
                            val valStr = when (aType) {
                                TYPE_STRING -> stringPool.getOrElse(if (aRaw in stringPool.indices) aRaw else aData) { "" }
                                TYPE_REFERENCE -> ArscParser.resolveStringResource(arscBytes, aData) ?: "@0x%08x".format(aData)
                                TYPE_INT_DEC -> aData.toString()
                                TYPE_INT_HEX -> "0x%08x".format(aData)
                                TYPE_INT_BOOLEAN -> if (aData != 0) "true" else "false"
                                else -> stringPool.getOrElse(aRaw) { aData.toString() }
                            }
                            sb.append(' ').append(full).append("=\"").append(valStr).append('"')
                        }
                        sb.append(">\n")
                        indent++
                    }
                    RES_XML_END_ELEMENT_TYPE -> {
                        buffer.int; buffer.int
                        val nsIdx = buffer.int
                        val nameIdx = buffer.int
                        indent = (indent - 1).coerceAtLeast(0)
                        val elemNs = if (nsIdx >= 0) nsPrefixes[stringPool.getOrElse(nsIdx) { "" }] else null
                        val elemName = stringPool.getOrElse(nameIdx) { "" }
                        val tag = if (!elemNs.isNullOrBlank()) "$elemNs:$elemName" else elemName
                        sb.append("  ".repeat(indent)).append("</").append(tag).append(">\n")
                    }
                }
                pos += chunkSize
            }
            sb.toString()
        }.getOrNull()
    }

    /**
     * Complete structural binary manifest rewriter using REAndroid ARSCLib:
     * 1. Collects all declared permissions before renaming (including non-package-prefix names).
     * 2. Expands relative class references BEFORE updating <manifest package>:
     *    application (name, backupAgent, manageSpaceActivity, appComponentFactory, zygotePreloadName),
     *    activity / activity-alias (name, targetActivity, parentActivityName),
     *    service / receiver / provider (name), instrumentation (name, targetPackage).
     * 3. Strips split attributes, <uses-split>, and vending/stamp <meta-data> if stripSplitMetadata is set.
     * 4. Strips sharedUserId & sharedUserLabel when cloning.
     * 5. Updates package, versionName, versionCode/versionCodeMajor, customLabel on application & launcher activities/aliases.
     * 6. Scopes android:process and android:taskAffinity across <application> and all components.
     * 7. Remaps declared permissions & all references across permission / uses-permission / application / components / path-permission.
     * 8. Rewrites semicolon-separated provider authorities & optional custom intent actions.
     */
    fun rewriteManifest(inputBytes: ByteArray, config: RewriteConfig): ByteArray {
        return rewriteManifestWithReferences(inputBytes, config).bytes
    }

    fun rewriteManifestWithReferences(inputBytes: ByteArray, config: RewriteConfig): ManifestRewriteResult {
        if (inputBytes.size < 8) return ManifestRewriteResult(inputBytes)

        val manifest = AndroidManifestBlock.load(ByteArrayInputStream(inputBytes))
        val isCloning = config.oldPackageName.isNotBlank() &&
            config.newPackageName.isNotBlank() &&
            config.oldPackageName != config.newPackageName
        val oldPkg = config.oldPackageName
        val newPkg = config.newPackageName
        val referencedStringIds = LinkedHashSet<Int>()
        val authorityStringIds = LinkedHashSet<Int>()

        fun collectRef(attr: ResXmlAttribute?, isAuthority: Boolean = false) {
            if (attr != null && attr.valueType == ValueType.REFERENCE && attr.data != 0) {
                referencedStringIds.add(attr.data)
                if (isAuthority) authorityStringIds.add(attr.data)
            }
        }

        // Step 1: Build declared-permission and provider-authority sets BEFORE renaming
        val declaredPermissions = LinkedHashSet<String>()
        val knownAuthorities = LinkedHashSet<String>()
        run {
            val iter = manifest.recursiveElements()
            while (iter.hasNext()) {
                val el = iter.next()
                if (el.name in PERM_DECL_TAGS) {
                    attrString(el, "name")?.takeIf { it.isNotBlank() }?.let { declaredPermissions.add(it) }
                } else if (el.name == "provider") {
                    attrString(el, "authorities")?.split(';')?.forEach { auth ->
                        val trimmed = auth.trim()
                        if (trimmed.isNotEmpty()) knownAuthorities.add(trimmed)
                    }
                }
            }
        }

        val clonePermMap = HashMap<String, String>()
        if (isCloning) {
            for (perm in declaredPermissions) {
                val mapped = config.forcedPermissionRemaps[perm] ?: when {
                    perm == oldPkg -> newPkg
                    perm.startsWith("$oldPkg.") -> newPkg + perm.removePrefix(oldPkg)
                    else -> {
                        val suffix = perm.substringAfterLast('.').ifBlank { "PERM" }
                        val hash = ((perm.hashCode().toLong()) and 0xFFFFL).toString(16)
                        "$newPkg.cloned_perm_${suffix}_$hash"
                    }
                }
                clonePermMap[perm] = config.forcedPermissionRemaps[mapped] ?: mapped
            }
        }

        fun remapPermission(raw: String): String {
            if (raw.isBlank()) return raw
            config.forcedPermissionRemaps[raw]?.let { return it }
            if (!isCloning) return raw
            clonePermMap[raw]?.let { mapped ->
                return config.forcedPermissionRemaps[mapped] ?: mapped
            }
            val pkgMapped = when {
                raw == oldPkg -> newPkg
                raw.startsWith("$oldPkg.") -> newPkg + raw.removePrefix(oldPkg)
                else -> raw
            }
            return config.forcedPermissionRemaps[pkgMapped] ?: pkgMapped
        }

        // Step 2: Expand ALL relative class names BEFORE changing manifest@package
        if (isCloning && config.expandRelativeClasses) {
            manifest.ensureFullClassNames()
            val iter = manifest.recursiveElements()
            while (iter.hasNext()) {
                val el = iter.next()
                when (el.name) {
                    "application" -> {
                        listOf("name", "backupAgent", "manageSpaceActivity", "appComponentFactory", "zygotePreloadName")
                            .forEach { attrKey -> expandAttributeClassName(el, attrKey, oldPkg) }
                    }
                    "activity", "activity-alias" -> {
                        listOf("name", "targetActivity", "parentActivityName")
                            .forEach { attrKey -> expandAttributeClassName(el, attrKey, oldPkg) }
                    }
                    "service", "receiver", "provider" -> {
                        expandAttributeClassName(el, "name", oldPkg)
                    }
                    "instrumentation" -> {
                        expandAttributeClassName(el, "name", oldPkg)
                        findAttr(el, "targetPackage")?.let { attr ->
                            if (attr.valueType == ValueType.STRING && attr.valueAsString == oldPkg) {
                                attr.setValueAsString(newPkg)
                            } else {
                                collectRef(attr)
                            }
                        }
                    }
                    "meta-data" -> {
                        val metaValue = findAttr(el, "value")?.let {
                            if (it.valueType == ValueType.STRING) it.valueAsString else null
                        }
                        if (metaValue == "androidx.startup") {
                            expandAttributeClassName(el, "name", oldPkg)
                        }
                    }
                }
            }
        }

        // Step 3: Remove dropped elements (<uses-permission>, <uses-split>, vending/stamp <meta-data>)
        val elementsToRemove = ArrayList<ResXmlElement>()
        run {
            val iter = manifest.recursiveElements()
            while (iter.hasNext()) {
                val el = iter.next()
                when (el.name) {
                    in PERM_USE_TAGS -> {
                        val permName = attrString(el, "name")
                        if (permName != null && config.removePermissions.contains(permName)) {
                            elementsToRemove.add(el)
                        }
                    }
                    "uses-split" -> {
                        if (config.stripSplitMetadata) elementsToRemove.add(el)
                    }
                    "meta-data" -> {
                        if (config.stripSplitMetadata) {
                            val metaName = attrString(el, "name").orEmpty()
                            if (metaName in SPLIT_META_DATA_EXACT ||
                                SPLIT_META_DATA_PREFIXES.any { metaName.startsWith(it) }
                            ) {
                                elementsToRemove.add(el)
                            }
                        }
                    }
                }
            }
        }
        elementsToRemove.forEach { it.removeSelf() }

        // Step 4: Walk remaining elements & mutate attributes structurally
        val elemIter = manifest.recursiveElements()
        while (elemIter.hasNext()) {
            val el = elemIter.next()

            if (config.stripSplitMetadata) {
                findAttr(el, "configForSplit")?.removeSelf()
            }

            when (el.name) {
                "manifest" -> {
                    if (config.stripSplitMetadata) {
                        SPLIT_MANIFEST_ATTRS.forEach { findAttr(el, it)?.removeSelf() }
                    }
                    if (isCloning && config.stripSharedUserId) {
                        findAttr(el, "sharedUserId")?.removeSelf()
                        findAttr(el, "sharedUserLabel")?.removeSelf()
                    }
                    if (isCloning) {
                        findAttr(el, "package")?.setValueAsString(newPkg)
                    }
                    if (!config.newVersionName.isNullOrBlank()) {
                        findAttr(el, "versionName")?.setValueAsString(config.newVersionName)
                    }
                    if (config.newVersionCode != null) {
                        val lowBits = (config.newVersionCode and 0xFFFFFFFFL).toInt()
                        findAttr(el, "versionCode")?.let { vcAttr ->
                            vcAttr.setValueType(ValueType.DEC)
                            vcAttr.setData(lowBits)
                        }
                        if (config.newVersionCode > Int.MAX_VALUE) {
                            val highBits = (config.newVersionCode ushr 32).toInt()
                            findAttr(el, "versionCodeMajor")?.let { majorAttr ->
                                majorAttr.setValueType(ValueType.DEC)
                                majorAttr.setData(highBits)
                            }
                        } else {
                            findAttr(el, "versionCodeMajor")?.removeSelf()
                        }
                    }
                }
                "application" -> {
                    if (config.stripSplitMetadata) {
                        SPLIT_APP_ATTRS.forEach { findAttr(el, it)?.removeSelf() }
                    }
                    // Cloned APKs must never stay marked android:testOnly="true"
                    if (isCloning) {
                        findAttr(el, "testOnly")?.removeSelf()
                    }
                    if (!config.customLabel.isNullOrBlank()) {
                        val existing = findAttr(el, "label")
                        if (existing != null) {
                            existing.setValueAsString(config.customLabel)
                        } else {
                            el.getOrCreateAndroidAttribute("label", 0x01010001).setValueAsString(config.customLabel)
                        }
                    }
                }
                "intent-filter" -> {
                    // Android App Link autoVerify requires the original signing cert + assetlinks.json
                    if (isCloning) {
                        findAttr(el, "autoVerify")?.let { avAttr ->
                            avAttr.setValueAsBoolean(false)
                        }
                    }
                }
                "activity", "activity-alias" -> {
                    if (!config.customLabel.isNullOrBlank() && isLauncherComponent(el)) {
                        findAttr(el, "label")?.setValueAsString(config.customLabel)
                    }
                }
                "action", "category" -> {
                    if (isCloning && config.remapCustomActions) {
                        findAttr(el, "name")?.let { attr ->
                            when (attr.valueType) {
                                ValueType.STRING -> {
                                    val cur = attr.valueAsString
                                    if (!cur.isNullOrBlank() && (cur == oldPkg || cur.startsWith("$oldPkg."))) {
                                        attr.setValueAsString(newPkg + cur.removePrefix(oldPkg))
                                    }
                                }
                                ValueType.REFERENCE -> collectRef(attr)
                                else -> Unit
                            }
                        }
                    }
                }
                "package" -> {
                    if (isCloning && el.parentElement?.name == "queries") {
                        findAttr(el, "name")?.let { attr ->
                            when (attr.valueType) {
                                ValueType.STRING -> {
                                    if (attr.valueAsString == oldPkg) {
                                        attr.setValueAsString(newPkg)
                                    }
                                }
                                ValueType.REFERENCE -> collectRef(attr)
                                else -> Unit
                            }
                        }
                    }
                }
                "meta-data" -> {
                    if (isCloning) {
                        val valAttr = findAttr(el, "value")
                        val isStartup = valAttr?.valueType == ValueType.STRING && valAttr.valueAsString == "androidx.startup"
                        if (!isStartup && valAttr != null) {
                            when (valAttr.valueType) {
                                ValueType.STRING -> {
                                    val cur = valAttr.valueAsString.orEmpty()
                                    val remapped = when {
                                        config.forcedAuthorityRemaps.containsKey(cur) ->
                                            config.forcedAuthorityRemaps[cur]
                                        config.forcedPermissionRemaps.containsKey(cur) ->
                                            config.forcedPermissionRemaps[cur]
                                        cur == oldPkg -> newPkg
                                        cur in declaredPermissions -> remapPermission(cur)
                                        cur in knownAuthorities -> {
                                            if (cur.startsWith("$oldPkg.")) newPkg + cur.removePrefix(oldPkg)
                                            else cur
                                        }
                                        else -> null
                                    }
                                    if (remapped != null && remapped != cur) {
                                        valAttr.setValueAsString(remapped)
                                    }
                                }
                                ValueType.REFERENCE -> collectRef(valAttr)
                                else -> Unit
                            }
                        }
                    }
                }
            }

            // Scope android:process and android:taskAffinity on <application> and ALL components
            if (isCloning && el.name in PROCESS_OR_AFFINITY_TAGS) {
                for (attrKey in listOf("process", "taskAffinity")) {
                    findAttr(el, attrKey)?.let { attr ->
                        when (attr.valueType) {
                            ValueType.STRING -> {
                                val cur = attr.valueAsString.orEmpty()
                                if (cur == oldPkg || cur.startsWith("$oldPkg.") || cur.startsWith("$oldPkg:")) {
                                    attr.setValueAsString(newPkg + cur.removePrefix(oldPkg))
                                }
                            }
                            ValueType.REFERENCE -> collectRef(attr)
                            else -> Unit
                        }
                    }
                }
            }

            // Remap permissions & authorities across declarations, uses-permission, components, providers, path-permission
            if (isCloning || config.forcedPermissionRemaps.isNotEmpty() || config.forcedAuthorityRemaps.isNotEmpty()) {
                when (el.name) {
                    in PERM_USE_TAGS, in PERM_DECL_TAGS -> {
                        findAttr(el, "name")?.let { attr ->
                            when (attr.valueType) {
                                ValueType.STRING -> {
                                    val cur = attr.valueAsString.orEmpty()
                                    val mapped = remapPermission(cur)
                                    if (mapped != cur) attr.setValueAsString(mapped)
                                }
                                ValueType.REFERENCE -> collectRef(attr)
                                else -> Unit
                            }
                        }
                        if (el.name == "permission") {
                            findAttr(el, "permissionGroup")?.let { attr ->
                                when (attr.valueType) {
                                    ValueType.STRING -> {
                                        val cur = attr.valueAsString.orEmpty()
                                        val mapped = remapPermission(cur)
                                        if (mapped != cur) attr.setValueAsString(mapped)
                                    }
                                    ValueType.REFERENCE -> collectRef(attr)
                                    else -> Unit
                                }
                            }
                        }
                    }
                    "application", "activity", "activity-alias", "service", "receiver" -> {
                        findAttr(el, "permission")?.let { attr ->
                            when (attr.valueType) {
                                ValueType.STRING -> {
                                    val cur = attr.valueAsString.orEmpty()
                                    val mapped = remapPermission(cur)
                                    if (mapped != cur) attr.setValueAsString(mapped)
                                }
                                ValueType.REFERENCE -> collectRef(attr)
                                else -> Unit
                            }
                        }
                    }
                    "provider" -> {
                        val isQueriesProvider = el.parentElement?.name == "queries"
                        if (config.rewriteAuthorities || config.forcedAuthorityRemaps.isNotEmpty()) {
                            findAttr(el, "authorities")?.let { attr ->
                                when (attr.valueType) {
                                    ValueType.STRING -> {
                                        val cur = attr.valueAsString.orEmpty()
                                        val remapped = rewriteAuthoritiesList(
                                            raw = cur,
                                            oldPkg = oldPkg,
                                            newPkg = newPkg,
                                            onlyRemapOwnPackage = isQueriesProvider,
                                            forcedRemaps = config.forcedAuthorityRemaps
                                        )
                                        if (remapped != cur) attr.setValueAsString(remapped)
                                    }
                                    ValueType.REFERENCE -> collectRef(attr, isAuthority = !isQueriesProvider)
                                    else -> Unit
                                }
                            }
                        }
                        for (pAttr in listOf("permission", "readPermission", "writePermission")) {
                            findAttr(el, pAttr)?.let { attr ->
                                when (attr.valueType) {
                                    ValueType.STRING -> {
                                        val cur = attr.valueAsString.orEmpty()
                                        val mapped = remapPermission(cur)
                                        if (mapped != cur) attr.setValueAsString(mapped)
                                    }
                                    ValueType.REFERENCE -> collectRef(attr)
                                    else -> Unit
                                }
                            }
                        }
                    }
                    "path-permission" -> {
                        for (pAttr in listOf("permission", "readPermission", "writePermission")) {
                            findAttr(el, pAttr)?.let { attr ->
                                when (attr.valueType) {
                                    ValueType.STRING -> {
                                        val cur = attr.valueAsString.orEmpty()
                                        val mapped = remapPermission(cur)
                                        if (mapped != cur) attr.setValueAsString(mapped)
                                    }
                                    ValueType.REFERENCE -> collectRef(attr)
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }

        manifest.refreshFull()
        return ManifestRewriteResult(
            bytes = writeXmlDocToBytes(manifest),
            referencedStringIds = referencedStringIds,
            authorityStringIds = authorityStringIds
        )
    }

    /**
     * Rewrites literal package references, authorities, and expands relative class names inside
     * compiled res/xml/<name>.xml files (shortcuts, appwidget-provider, sync-adapter, account-authenticator, file_paths).
     * Never rewrites Java class names (targetClass / configure / settingsActivity) from oldPackage -> newPackage
     * because DEX classes retain their original package names.
     */
    fun rewriteResXmlPackageReferences(
        xmlBytes: ByteArray,
        oldPackageName: String,
        newPackageName: String,
        forcedAuthorityRemaps: Map<String, String> = emptyMap(),
        forcedPermissionRemaps: Map<String, String> = emptyMap()
    ): ByteArray? {
        return rewriteResXmlWithReferences(
            xmlBytes = xmlBytes,
            oldPackageName = oldPackageName,
            newPackageName = newPackageName,
            forcedAuthorityRemaps = forcedAuthorityRemaps,
            forcedPermissionRemaps = forcedPermissionRemaps
        ).bytes
    }

    fun rewriteResXmlWithReferences(
        xmlBytes: ByteArray,
        oldPackageName: String,
        newPackageName: String,
        forcedAuthorityRemaps: Map<String, String> = emptyMap(),
        forcedPermissionRemaps: Map<String, String> = emptyMap()
    ): XmlRewriteResult {
        if (xmlBytes.size < 8 || oldPackageName.isBlank() || oldPackageName == newPackageName) {
            return XmlRewriteResult(null)
        }
        val isXml = runCatching { ResXmlDocument.isResXmlBlock(xmlBytes) }.getOrDefault(false)
        if (!isXml) return XmlRewriteResult(null)

        val doc = ResXmlDocument()
        doc.readBytes(ByteArrayInputStream(xmlBytes))
        var modified = false
        val referencedStringIds = LinkedHashSet<Int>()
        val authorityStringIds = LinkedHashSet<Int>()
        val pkgRegex = Regex("(?<![a-zA-Z0-9_])${Regex.escape(oldPackageName)}(?![a-zA-Z0-9_])")

        val classAttrNames = setOf("targetClass", "configure", "settingsActivity", "fragment")
        val authorityAttrNames = setOf("authorities", "contentAuthority")
        val permAttrNames = setOf("permission", "readPermission", "writePermission", "permissionGroup")
        val identityAttrNames = setOf(
            "targetPackage", "packageName", "accountType", "action", "host", "process", "taskAffinity", "path", "value"
        )

        val elemIter = doc.recursiveElements()
        while (elemIter.hasNext()) {
            val el = elemIter.next()
            val attrIter = el.attributes
            while (attrIter.hasNext()) {
                val attr = attrIter.next()
                val attrName = attr.getName(true)?.substringAfter(':')
                    ?: attr.decodeName(true)?.substringAfter(':')
                    ?: ""

                if (attr.valueType == ValueType.REFERENCE && attr.data != 0) {
                    if (attrName in authorityAttrNames) {
                        referencedStringIds.add(attr.data)
                        authorityStringIds.add(attr.data)
                    } else if (attrName in permAttrNames || attrName in identityAttrNames) {
                        referencedStringIds.add(attr.data)
                    }
                    continue
                }

                if (attr.valueType != ValueType.STRING) continue
                val cur = attr.valueAsString ?: continue
                if (cur.isBlank()) continue

                when {
                    attrName in classAttrNames -> {
                        val expanded = expandClassName(cur, oldPackageName)
                        if (expanded != cur) {
                            attr.setValueAsString(expanded)
                            modified = true
                        }
                    }
                    attrName in authorityAttrNames -> {
                        val rewritten = rewriteAuthoritiesList(
                            raw = cur,
                            oldPkg = oldPackageName,
                            newPkg = newPackageName,
                            onlyRemapOwnPackage = false,
                            forcedRemaps = forcedAuthorityRemaps
                        )
                        if (rewritten != cur) {
                            attr.setValueAsString(rewritten)
                            modified = true
                        }
                    }
                    attrName in permAttrNames -> {
                        val forced = forcedPermissionRemaps[cur]
                        val rewritten = forced ?: if (pkgRegex.containsMatchIn(cur)) {
                            val pkgReplaced = pkgRegex.replace(cur, Regex.escapeReplacement(newPackageName))
                            forcedPermissionRemaps[pkgReplaced] ?: pkgReplaced
                        } else {
                            cur
                        }
                        if (rewritten != cur) {
                            attr.setValueAsString(rewritten)
                            modified = true
                        }
                    }
                    pkgRegex.containsMatchIn(cur) -> {
                        val replaced = pkgRegex.replace(cur, Regex.escapeReplacement(newPackageName))
                        if (replaced != cur) {
                            attr.setValueAsString(replaced)
                            modified = true
                        }
                    }
                }
            }
        }

        val outBytes = if (modified) {
            doc.refreshFull()
            writeXmlDocToBytes(doc)
        } else {
            null
        }
        return XmlRewriteResult(
            bytes = outBytes,
            referencedStringIds = referencedStringIds,
            authorityStringIds = authorityStringIds
        )
    }

    /**
     * Renames package entry in resources.arsc using REAndroid ARSCLib TableBlock.
     * Throws IllegalStateException if a valid RES_TABLE_TYPE archive has no package matching oldPackage!
     */
    fun rewriteArscPackageName(arscBytes: ByteArray, oldPackage: String, newPackage: String): ByteArray {
        return rewriteArscForClone(
            arscBytes = arscBytes,
            oldPackage = oldPackage,
            newPackage = newPackage,
            customLabel = null,
            labelResId = null
        )
    }

    fun rewriteArscForClone(
        arscBytes: ByteArray,
        oldPackage: String,
        newPackage: String,
        customLabel: String? = null,
        labelResId: Int? = null,
        colorOverrides: Map<Int, Int> = emptyMap(),
        filePathOverrides: Map<String, String> = emptyMap(),
        referencedIdentityStringIds: Set<Int> = emptySet(),
        authorityStringIds: Set<Int> = emptySet(),
        forcedAuthorityRemaps: Map<String, String> = emptyMap(),
        forcedPermissionRemaps: Map<String, String> = emptyMap()
    ): ByteArray {
        if (!ArscParser.isValidArscTable(arscBytes)) {
            return arscBytes
        }

        val table = TableBlock.load(ByteArrayInputStream(arscBytes))
        var renamedPackages = 0
        for (pkg in table.listPackages()) {
            if (pkg.name == oldPackage) {
                pkg.setName(newPackage)
                renamedPackages++
            }
        }
        if (oldPackage.isNotBlank() && oldPackage != newPackage && renamedPackages == 0 && table.size() > 0) {
            val foundNames = table.listPackages().joinToString { it.name ?: "<unnamed>" }
            throw IllegalStateException("ARSC package mismatch: expected '$oldPackage', found [$foundNames]")
        }

        if (!customLabel.isNullOrBlank() && labelResId != null && labelResId != 0) {
            val entries = table.resolveReference(labelResId)
            for (entry in entries) {
                if (!entry.isNull && entry.valueType == ValueType.STRING) {
                    entry.setValueAsString(customLabel)
                }
            }
        }

        if (referencedIdentityStringIds.isNotEmpty() && oldPackage.isNotBlank()) {
            val queue = ArrayDeque<Pair<Int, Boolean>>()
            val visited = HashSet<Int>()
            for (id in referencedIdentityStringIds) {
                if (id != 0 && id != labelResId) {
                    queue.addLast(id to (id in authorityStringIds))
                }
            }
            var hops = 0
            while (queue.isNotEmpty() && hops < 512) {
                hops++
                val (resId, isAuthorityRef) = queue.removeFirst()
                if (!visited.add(resId)) continue
                val entries = table.resolveReference(resId) ?: continue
                for (entry in entries) {
                    if (entry.isNull) continue
                    when (entry.valueType) {
                        ValueType.REFERENCE -> {
                            val target = entry.resValue?.data ?: 0
                            if (target != 0 && target !in visited && target != labelResId) {
                                queue.addLast(target to isAuthorityRef)
                            }
                        }
                        ValueType.STRING -> {
                            val cur = entry.valueAsString ?: continue
                            val rewritten = rewriteReferencedArscString(
                                value = cur,
                                oldPackage = oldPackage,
                                newPackage = newPackage,
                                isAuthority = isAuthorityRef,
                                forcedAuthorityRemaps = forcedAuthorityRemaps,
                                forcedPermissionRemaps = forcedPermissionRemaps
                            )
                            if (rewritten != null && rewritten != cur) {
                                entry.setValueAsString(rewritten)
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        for ((colorResId, newArgb) in colorOverrides) {
            if (colorResId == 0) continue
            val entries = table.resolveReference(colorResId) ?: continue
            for (entry in entries) {
                if (!entry.isNull && entry.valueType?.isColor == true) {
                    entry.setValueAsRaw(ValueType.COLOR_ARGB8, newArgb)
                }
            }
        }

        if (filePathOverrides.isNotEmpty()) {
            val resPool = table.stringPool
            if (resPool != null) {
                for (strItem in resPool) {
                    val existing = strItem.get() ?: continue
                    val replacement = filePathOverrides[existing] ?: continue
                    strItem.set(replacement)
                }
            }
        }

        table.refreshFull()
        return table.bytes
    }

    private fun rewriteReferencedArscString(
        value: String,
        oldPackage: String,
        newPackage: String,
        isAuthority: Boolean,
        forcedAuthorityRemaps: Map<String, String>,
        forcedPermissionRemaps: Map<String, String>
    ): String? {
        if (value.isBlank()) return null
        forcedAuthorityRemaps[value]?.let { return it }
        forcedPermissionRemaps[value]?.let { return it }

        if (isAuthority && !value.any { it.isWhitespace() }) {
            val remapped = rewriteAuthoritiesList(
                raw = value,
                oldPkg = oldPackage,
                newPkg = newPackage,
                onlyRemapOwnPackage = false,
                forcedRemaps = forcedAuthorityRemaps
            )
            return if (remapped != value) remapped else null
        }

        val tokens = value.split(';')
        var changed = false
        val mappedTokens = tokens.map { rawTok ->
            val t = rawTok.trim()
            val mapped = forcedAuthorityRemaps[t]
                ?: forcedPermissionRemaps[t]
                ?: when {
                    t == oldPackage -> newPackage
                    t.startsWith("$oldPackage.") || t.startsWith("$oldPackage:") ->
                        newPackage + t.removePrefix(oldPackage)
                    else -> t
                }
            if (mapped != t) changed = true
            mapped
        }
        return if (changed) mappedTokens.joinToString(";") else null
    }

    private fun looksLikeJavaClassSuffix(value: String): Boolean {
        val last = value.substringAfterLast('.', "")
        return last.isNotEmpty() && last[0].isUpperCase() && !last.contains('_') && !value.endsWith(".provider")
    }

    /**
     * Merges split AndroidManifest.xml documents into the base manifest via ARSCLib AndroidManifestBlockMerger,
     * preserving feature split activities/services/receivers/providers/permissions/queries and stripping split markers if requested.
     */
    fun mergeManifests(
        baseManifestBytes: ByteArray,
        splitManifests: List<ByteArray>,
        packageName: String,
        stripSplitMetadata: Boolean = true
    ): ByteArray {
        val baseManifest = AndroidManifestBlock.load(ByteArrayInputStream(baseManifestBytes))
        if (splitManifests.isNotEmpty()) {
            val merger = AndroidManifestBlockMerger().initializeBase(baseManifest)
            for (splitBytes in splitManifests) {
                if (splitBytes.size < 8) continue
                val splitManifest = AndroidManifestBlock.load(ByteArrayInputStream(splitBytes))
                merger.merge(splitManifest)
            }
            baseManifest.refreshFull()
        }
        val mergedBytes = writeXmlDocToBytes(baseManifest)
        return if (stripSplitMetadata) {
            rewriteManifest(
                mergedBytes,
                RewriteConfig(
                    oldPackageName = packageName,
                    newPackageName = packageName,
                    rewriteAuthorities = false,
                    stripSplitMetadata = true,
                    stripSharedUserId = false,
                    expandRelativeClasses = false
                )
            )
        } else {
            mergedBytes
        }
    }

    /**
     * Merges resources.arsc from base + feature/config splits using TableBlock.merge().
     * Fast-paths to baseArscBytes when no splits carry a valid RES_TABLE_TYPE table.
     */
    fun mergeArscs(baseArscBytes: ByteArray?, splitArscs: List<ByteArray>): ByteArray? {
        val validSplits = splitArscs.filter { ArscParser.isValidArscTable(it) }
        val baseValid = baseArscBytes != null && ArscParser.isValidArscTable(baseArscBytes)
        if (!baseValid) {
            if (validSplits.isEmpty()) return baseArscBytes
            val firstTable = TableBlock.load(ByteArrayInputStream(validSplits.first()))
            for (i in 1 until validSplits.size) {
                firstTable.merge(TableBlock.load(ByteArrayInputStream(validSplits[i])))
            }
            firstTable.refreshFull()
            return firstTable.bytes
        }
        if (validSplits.isEmpty()) return baseArscBytes
        val baseTable = TableBlock.load(ByteArrayInputStream(baseArscBytes))
        for (splitBytes in validSplits) {
            baseTable.merge(TableBlock.load(ByteArrayInputStream(splitBytes)))
        }
        baseTable.refreshFull()
        return baseTable.bytes
    }

    private fun loadManifest(bytes: ByteArray, arscBytes: ByteArray?): AndroidManifestBlock {
        val manifest = AndroidManifestBlock.load(ByteArrayInputStream(bytes))
        if (arscBytes != null && ArscParser.isValidArscTable(arscBytes)) {
            runCatching {
                val table = TableBlock.load(ByteArrayInputStream(arscBytes))
                table.pickOne()?.let { pkg -> manifest.setPackageBlock(pkg) }
            }
        }
        return manifest
    }

    private fun writeXmlDocToBytes(doc: ResXmlDocument): ByteArray {
        val tempFile: File = File.createTempFile("axml_out_", ".xml")
        return try {
            doc.writeBytes(tempFile)
            tempFile.readBytes()
        } finally {
            tempFile.delete()
        }
    }

    private fun expandAttributeClassName(el: ResXmlElement, attrName: String, oldPackageName: String) {
        val attr = findAttr(el, attrName) ?: return
        if (attr.valueType != ValueType.STRING) return
        val cur = attr.valueAsString ?: return
        if (cur.isBlank()) return
        val expanded = expandClassName(cur, oldPackageName)
        if (expanded != cur) {
            attr.setValueAsString(expanded)
        }
    }

    private fun expandClassName(className: String, oldPackageName: String): String {
        return when {
            className.startsWith(".") -> oldPackageName + className
            !className.contains('.') -> "$oldPackageName.$className"
            else -> className
        }
    }

    private fun rewriteAuthoritiesList(
        raw: String,
        oldPkg: String,
        newPkg: String,
        onlyRemapOwnPackage: Boolean = false,
        forcedRemaps: Map<String, String> = emptyMap()
    ): String {
        return raw.split(';').joinToString(";") { token ->
            val trimmed = token.trim()
            val mapped = forcedRemaps[trimmed] ?: when {
                trimmed.isEmpty() -> trimmed
                trimmed == oldPkg -> newPkg
                trimmed.startsWith("$oldPkg.") -> newPkg + trimmed.removePrefix(oldPkg)
                onlyRemapOwnPackage -> trimmed
                trimmed.startsWith(".") -> newPkg + trimmed
                oldPkg.isNotEmpty() && trimmed.contains(oldPkg) -> trimmed.replace(oldPkg, newPkg)
                else -> "$newPkg.$trimmed"
            }
            forcedRemaps[mapped] ?: mapped
        }
    }

    private fun isLauncherComponent(el: ResXmlElement): Boolean {
        val filterIter = el.getElements("intent-filter")
        while (filterIter.hasNext()) {
            val filter = filterIter.next()
            var hasMain = false
            var hasLauncher = false
            val actionIter = filter.getElements("action")
            while (actionIter.hasNext()) {
                if (attrString(actionIter.next(), "name") == ACTION_MAIN) hasMain = true
            }
            val catIter = filter.getElements("category")
            while (catIter.hasNext()) {
                if (attrString(catIter.next(), "name") == CATEGORY_LAUNCHER) hasLauncher = true
            }
            if (hasMain && hasLauncher) return true
        }
        return false
    }

    private fun findAttr(el: ResXmlElement, name: String): ResXmlAttribute? {
        return el.searchAttributeByName(name)
    }

    private fun attrString(el: ResXmlElement, name: String): String? {
        val attr = findAttr(el, name) ?: return null
        return when (attr.valueType) {
            ValueType.STRING -> attr.valueAsString
            ValueType.BOOLEAN -> attr.valueAsBoolean.toString()
            ValueType.DEC -> attr.data.toString()
            ValueType.HEX -> "0x%08x".format(attr.data)
            ValueType.REFERENCE -> "@0x%08x".format(attr.data)
            else -> attr.valueAsString ?: attr.data.toString()
        }
    }

    private fun attrInt(el: ResXmlElement, name: String): Int? {
        val attr = findAttr(el, name) ?: return null
        return when (attr.valueType) {
            ValueType.DEC, ValueType.HEX -> attr.data
            ValueType.STRING -> attr.valueAsString?.toIntOrNull()
            else -> null
        }
    }

    private fun attrBool(el: ResXmlElement, name: String): Boolean? {
        val attr = findAttr(el, name) ?: return null
        return when (attr.valueType) {
            ValueType.BOOLEAN -> attr.valueAsBoolean
            ValueType.DEC, ValueType.HEX -> attr.data != 0
            ValueType.STRING -> attr.valueAsString?.lowercase()?.toBooleanStrictOrNull()
            else -> null
        }
    }

    private fun attrRef(el: ResXmlElement, name: String): Int {
        val attr = findAttr(el, name) ?: return 0
        return if (attr.valueType == ValueType.REFERENCE) attr.data else 0
    }

    private fun resolveLabelAttribute(attr: ResXmlAttribute?, arscBytes: ByteArray?): String? {
        if (attr == null) return null
        return when (attr.valueType) {
            ValueType.STRING -> attr.valueAsString
            ValueType.REFERENCE -> {
                ArscParser.resolveStringResource(arscBytes, attr.data)
                    ?: "@0x%08x".format(attr.data)
            }
            else -> attr.valueAsString
        }
    }
}
