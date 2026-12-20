package com.kingzcheung.xime.password

import android.app.PendingIntent
import android.content.Intent
import android.service.credentials.BeginGetCredentialOption as SystemOption
import android.service.credentials.BeginGetCredentialRequest as SystemRequest
import android.service.credentials.BeginGetCredentialResponse as SystemResponse
import android.service.credentials.CredentialProviderService as SystemService
import androidx.credentials.GetPasswordOption
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPasswordOption
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.PendingIntentHandler
import androidx.credentials.provider.PublicKeyCredentialEntry
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

@SdkSuppress(minSdkVersion = 34)
class CredentialQueryAndroidTest {
    private fun framework(response: BeginGetCredentialResponse): SystemResponse {
        val result = Intent()
        PendingIntentHandler.setBeginGetCredentialResponse(result, response)
        return requireNotNull(result.getParcelableExtra(
            SystemService.EXTRA_BEGIN_GET_CREDENTIAL_RESPONSE, SystemResponse::class.java,
        ))
    }

    @Test fun frameworkDistinguishesAuthenticationEmptyAndSelectedOptionResponses() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pending = PendingIntent.getActivity(
            context, 8103, Intent(context, BitwardenCredentialSelectionActivity::class.java)
                .setAction("com.kingzcheung.xime.TEST_QUERY"), PendingIntent.FLAG_MUTABLE,
        )
        try {
            val auth = framework(BeginGetCredentialResponse.Builder()
                .addAuthenticationAction(AuthenticationAction("验证来源", pending)).build())
            assertTrue(auth.credentialEntries.isEmpty())
            assertEquals(1, auth.authenticationActions.size)
            val empty = framework(BeginGetCredentialResponse())
            assertTrue(empty.credentialEntries.isEmpty())
            assertTrue(empty.authenticationActions.isEmpty())

            val first = GetPublicKeyCredentialOption("""{"rpId":"a.example.org","challenge":"AQ"}""")
            val second = GetPublicKeyCredentialOption("""{"rpId":"b.example.org","challenge":"Ag"}""")
            val password = GetPasswordOption()
            val request = SystemRequest.Builder()
                .addBeginGetCredentialOption(SystemOption("one", first.type, first.candidateQueryData))
                .addBeginGetCredentialOption(SystemOption("pwd", password.type, password.candidateQueryData))
                .addBeginGetCredentialOption(SystemOption("two", second.type, second.candidateQueryData))
                .build()
            val intent = Intent().putExtra(SystemService.EXTRA_BEGIN_GET_CREDENTIAL_REQUEST, request)
            val begin = requireNotNull(PendingIntentHandler.retrieveBeginGetCredentialRequest(intent))
            assertNull(begin.callingAppInfo)
            assertTrue(begin.beginGetCredentialOptions.any { it is BeginGetPasswordOption })
            val source = VerifiedCaller("browser.app", "https://b.example.org", "b.example.org")
            val query = CredentialQuery("two", source, requestJson = second.requestJson, window = queryWindow(2, 3))
            val selected = query.selected(begin.beginGetCredentialOptions) { it.id } as BeginGetPublicKeyCredentialOption
            assertTrue(query.acceptsPasskey(source, selected.requestJson, selected.clientDataHash))
            assertFalse(query.acceptsPasskey(null, selected.requestJson, selected.clientDataHash))
            val entry = PublicKeyCredentialEntry.Builder(context, "通行密钥 1", pending, selected)
                .setAutoSelectAllowed(false).build()
            val response = framework(BeginGetCredentialResponse.Builder().addCredentialEntry(entry).build())
            assertTrue(response.authenticationActions.isEmpty())
            assertEquals("two", response.credentialEntries.single().beginGetCredentialOptionId)
        } finally {
            pending.cancel()
        }
    }
}
