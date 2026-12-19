package com.example.apkforge.engine

import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date

/**
 * Standard-compliant X.509 v3 self-signed certificate generator using BouncyCastle.
 */
object BouncyCertificateGenerator {

    data class KeyOptions(
        val alias: String,
        val isEc: Boolean = false,
        val keySize: Int = 3072, // 2048, 3072 for RSA; 256 for EC
        val commonName: String = "APK Forge Developer",
        val organization: String = "APK Forge",
        val organizationalUnit: String = "Mobile Engineering",
        val country: String = "US",
        val validityYears: Int = 25
    )

    fun generateKeyPair(options: KeyOptions): KeyPair {
        return if (options.isEc) {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            kpg.generateKeyPair()
        } else {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(options.keySize, SecureRandom())
            kpg.generateKeyPair()
        }
    }

    fun generateSelfSignedCertificate(keyPair: KeyPair, options: KeyOptions): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24 * 3600 * 1000L)
        val notAfter = Date(now + options.validityYears.toLong() * 365 * 24 * 3600 * 1000L)

        val nameBuilder = X500NameBuilder(BCStyle.INSTANCE)
        nameBuilder.addRDN(BCStyle.CN, options.commonName)
        if (options.organization.isNotBlank()) {
            nameBuilder.addRDN(BCStyle.O, options.organization)
        }
        if (options.organizationalUnit.isNotBlank()) {
            nameBuilder.addRDN(BCStyle.OU, options.organizationalUnit)
        }
        if (options.country.isNotBlank()) {
            nameBuilder.addRDN(BCStyle.C, options.country.take(2).uppercase())
        }
        val x500Name = nameBuilder.build()

        val serial = BigInteger(64, SecureRandom()).abs()
        val certBuilder = JcaX509v3CertificateBuilder(
            x500Name,
            serial,
            notBefore,
            notAfter,
            x500Name,
            keyPair.public
        )

        val sigAlgName = if (options.isEc) "SHA256withECDSA" else "SHA256withRSA"
        val contentSigner = JcaContentSignerBuilder(sigAlgName).build(keyPair.private)
        val certHolder = certBuilder.build(contentSigner)

        return JcaX509CertificateConverter().getCertificate(certHolder)
    }
}
