package com.kingzcheung.xime.password

import android.os.Build
import android.os.Parcel
import android.os.SystemClock
import android.service.autofill.SaveInfo
import android.view.autofill.AutofillId
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BitwardenAutofillAndroidTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext

    private fun fields(): LoginForm<AutofillId> {
        lateinit var fields: LoginForm<AutofillId>
        instrumentation.runOnMainSync {
            fields = LoginForm(EditText(app).autofillId, EditText(app).autofillId, null, null)
        }
        assertNotEquals(fields.username, fields.password)
        return fields
    }

    @Test fun generatedSaveInfoCanCrossTheAndroidParcelBoundary() {
        val ids = fields()
        val source = "https://example.org"
        val cases = listOf(ids, ids.copy(username = null), LoginForm(null, null, ids.username, ids.password))
        for (form in cases) {
            val info = requireNotNull(loginSaveInfo(form, null, source))
            val parcel = Parcel.obtain()
            try {
                info.writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                assertNotNull(SaveInfo.CREATOR.createFromParcel(parcel))
            } finally {
                parcel.recycle()
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            assertNotNull(loginSaveInfo(ids.copy(password = null), null, source))
            assertNotNull(loginSaveInfo(ids.copy(username = null), ids.username, source))
        }
    }

    @Test fun intentContainsOnlyOpaqueSingleUseReference() {
        val fields = fields()
        val appId = requireNotNull(CredentialTrust.autofill(app, app.packageName, null, null))
        val target = AutofillTarget(appId, fields)
        val account = AutofillAccount("synthetic@example.test", "https://example.org")
        val ticket = AutofillTicket(target, account, values = FormValues("synthetic", "test-value"))
        val token = AutofillTickets.issue(ticket)
        val launch = app.autofillIntent(token)
        assertEquals(BitwardenAutofillActivity::class.java.name, launch.component?.className)
        @Suppress("DEPRECATION")
        val activity = app.packageManager.getActivityInfo(requireNotNull(launch.component), 0)
        assertFalse(activity.exported)
        assertNull(launch.extras)
        assertNull(launch.clipData)
        assertEquals(token, launch.data?.schemeSpecificPart)
        assertFalse(launch.toUri(0).contains("test-value"))
        assertSame(ticket, AutofillTickets.take(token))
        assertNull(AutofillTickets.take(token))
        val record = AutofillForm(target, account, null)
        val key = AutofillTickets.track(record)
        assertSame(record, AutofillTickets.redeem(key))
        assertNull(AutofillTickets.redeem(key))
    }

    @Test fun expiredReferencesAreDroppedEvenWhenTheMainLooperHasNotRunCleanup() {
        val source = requireNotNull(CredentialTrust.autofill(app, app.packageName, null, null))
        val target = AutofillTarget(source, fields())
        val account = AutofillAccount("synthetic@example.test", "https://example.org")
        val expired = SystemClock.elapsedRealtime() - AutofillTicket.TTL
        val ticket = AutofillTicket(target, account, issuedAt = expired)
        val token = AutofillTickets.issue(ticket)
        assertNull(AutofillTickets.take(token))
        val form = AutofillForm(target, account, null, started = expired - 15 * 60_000L)
        assertNull(AutofillTickets.redeem(AutofillTickets.track(form)))
    }

    @Test fun formAndSourceMustMatchExactlyBeforeFilling() {
        val ids = fields()
        val source = requireNotNull(CredentialTrust.autofill(app, app.packageName, null, null))
        val target = AutofillTarget(source, ids)
        val item = BitwardenLoginItem("test-id", "Test", "demo", "demo", listOf(source.uri))
        assertTrue(target.matches(AutofillTarget(source, ids)))
        assertTrue(target.accepts(item))
        assertTrue(target.recheck(app))
        assertFalse(target.matches(AutofillTarget(source, ids.copy(password = null))))
        assertFalse(target.matches(AutofillTarget(source.copy(origin = "changed"), ids)))
        assertFalse(target.accepts(item.copy(uris = listOf("https://${source.packageName}"))))
        assertFalse(target.accepts(item.copy(password = "")))
        assertFalse(AutofillTarget(source, ids.copy(password = null)).accepts(item.copy(username = "")))
    }
}
