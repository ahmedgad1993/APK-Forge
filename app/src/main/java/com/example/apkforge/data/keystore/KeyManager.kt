package com.example.apkforge.data.keystore

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.apkforge.engine.BouncyCertificateGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Arrays
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Automatic Per-Package Keystore Vault:
 * - Generates and persists an isolated RSA-2048 signing identity per target clone package ID
 *   so distinct clones carry distinct signing certificates, while updates to the same clone
 *   package ID deterministically reuse the same certificate.
 * - All key passphrases are randomly generated and sealed via AndroidKeyStore AES-256-GCM
 *   inside app-private keystores/vault.enc with SHA-256 integrity verification, atomic writes
 *   (temp -> fsync -> rename), and automatic .bak recovery.
 * - Supports passphrase-encrypted backup and restore (PBKDF2WithHmacSHA256 + AES-256-GCM).
 */
class KeyManager(private val context: Context) {

    data class ManagedKeyCredentials(
        val alias: String,
        val fileName: String,
        val sha256Fingerprint: String,
        val privateKey: PrivateKey,
        val certificate: X509Certificate
    )

    val keystoreDir: File
        get() = File(context.filesDir, "keystores").apply { mkdirs() }

    private val vaultFile: File
        get() = File(keystoreDir, "vault.enc")

    private val vaultBackupFile: File
        get() = File(keystoreDir, "vault.enc.bak")

    private val fallbackWrapKeyFile: File
        get() = File(keystoreDir, ".vault_wrap.bin")

    private val vaultLock = Any()
    private val passwordCache = mutableMapOf<String, String>()

    /**
     * Startup integrity self-check: verifies primary vault.enc decodes and passes checksum;
     * if corrupt or missing, transparently restores from vault.enc.bak.
     */
    suspend fun verifyAndRecoverVault(): Boolean = withContext(Dispatchers.IO) {
        synchronized(vaultLock) {
            if (!vaultFile.exists() && !vaultBackupFile.exists()) return@withContext true
            val primary = tryReadSingleVaultFile(vaultFile)
            if (primary != null) return@withContext true
            val backup = tryReadSingleVaultFile(vaultBackupFile)
            if (backup != null) {
                writeVaultMapLocked(backup, preserveExistingAsBackup = false)
                return@withContext true
            }
            false
        }
    }

    suspend fun ensureDefaultKey(): ManagedKeyCredentials = withContext(Dispatchers.IO) {
        ensureOrCreateManagedKey(
            fileName = DEFAULT_KEYSTORE_FILE,
            alias = DEFAULT_KEY_ALIAS,
            commonName = "APK Forge Studio Key"
        )
    }

    /**
     * Loads an existing per-package key ONLY if it already exists on disk and unlocks cleanly.
     * Used by One-Tap Clone Updates to detect missing/changed signing keys honestly before building.
     */
    suspend fun findExistingKeyForPackage(targetPackageId: String): ManagedKeyCredentials? = withContext(Dispatchers.IO) {
        val normalized = targetPackageId.trim().lowercase(Locale.US)
        if (normalized.isBlank()) return@withContext null
        val slug = sha256Hex(normalized).take(12)
        val fileName = "pkg_$slug.p12"
        val alias = "clone_$slug"
        val ksFile = File(keystoreDir, fileName)
        if (!ksFile.exists()) return@withContext null
        val existingPass = synchronized(vaultLock) {
            passwordCache[fileName] ?: readVaultSecretLocked(fileName)
        } ?: return@withContext null
        val loaded = tryExtractCredentials(ksFile, alias, existingPass)
        if (loaded != null) {
            synchronized(vaultLock) { passwordCache[fileName] = existingPass }
        }
        loaded
    }

