package com.example

import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.engine.ContactDeveloperIntentHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.security.MessageDigest
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContactAndSettingsTest {

    @Test
    fun stringsEnAndArHaveExactKeyAndPlaceholderParity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val enRes = app.resources
        val arConfig = Configuration(enRes.configuration).apply { setLocale(Locale("ar")) }
        val arRes = app.createConfigurationContext(arConfig).resources

        val placeholderRegex = Regex("""%(\d+\$)?(\.\d+)?[dfs]""")
        val fields = R.string::class.java.declaredFields
        assertTrue(fields.isNotEmpty())
        for (field in fields) {
            val id = field.getInt(null)
            val enVal = enRes.getString(id)
            val arVal = arRes.getString(id)
            assertTrue("EN blank for ${field.name}", enVal.isNotBlank())
            assertTrue("AR blank for ${field.name}", arVal.isNotBlank())

            val enPlaceholders = placeholderRegex.findAll(enVal).map { it.value }.sorted().toList()
            val arPlaceholders = placeholderRegex.findAll(arVal).map { it.value }.sorted().toList()
            assertEquals(
                "Format placeholder mismatch between EN ('$enVal') and AR ('$arVal') for ${field.name}",
                enPlaceholders,
                arPlaceholders
            )
        }
    }

    @Test
    fun developerPhotoDrawableIsByteIdentical() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val rawBytes = app.resources.openRawResource(R.drawable.developer_photo).use { it.readBytes() }
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(rawBytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(
            "8861376a9ab3bbe3282e2a0e3ab5a6aabcfb8db201ba79c871daba45d98289da",
            sha256
        )
    }

    @Test
    fun readAppVersionReflectsPackageManagerInfo() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val meta = ContactDeveloperIntentHelper.readAppVersion(app)
        assertEquals("1.0.1", meta.versionName)
        assertEquals(2L, meta.versionCode)
    }

    @Test
    fun whatsAppIntentTriesPackagesThenBrowserAndFallsBackSafely() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val spm = Shadows.shadowOf(app.packageManager)

        // 1. Neither WhatsApp nor browser installed -> safe false return, no crash
        assertFalse(ContactDeveloperIntentHelper.launchWhatsApp(app))

        // 2. Clipboard copy works as fallback
        assertTrue(
            ContactDeveloperIntentHelper.copyToClipboard(
                app,
                "WhatsApp",
                ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY
            )
        )
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_DISPLAY,
            cm.primaryClip?.getItemAt(0)?.text?.toString()
        )

        // 3. Register WhatsApp Business only -> picks com.whatsapp.w4b
        val waBizComp = ComponentName(ContactDeveloperIntentHelper.PKG_WHATSAPP_BUSINESS, "com.whatsapp.Main")
        spm.addActivityIfNotPresent(waBizComp)
        val bizFilter = IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("https")
            addDataAuthority("wa.me", null)
        }
        spm.addIntentFilterForActivity(waBizComp, bizFilter)
        assertTrue(ContactDeveloperIntentHelper.launchWhatsApp(app))
        val launchedBiz = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(ContactDeveloperIntentHelper.PKG_WHATSAPP_BUSINESS, launchedBiz.`package`)
        assertEquals(ContactDeveloperIntentHelper.DEVELOPER_WHATSAPP_URL, launchedBiz.dataString)

        // 4. Register official WhatsApp too -> prefers com.whatsapp first
        val waComp = ComponentName(ContactDeveloperIntentHelper.PKG_WHATSAPP, "com.whatsapp.Main")
        spm.addActivityIfNotPresent(waComp)
        spm.addIntentFilterForActivity(waComp, bizFilter)
        assertTrue(ContactDeveloperIntentHelper.launchWhatsApp(app))
        val launchedPrimary = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(ContactDeveloperIntentHelper.PKG_WHATSAPP, launchedPrimary.`package`)
    }

    @Test
    fun gmailIntentUsesSendToMailtoWithMetadataAndFallsBackSafely() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val spm = Shadows.shadowOf(app.packageManager)
        val versionMeta = ContactDeveloperIntentHelper.readAppVersion(app)

        // Verify email intent structure directly
        val rawEmail = ContactDeveloperIntentHelper.buildEmailIntent(app, versionMeta)
        assertEquals(Intent.ACTION_SENDTO, rawEmail.action)
        assertEquals("mailto:", rawEmail.dataString)
        val recipients = rawEmail.getStringArrayExtra(Intent.EXTRA_EMAIL)
        assertNotNull(recipients)
        assertEquals(ContactDeveloperIntentHelper.DEVELOPER_EMAIL, recipients!!.first())
        val subject = rawEmail.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        assertTrue(subject.contains("1.0.1"))
        val body = rawEmail.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(body.contains("1.0.1"))
        assertTrue(body.contains("(2)"))

        // 1. No email app -> safe false return
        assertFalse(ContactDeveloperIntentHelper.launchEmail(app, versionMeta))

        // 2. Register generic email app -> creates chooser safely
        val genericEmail = ComponentName("org.mozilla.thunderbird", "org.mozilla.thunderbird.Compose")
        spm.addActivityIfNotPresent(genericEmail)
        val mailFilter = IntentFilter(Intent.ACTION_SENDTO).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("mailto")
        }
        spm.addIntentFilterForActivity(genericEmail, mailFilter)
        assertTrue(ContactDeveloperIntentHelper.launchEmail(app, versionMeta))
        val startedChooser = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, startedChooser.action)

        // 3. Register Gmail -> prefers com.google.android.gm directly
        val gmailComp = ComponentName(ContactDeveloperIntentHelper.PKG_GMAIL, "com.google.android.gm.ComposeActivity")
        spm.addActivityIfNotPresent(gmailComp)
        spm.addIntentFilterForActivity(gmailComp, mailFilter)
        assertTrue(ContactDeveloperIntentHelper.launchEmail(app, versionMeta))
        val startedGmail = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(ContactDeveloperIntentHelper.PKG_GMAIL, startedGmail.`package`)
    }

    @Test
    fun manifestNetworkPermissionsAreStrictlyScopedForUpdater() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        @Suppress("DEPRECATION")
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue(
            "GitHub Releases updater requires INTERNET permission",
            perms.contains(android.Manifest.permission.INTERNET)
        )
        assertTrue(
            "GitHub Releases updater requires ACCESS_NETWORK_STATE permission",
            perms.contains(android.Manifest.permission.ACCESS_NETWORK_STATE)
        )
        val nsc = java.io.File("src/main/res/xml/network_security_config.xml").readText()
        assertTrue("Cleartext traffic must be disabled", nsc.contains("cleartextTrafficPermitted=\"false\""))
        assertTrue("Must allowlist api.github.com", nsc.contains("api.github.com"))
    }
}
