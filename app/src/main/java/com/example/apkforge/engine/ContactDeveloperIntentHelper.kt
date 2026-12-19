package com.example.apkforge.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.example.R

object ContactDeveloperIntentHelper {

    const val DEVELOPER_WHATSAPP_DISPLAY = "+20 101 374 9174"
    const val DEVELOPER_WHATSAPP_URL = "https://wa.me/201013749174"
    const val DEVELOPER_EMAIL = "wekagad1993@gmail.com"
    const val PKG_WHATSAPP = "com.whatsapp"
    const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val PKG_GMAIL = "com.google.android.gm"

    data class AppVersionMetadata(
        val versionName: String,
        val versionCode: Long
    )

    @Suppress("DEPRECATION")
    fun readAppVersion(context: Context): AppVersionMetadata {
        return try {
            val pm = context.packageManager
            val info: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                pm.getPackageInfo(context.packageName, 0)
            }
            val vName = info.versionName?.takeIf { it.isNotBlank() } ?: com.example.BuildConfig.VERSION_NAME
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
            AppVersionMetadata(versionName = vName, versionCode = vCode)
        } catch (_: Throwable) {
            AppVersionMetadata(
                versionName = com.example.BuildConfig.VERSION_NAME,
                versionCode = com.example.BuildConfig.VERSION_CODE.toLong()
            )
        }
    }

    fun buildWhatsAppIntent(targetPackage: String? = null): Intent {
        return Intent(Intent.ACTION_VIEW, Uri.parse(DEVELOPER_WHATSAPP_URL)).apply {
            if (!targetPackage.isNullOrBlank()) {
                setPackage(targetPackage)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildEmailIntent(
        context: Context,
        versionInfo: AppVersionMetadata = readAppVersion(context),
        targetPackage: String? = null
    ): Intent {
        val subject = context.getString(R.string.contact_email_subject_fmt, versionInfo.versionName)
        val body = context.getString(
            R.string.contact_email_body_fmt,
            versionInfo.versionName,
            versionInfo.versionCode,
            Build.VERSION.RELEASE ?: "unknown",
            Build.VERSION.SDK_INT,
            Build.MANUFACTURER ?: "unknown",
            Build.MODEL ?: "unknown"
        )
        return Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(DEVELOPER_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            if (!targetPackage.isNullOrBlank()) {
                setPackage(targetPackage)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun launchWhatsApp(context: Context): Boolean {
        val pm = context.packageManager
        val candidates = listOf(PKG_WHATSAPP, PKG_WHATSAPP_BUSINESS, null)
        for (pkg in candidates) {
            val intent = buildWhatsAppIntent(pkg)
            if (intent.resolveActivity(pm) != null) {
                val started = runCatching {
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
                if (started) return true
            }
        }
        return false
    }

    fun launchEmail(
        context: Context,
        versionInfo: AppVersionMetadata = readAppVersion(context)
    ): Boolean {
        val pm = context.packageManager
        val gmailIntent = buildEmailIntent(context, versionInfo, targetPackage = PKG_GMAIL)
        if (gmailIntent.resolveActivity(pm) != null) {
            val started = runCatching {
                context.startActivity(gmailIntent)
                true
            }.getOrDefault(false)
            if (started) return true
        }

        val genericEmail = buildEmailIntent(context, versionInfo, targetPackage = null)
        if (genericEmail.resolveActivity(pm) != null) {
            val chooser = Intent.createChooser(
                genericEmail,
                context.getString(R.string.contact_gmail_chooser_title)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val started = runCatching {
                context.startActivity(chooser)
                true
            }.getOrDefault(false)
            if (started) return true
        }
        return false
    }

    fun copyToClipboard(context: Context, label: String, text: String): Boolean {
        return runCatching {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cb.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        }.getOrDefault(false)
    }
}
