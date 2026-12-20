package com.kingzcheung.xime.password

import android.app.PendingIntent
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class AutofillRetryTest {
    private val account = AutofillAccount("synthetic@example.test", "https://example.org")
    private val target = AutofillTarget(
        VerifiedCaller("test.browser", "https://example.org", "example.org"),
        LoginForm(null, null, null, null),
    )
    private val start = 1_000L

    @Test fun cachedFillCanReopenOnlyAfterTheCurrentConfirmationEnds() {
        val requests = AutofillRequestStore(64)
        val ticket = AutofillTicket(target, account, itemId = "item", issuedAt = start)
        val key = requests.put(ticket)
        assertEquals(0, ticket.launchFlags(30))
        assertEquals(PendingIntent.FLAG_MUTABLE, ticket.launchFlags(31))
        val executor = Executors.newFixedThreadPool(4)
        try {
            val attempts = List(12) { executor.submit<AutofillTicket?> { requests.take(key, start) } }
            assertEquals(1, attempts.count { it.get() === ticket })
        } finally {
            executor.shutdownNow()
        }
        assertNull(requests.take(key, start + 1))
        requests.release(ticket)
        val second = requireNotNull(requests.take(key, start + 2))
        assertSame(ticket, second)
        assertSame(account, second.account)
        assertSame(target, second.target)
        assertEquals("item", second.itemId)
        assertNull(second.values)
        requests.release(second)
        assertSame(ticket, requests.take(key, start + AutofillTicket.TTL - 1))
        requests.release(ticket)
        assertNull(requests.take(key, start + AutofillTicket.TTL))
    }

    @Test fun saveRequestsStayImmutableAndConsumedEvenAfterRelease() {
        val requests = AutofillRequestStore(64)
        val save = AutofillTicket(target, account, values = FormValues("test", "synthetic"), issuedAt = start)
        val key = requests.put(save)
        for (sdk in listOf(28, 31, 35)) {
            assertEquals(PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE, save.launchFlags(sdk))
        }
        assertSame(save, requests.take(key, start))
        requests.release(save)
        assertNull(requests.take(key, start + 1))
    }

    @Test fun expiredOrEvictedRequestsCannotBeRestoredByFinishingAnActivity() {
        val requests = AutofillRequestStore(1)
        val first = AutofillTicket(target, account, issuedAt = start)
        val second = AutofillTicket(target, account, issuedAt = start)
        val key1 = requests.put(first)
        assertSame(first, requests.take(key1, start))
        val key2 = requests.put(second)
        assertSame(second, requests.take(key2, start))
        requests.release(first)
        assertNull(requests.take(key1, start + 1))
        assertNull(requests.take(key2, start + 1))
        requests.expire(key2)
        requests.release(second)
        assertNull(requests.take(key2, start + 1))
    }
}
