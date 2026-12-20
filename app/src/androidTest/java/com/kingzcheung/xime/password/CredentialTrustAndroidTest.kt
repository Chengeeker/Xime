package com.kingzcheung.xime.password

import android.content.pm.PackageManager
import android.os.Build
import androidx.credentials.provider.CallingAppInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CredentialTrustAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun rpBoundaryUsesBundledPublicAndPrivateSuffixes() {
        val web = requireNotNull(CredentialOrigins.web("org.example", "https://accounts.example.co.uk"))
        assertTrue(CredentialOrigins.accepts(web, "accounts.example.co.uk", null))
        assertTrue(CredentialOrigins.accepts(web, "example.co.uk", ByteArray(32)))
        assertFalse(CredentialOrigins.accepts(web, "co.uk", ByteArray(32)))
        assertFalse(CredentialOrigins.accepts(web, "example.com", null))
        val tenant = requireNotNull(CredentialOrigins.web("org.example", "https://alice.github.io:8443"))
        assertTrue(CredentialOrigins.accepts(tenant, "alice.github.io", null))
        assertFalse(CredentialOrigins.accepts(tenant, "github.io", null))
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    @Suppress("DEPRECATION")
    fun localAppCannotSupplyAPrivilegedOriginOrHash() {
        val name = context.packageName
        val signing = requireNotNull(context.packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo)
        val certificate = requireNotNull(signing.apkContentsSigners).single().toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate)
        val app = CallingAppInfo(name, signing)
        val identity = requireNotNull(CredentialTrust.password(app))
        assertEquals("android:apk-key-hash:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest), identity.origin)
        assertEquals("androidapp://$name", identity.uri)
        assertEquals(identity, CredentialTrust.autofill(context, name, null, null))
        assertFalse(CredentialTrust.trustedBrowser(context, name))
        assertNull(CredentialTrust.autofill(context, name, "example.org", "https"))
        assertNull(CredentialTrust.autofill(context, name, "example.org", "http"))
        assertNull(CredentialTrust.password(CallingAppInfo(name, signing, "https://example.org")))
        assertNull(CredentialTrust.password(CallingAppInfo("com.android.chrome", signing, "https://example.org")))
        runBlocking {
            assertNull(CredentialTrust.passkey(app, "example.org", ByteArray(32)))
            assertNull(CredentialTrust.passkey(null, "example.org", null))
        }
    }
}
