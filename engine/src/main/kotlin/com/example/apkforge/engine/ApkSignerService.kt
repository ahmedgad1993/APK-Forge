package com.example.apkforge.engine

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.example.apkforge.model.CertificateInfo
import java.io.File
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Production APK Signing & Verification Service powered directly by Google's official 'apksig' library.
 * Supports APK Signature Scheme v1 (JAR), v2, and v3 with cryptographic digest verification.
 */
class ApkSignerService {

    data class SignParams(
        val inputApk: File,
        val outputApk: File,
        val privateKey: PrivateKey,
        val certificate: X509Certificate,
        val keyAlias: String,
        val minSdk: Int = 24,
        val enableV1: Boolean = true,
        val enableV2: Boolean = true,
        val enableV3: Boolean = true
    )

    data class SignatureReport(
        val isVerified: Boolean,
        val v1Verified: Boolean,
        val v2Verified: Boolean,
        val v3Verified: Boolean,
        val signerSubjectDn: String,
        val certSha256Fingerprint: String,
        val certSha1Fingerprint: String,
        val diagnosticsMessage: String,
        val certificates: List<CertificateInfo>
    )

    fun sign(params: SignParams): SignatureReport {
        if (!params.inputApk.exists()) {
            throw IllegalArgumentException("Input APK does not exist: ${params.inputApk.absolutePath}")
        }

        val tempOutput = File(params.outputApk.parentFile, "${params.outputApk.name}.sign.tmp")
        if (tempOutput.exists()) tempOutput.delete()

        try {
            val signerConfig = ApkSigner.SignerConfig.Builder(
                params.keyAlias,
                params.privateKey,
                listOf(params.certificate)
            ).build()

            val builder = ApkSigner.Builder(listOf(signerConfig))
                .setInputApk(params.inputApk)
                .setOutputApk(tempOutput)
                .setOtherSignersSignaturesPreserved(false)
                .setMinSdkVersion(params.minSdk)
                .setV1SigningEnabled(params.enableV1 || params.minSdk < 24)
                .setV2SigningEnabled(params.enableV2)
                .setV3SigningEnabled(params.enableV3)

            builder.build().sign()

            if (params.outputApk.exists()) params.outputApk.delete()
            if (!tempOutput.renameTo(params.outputApk)) {
                tempOutput.copyTo(params.outputApk, overwrite = true)
                tempOutput.delete()
            }

            return verify(params.outputApk, params.minSdk)
        } catch (t: Throwable) {
            if (tempOutput.exists()) tempOutput.delete()
            if (params.outputApk.exists()) params.outputApk.delete()
            throw t
        }
    }

    fun verify(apkFile: File, minSdk: Int = 24): SignatureReport {
        if (!apkFile.exists() || apkFile.length() < 22) {
            return SignatureReport(
                isVerified = false,
                v1Verified = false,
                v2Verified = false,
                v3Verified = false,
                signerSubjectDn = "Unknown",
                certSha256Fingerprint = "",
                certSha1Fingerprint = "",
                diagnosticsMessage = "APK file missing or too small",
                certificates = emptyList()
            )
        }

        val verifier = ApkVerifier.Builder(apkFile)
            .setMinCheckedPlatformVersion(minSdk)
            .build()
        val result = verifier.verify()

        val isVerified = result.isVerified
        val v1 = result.isVerifiedUsingV1Scheme
        val v2 = result.isVerifiedUsingV2Scheme
        val v3 = result.isVerifiedUsingV3Scheme

        val certInfos = mutableListOf<CertificateInfo>()
        val mdSha256 = MessageDigest.getInstance("SHA-256")
        val mdSha1 = MessageDigest.getInstance("SHA-1")
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)

        for (cert in result.signerCertificates) {
            val sha256 = mdSha256.digest(cert.encoded).joinToString(":") { "%02X".format(it) }
            val sha1 = mdSha1.digest(cert.encoded).joinToString(":") { "%02X".format(it) }

            val schemeLabel = when {
                v2 && v3 -> "v2 + v3"
                v3 -> "v3"
                v2 -> "v2"
                v1 -> "v1 (JAR)"
                else -> "Unverified"
            }

            certInfos.add(
                CertificateInfo(
                    subjectDn = cert.subjectDN.name,
                    issuerDn = cert.issuerDN.name,
                    serialNumber = cert.serialNumber.toString(16).uppercase(),
                    validFrom = sdf.format(cert.notBefore),
                    validUntil = sdf.format(cert.notAfter),
                    sha256Fingerprint = sha256,
                    sha1Fingerprint = sha1,
                    signatureScheme = schemeLabel
                )
            )
        }

        val primaryCert = certInfos.firstOrNull()
        val schemes = buildList {
            if (v1) add("v1")
            if (v2) add("v2")
            if (v3) add("v3")
        }.joinToString(" + ")

        val allErrors = result.allErrors.joinToString("; ") { it.toString() }
        val msg = if (isVerified) {
            "Verified cryptographically via Google apksig ($schemes schemes active)"
        } else {
            if (allErrors.isNotBlank()) "Verification failed: $allErrors" else "Unsigned APK"
        }

        return SignatureReport(
            isVerified = isVerified,
            v1Verified = v1,
            v2Verified = v2,
            v3Verified = v3,
            signerSubjectDn = primaryCert?.subjectDn ?: "Unsigned",
            certSha256Fingerprint = primaryCert?.sha256Fingerprint ?: "",
            certSha1Fingerprint = primaryCert?.sha1Fingerprint ?: "",
            diagnosticsMessage = msg,
            certificates = certInfos
        )
    }
}