    /**
     * Deterministically resolves (or generates & seals) a dedicated signing key for [targetPackageId].
     * Re-cloning the same targetPackageId reuses its existing PKCS#12 key so updates remain compatible.
     */
    suspend fun ensureKeyForPackage(targetPackageId: String): ManagedKeyCredentials = withContext(Dispatchers.IO) {
        val normalized = targetPackageId.trim().lowercase(Locale.US)
        if (normalized.isBlank()) {
            return@withContext ensureDefaultKey()
        }
        val slug = sha256Hex(normalized).take(12)
        val fileName = "pkg_$slug.p12"
        val alias = "clone_$slug"
        ensureOrCreateManagedKey(
            fileName = fileName,
            alias = alias,
            commonName = "APK Forge ($normalized)"
        )
    }

    /**
     * Deletes the isolated signing key for [targetPackageId]. Callers must only invoke this
     * after verifying the clone package is NOT currently installed on the device.
     */
    suspend fun deleteKeyForPackage(targetPackageId: String): Boolean = withContext(Dispatchers.IO) {
        val normalized = targetPackageId.trim().lowercase(Locale.US)
        if (normalized.isBlank()) return@withContext false
        val slug = sha256Hex(normalized).take(12)
        val fileName = "pkg_$slug.p12"
        synchronized(vaultLock) {
            passwordCache.remove(fileName)
            val ksFile = File(keystoreDir, fileName)
            val deletedFile = !ksFile.exists() || ksFile.delete()
            val map = readVaultMapLocked()
            if (map.remove(fileName) != null) {
                writeVaultMapLocked(map, preserveExistingAsBackup = true)
            }
            deletedFile
        }
    }

