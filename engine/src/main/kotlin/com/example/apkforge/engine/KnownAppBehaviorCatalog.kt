package com.example.apkforge.engine

import com.example.apkforge.model.CompatibilityVerdict
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class KnownAppBehavior(
    val prefix: String,
    val family: String,
    val verdict: String,
    val reasonEn: String,
    val reasonAr: String,
    val alternativeEn: String,
    val alternativeAr: String
) {
    fun parsedVerdict(): CompatibilityVerdict = runCatching {
        CompatibilityVerdict.valueOf(verdict)
    }.getOrDefault(CompatibilityVerdict.WORKS_WITH_LIMITS)
}

data class KnownAppBehaviorCatalogFile(
    val schemaVersion: Int = 1,
    val updatedAt: String = "",
    val entries: List<KnownAppBehavior> = emptyList()
)

/**
 * Offline, versioned lookup of popular app families known to enforce signature/attestation checks.
 * Parsed directly with kotlinx.serialization JsonElement so :engine needs no serialization plugin or R8 reflection keeps.
 */
object KnownAppBehaviorCatalog {

    private val catalog: KnownAppBehaviorCatalogFile by lazy {
        val stream = KnownAppBehaviorCatalog::class.java.classLoader
            ?.getResourceAsStream("known_app_behaviors.json")
            ?: return@lazy KnownAppBehaviorCatalogFile()
        runCatching {
            val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = Json.parseToJsonElement(raw).jsonObject
            val schemaVersion = root["schemaVersion"]?.jsonPrimitive?.intOrNull ?: 1
            val updatedAt = root["updatedAt"]?.jsonPrimitive?.content.orEmpty()
            val list = root["entries"]?.jsonArray?.mapNotNull { elem ->
                val obj = elem.jsonObject
                val prefix = obj["prefix"]?.jsonPrimitive?.content ?: return@mapNotNull null
                KnownAppBehavior(
                    prefix = prefix,
                    family = obj["family"]?.jsonPrimitive?.content.orEmpty(),
                    verdict = obj["verdict"]?.jsonPrimitive?.content ?: "WORKS_WITH_LIMITS",
                    reasonEn = obj["reasonEn"]?.jsonPrimitive?.content.orEmpty(),
                    reasonAr = obj["reasonAr"]?.jsonPrimitive?.content.orEmpty(),
                    alternativeEn = obj["alternativeEn"]?.jsonPrimitive?.content.orEmpty(),
                    alternativeAr = obj["alternativeAr"]?.jsonPrimitive?.content.orEmpty()
                )
            }.orEmpty()
            KnownAppBehaviorCatalogFile(schemaVersion, updatedAt, list)
        }.getOrDefault(KnownAppBehaviorCatalogFile())
    }

    val schemaVersion: Int get() = catalog.schemaVersion
    val entries: List<KnownAppBehavior> get() = catalog.entries

    fun findForPackage(packageName: String): KnownAppBehavior? {
        val lower = packageName.trim().lowercase()
        if (lower.isBlank()) return null
        return catalog.entries
            .sortedByDescending { it.prefix.length }
            .firstOrNull { entry ->
                val p = entry.prefix.lowercase()
                lower == p || lower.startsWith("$p.")
            }
    }
}