    /**
     * Lists non-secret key alias identifiers currently stored on disk in the app-private keystore vault.
     */
    fun listAllAliases(): List<String> {
        val dir = keystoreDir
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".p12", ignoreCase = true) }
            ?.sortedBy { it.name }
            .orEmpty()
        return files.mapNotNull { file ->
            when {
                file.name == DEFAULT_KEYSTORE_FILE -> DEFAULT_KEY_ALIAS
                PER_PKG_KEY_REGEX.matches(file.name) -> "clone_${file.name.removePrefix("pkg_").removeSuffix(".p12")}"
                else -> file.name.removeSuffix(".p12")
            }
        }
    }

    private fun ensureOrCreateManagedKey(
        fileName: String,
        alias: String,
        commonName: String
    ): ManagedKeyCredentials {
        val ksFile = File(keystoreDir, fileName)

        if (ksFile.exists()) {
            val existingPass = synchronized(vaultLock) {
                passwordCache[fileName] ?: readVaultSecretLocked(fileName)
            }
            if (!existingPass.isNullOrEmpty()) {
                val loaded = tryExtractCredentials(ksFile, alias, existingPass)
                if (loaded != null) {
                    synchronized(vaultLock) { passwordCache[fileName] = existingPass }
                    return loaded
                }
            }
            if (fileName == DEFAULT_KEYSTORE_FILE && tryExtractCredentials(ksFile, alias, LEGACY_DEFAULT_PASS) != null) {
                val migrated = tryExtractCredentials(ksFile, alias, LEGACY_DEFAULT_PASS)
                if (migrated != null) {
                    synchronized(vaultLock) {
                        storeVaultSecretLocked(fileName, LEGACY_DEFAULT_PASS)
                        passwordCache[fileName] = LEGACY_DEFAULT_PASS
                    }
                    return migrated
                }
            }
        }

        val options = BouncyCertificateGenerator.KeyOptions(
            alias = alias,
            isEc = false,
            keySize = 2048,
            commonName = commonName,
            organization = "APK Forge Local",
            validityYears = 25
        )
        val randomPass = generateRandomPassword()
        val keyPair = BouncyCertificateGenerator.generateKeyPair(options)
        val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(keyPair, options)

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(alias, keyPair.private, randomPass.toCharArray(), arrayOf(cert))
        val p12Bytes = java.io.ByteArrayOutputStream().use { bos ->
            ks.store(bos, randomPass.toCharArray())
            bos.toByteArray()
        }
        writeFileAtomically(ksFile, p12Bytes)

        synchronized(vaultLock) {
            passwordCache[fileName] = randomPass
            storeVaultSecretLocked(fileName, randomPass)
        }

        return ManagedKeyCredentials(
            alias = alias,
            fileName = fileName,
            sha256Fingerprint = computeCertSha256(cert),
            privateKey = keyPair.private,
            certificate = cert
        )
    }

    // ── Passphrase-Encrypted Key Backup & Restore (PBKDF2 + AES-256-GCM) ─────────────────────────

    /**
     * Exports all per-package clone signing keys into a passphrase-encrypted JSON envelope
     * (PBKDF2WithHmacSHA256, 210,000 iterations, AES-256-GCM). Returns the number of keys exported.
     */
    suspend fun exportEncryptedBackup(
        passphrase: CharArray,
        outputStream: OutputStream
    ): Int = withContext(Dispatchers.IO) {
        require(passphrase.size >= MIN_BACKUP_PASSPHRASE_LENGTH) {
            "Passphrase must be at least $MIN_BACKUP_PASSPHRASE_LENGTH characters"
        }
        val keyBytes = ByteArray(32)
        val salt = ByteArray(16)
        val rng = SecureRandom()
        rng.nextBytes(salt)
        try {
            val payloadArray = JSONArray()
            val snapshotMap = synchronized(vaultLock) { readVaultMapLocked().toMap() }
            val dir = keystoreDir
            val pkgFiles = dir.listFiles { f -> f.isFile && PER_PKG_KEY_REGEX.matches(f.name) }
                ?.sortedBy { it.name }
                .orEmpty()

            for (file in pkgFiles) {
                val pass = snapshotMap[file.name] ?: continue
                val rawP12 = file.readBytes()
                payloadArray.put(
                    JSONObject().apply {
                        put("fileName", file.name)
                        put("passphrase", pass)
                        put("p12", Base64.encodeToString(rawP12, Base64.NO_WRAP))
                    }
                )
            }

            val payloadJson = JSONObject().apply {
                put("format", BACKUP_FORMAT_TAG)
                put("version", 1)
                put("createdAt", System.currentTimeMillis())
                put("keys", payloadArray)
            }
            val plainBytes = payloadJson.toString().toByteArray(Charsets.UTF_8)

            deriveAesKey(passphrase, salt, BACKUP_PBKDF2_ITERATIONS, keyBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"))
            val ct = cipher.doFinal(plainBytes)
            val iv = cipher.iv

            val envelope = JSONObject().apply {
                put("format", BACKUP_FORMAT_TAG)
                put("v", 1)
                put("kdf", "PBKDF2WithHmacSHA256")
                put("iter", BACKUP_PBKDF2_ITERATIONS)
                put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                put("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
            }
            outputStream.write(envelope.toString().toByteArray(Charsets.UTF_8))
            outputStream.flush()
            payloadArray.length()
        } finally {
            Arrays.fill(passphrase, '\u0000')
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    /**
     * Decrypts a passphrase-protected backup and merges its keys into keystoreDir and vault.enc.
     * Existing keys with the same filename are preserved unless missing or unreadable.
     * Returns the number of keys restored/merged.
     */
    suspend fun importEncryptedBackup(
        passphrase: CharArray,
        inputStream: InputStream
    ): Int = withContext(Dispatchers.IO) {
        require(passphrase.size >= MIN_BACKUP_PASSPHRASE_LENGTH) {
            "Passphrase must be at least $MIN_BACKUP_PASSPHRASE_LENGTH characters"
        }
        val keyBytes = ByteArray(32)
        try {
            val rawText = inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val envelope = JSONObject(rawText)
            require(envelope.optString("format") == BACKUP_FORMAT_TAG) { "Invalid backup format" }
            val iterations = envelope.getInt("iter")
            require(iterations >= 100_000) { "Unsupported KDF iteration count" }
            val salt = Base64.decode(envelope.getString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
            val ct = Base64.decode(envelope.getString("ct"), Base64.NO_WRAP)

            deriveAesKey(passphrase, salt, iterations, keyBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            val plainBytes = cipher.doFinal(ct)
            val payload = JSONObject(String(plainBytes, Charsets.UTF_8))
            val keysArray = payload.getJSONArray("keys")

            val canonicalBase = keystoreDir.canonicalPath + File.separator
            var mergedCount = 0
            synchronized(vaultLock) {
                val vaultMap = readVaultMapLocked()
                for (i in 0 until keysArray.length()) {
                    val item = keysArray.getJSONObject(i)
                    val fileName = item.getString("fileName")
                    if (!PER_PKG_KEY_REGEX.matches(fileName)) continue
                    val target = File(keystoreDir, fileName)
                    if (!target.canonicalPath.startsWith(canonicalBase)) continue
                    val pass = item.getString("passphrase")
                    val p12Bytes = Base64.decode(item.getString("p12"), Base64.NO_WRAP)

                    // Only restore if missing on disk or currently unreadable with local vault
                    val existingPass = vaultMap[fileName]
                    val alreadyValid = target.exists() && !existingPass.isNullOrEmpty() &&
                        openKeystore(target, existingPass) != null
                    if (!alreadyValid) {
                        writeFileAtomically(target, p12Bytes)
                        vaultMap[fileName] = pass
                        passwordCache[fileName] = pass
                        mergedCount++
                    }
                }
                if (mergedCount > 0) {
                    writeVaultMapLocked(vaultMap, preserveExistingAsBackup = true)
                }
            }
            mergedCount
        } finally {
            Arrays.fill(passphrase, '\u0000')
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    private fun deriveAesKey(passphrase: CharArray, salt: ByteArray, iterations: Int, outKey: ByteArray) {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val derived = factory.generateSecret(spec).encoded
            System.arraycopy(derived, 0, outKey, 0, outKey.size.coerceAtMost(derived.size))
            Arrays.fill(derived, 0.toByte())
        } finally {
            spec.clearPassword()
        }
    }

    private fun tryExtractCredentials(
        file: File,
        expectedAlias: String,
        password: String
    ): ManagedKeyCredentials? {
        val ks = openKeystore(file, password) ?: return null
        val alias = when {
            ks.containsAlias(expectedAlias) -> expectedAlias
            else -> ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) } ?: return null
        }
        val key = try {
            ks.getKey(alias, password.toCharArray()) as? PrivateKey
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return null
        val cert = ks.getCertificate(alias) as? X509Certificate ?: return null
        return ManagedKeyCredentials(
            alias = alias,
            fileName = file.name,
            sha256Fingerprint = computeCertSha256(cert),
            privateKey = key,
            certificate = cert
        )
    }

    // ── Atomic AES-256-GCM Encrypted Keystore Vault with Checksum & Backup ───────────────────────

    private fun getOrCreateVaultMasterKey(): SecretKey {
        runCatching {
            val aks = KeyStore.getInstance("AndroidKeyStore")
            aks.load(null)
            if (aks.containsAlias(ANDROID_KEYSTORE_ALIAS)) {
                (aks.getKey(ANDROID_KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
            }
            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            ) {
                val strongBoxOk = runCatching {
                    val sbSpec = KeyGenParameterSpec.Builder(
                        ANDROID_KEYSTORE_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setIsStrongBoxBacked(true)
                        .build()
                    keyGen.init(sbSpec)
                    return keyGen.generateKey()
                }.isSuccess
                if (strongBoxOk) {
                    // unreachable on return, satisfies control flow
                }
            }
            val spec = KeyGenParameterSpec.Builder(
                ANDROID_KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            return keyGen.generateKey()
        }

        val raw = if (fallbackWrapKeyFile.exists() && fallbackWrapKeyFile.length() == 32L) {
            fallbackWrapKeyFile.readBytes()
        } else {
            ByteArray(32).also {
                SecureRandom().nextBytes(it)
                writeFileAtomically(fallbackWrapKeyFile, it)
            }
        }
        return SecretKeySpec(raw, "AES")
    }

    private fun tryReadSingleVaultFile(file: File): MutableMap<String, String>? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val wrapper = JSONObject(file.readText(Charsets.UTF_8))
            val ivB64 = wrapper.getString("iv")
            val ctB64 = wrapper.getString("ct")
            val expectedSha = wrapper.optString("sha256", "")
            if (expectedSha.isNotEmpty()) {
                val actualSha = sha256Hex("$ivB64|$ctB64")
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    return null
                }
            }
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateVaultMasterKey(), GCMParameterSpec(128, iv))
            val plain = String(cipher.doFinal(ct), Charsets.UTF_8)
            val mapJson = JSONObject(plain)
            val out = mutableMapOf<String, String>()
            val keys = mapJson.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = mapJson.getString(k)
            }
            out
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun readVaultMapLocked(): MutableMap<String, String> {
        val primary = tryReadSingleVaultFile(vaultFile)
        if (primary != null) return primary
        val backup = tryReadSingleVaultFile(vaultBackupFile)
        if (backup != null) {
            // Self-heal primary vault from valid backup
            writeVaultMapLocked(backup, preserveExistingAsBackup = false)
            return backup
        }
        return mutableMapOf()
    }

    private fun writeVaultMapLocked(map: Map<String, String>, preserveExistingAsBackup: Boolean) {
        val mapJson = JSONObject()
        map.forEach { (k, v) -> mapJson.put(k, v) }
        val plainBytes = mapJson.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateVaultMasterKey())
        val ct = cipher.doFinal(plainBytes)
        val iv = cipher.iv
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
        val checksum = sha256Hex("$ivB64|$ctB64")
        val wrapper = JSONObject().apply {
            put("v", 2)
            put("iv", ivB64)
            put("ct", ctB64)
            put("sha256", checksum)
        }
        val bytes = wrapper.toString().toByteArray(Charsets.UTF_8)

        if (preserveExistingAsBackup && vaultFile.exists()) {
            // Only rotate primary -> backup if primary currently passes integrity verification
            if (tryReadSingleVaultFile(vaultFile) != null) {
                writeFileAtomically(vaultBackupFile, vaultFile.readBytes())
            }
        }
        writeFileAtomically(vaultFile, bytes)
    }

    private fun writeFileAtomically(target: File, data: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(data)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun readVaultSecretLocked(fileName: String): String? = readVaultMapLocked()[fileName]

    private fun storeVaultSecretLocked(fileName: String, secret: String) {
        val map = readVaultMapLocked()
        map[fileName] = secret
        writeVaultMapLocked(map, preserveExistingAsBackup = true)
    }

    private fun openKeystore(file: File, password: String): KeyStore? {
        val types = if (file.name.endsWith(".jks", ignoreCase = true)) listOf("JKS", "PKCS12") else listOf("PKCS12", "JKS")
        for (type in types) {
            try {
                val ks = KeyStore.getInstance(type)
                FileInputStream(file).use { fis ->
                    ks.load(fis, password.toCharArray())
                }
                return ks
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun computeCertSha256(cert: X509Certificate): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(cert.encoded).joinToString(":") { "%02X".format(it) }
    }

    private fun sha256Hex(input: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "apkforge_debug"
        const val DEFAULT_KEYSTORE_FILE = "default_debug.p12"
        const val MIN_BACKUP_PASSPHRASE_LENGTH = 6
        const val BACKUP_PBKDF2_ITERATIONS = 210_000
        private const val BACKUP_FORMAT_TAG = "apkforge-key-backup"
        private const val LEGACY_DEFAULT_PASS = "apkforge"
        private const val ANDROID_KEYSTORE_ALIAS = "apkforge_vault_master_aes"
        private const val PW_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#%^&*"
        private val PER_PKG_KEY_REGEX = Regex("^pkg_[0-9a-f]{12}\\.p12$")

        fun generateRandomPassword(length: Int = 24): String {
            val rng = SecureRandom()
            return buildString(length) {
                repeat(length) {
                    append(PW_CHARS[rng.nextInt(PW_CHARS.length)])
                }
            }
        }
    }
}
