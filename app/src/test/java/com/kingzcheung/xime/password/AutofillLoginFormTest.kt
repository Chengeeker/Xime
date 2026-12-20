package com.kingzcheung.xime.password

import android.text.InputType
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class AutofillLoginFormTest {
    @Test fun aLabelAloneCannotTurnNotesIntoAPasswordField() {
        assertNull(LoginRoles.classify(emptyList(), listOf("passwordHint"), InputType.TYPE_CLASS_TEXT, null))
        assertNull(LoginRoles.classify(emptyList(), listOf("确认密码"), 0, "text"))
        assertNull(LoginRoles.classify(listOf("password"), emptyList(), InputType.TYPE_CLASS_TEXT, null))
        assertEquals(LoginRole.Current, LoginRoles.classify(listOf("password"), emptyList(), 0, null))
        assertEquals(LoginRole.New, LoginRoles.classify(listOf("newPassword"), emptyList(), 0, null))
    }

    private val passwordType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    @Test fun classifiesHtmlAndroidAndChineseHintsWithoutReadingCredentials() {
        assertEquals(LoginRole.Username, LoginRoles.classify(listOf("username"), emptyList(), 0, null))
        assertEquals(LoginRole.Username, LoginRoles.classify(listOf("newUsername"), emptyList(), 0, null))
        assertEquals(LoginRole.Username, LoginRoles.classify(emptyList(), listOf("请输入邮箱"), 0, null))
        assertEquals(LoginRole.Current, LoginRoles.classify(listOf("current-password"), emptyList(), 0, "password"))
        assertEquals(LoginRole.Current, LoginRoles.classify(emptyList(), emptyList(), passwordType, null))
        assertEquals(LoginRole.New, LoginRoles.classify(listOf("new-password"), emptyList(), 0, "password"))
        assertEquals(LoginRole.New, LoginRoles.classify(emptyList(), listOf("请输入新密码"), passwordType, null))
        assertEquals(LoginRole.Confirm, LoginRoles.classify(listOf("newPassword"), listOf("confirm"), passwordType, null))
        assertEquals(LoginRole.Confirm, LoginRoles.classify(emptyList(), listOf("再次确认密码"), passwordType, null))
    }

    @Test fun doesNotOfferToStorePaymentAndOneTimeCodes() {
        for (hint in listOf("creditCardSecurityCode", "creditCardNumber", "one-time-code", "smsOTPCode", "cvv", "验证码", "支付密码", "off")) {
            assertNull(hint, LoginRoles.classify(listOf(hint), emptyList(), passwordType, "password"))
        }
        assertNull(LoginRoles.classify(listOf("password"), emptyList(),
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, null))
    }

    @Test fun loginFillsUsernameAndPasswordButNeverSavesAFieldThatWasNotSubmitted() {
        val form = requireNotNull(LoginForm.parse(listOf("id" to LoginRole.Username, "secret" to LoginRole.Current)))
        assertEquals(listOf("id", "secret"), form.fillIds)
        assertNull(form.save(mapOf("id" to "test")::get))
        val values = form.save(mapOf("id" to "test", "secret" to "  demo  ")::get)
        assertEquals("  demo  ", values?.password)
        assertEquals("test", values?.username)
        assertFalse(values.toString().contains("demo"))
    }

    @Test fun passwordChangeFillsOnlyCurrentButSavesOnlyTheConfirmedNewValue() {
        val form = requireNotNull(LoginForm.parse(listOf(
            "current" to LoginRole.Current, "updated" to LoginRole.New, "confirmation" to LoginRole.Confirm,
        )))
        assertEquals(listOf("current"), form.fillIds)
        val values = mutableMapOf("current" to "old", "updated" to "new")
        assertNull(form.save(values::get))
        values["confirmation"] = "no"
        assertNull(form.save(values::get))
        values["confirmation"] = "new"
        assertEquals("new", form.save(values::get)?.password)
        values["updated"] = ""
        assertNull(form.save(values::get))
    }

    @Test fun registrationCannotReceiveExistingLoginPasswords() {
        for (roles in listOf(
            listOf(LoginRole.Current, LoginRole.Confirm), listOf(LoginRole.New, LoginRole.New),
            listOf(LoginRole.New, LoginRole.Confirm),
        )) {
            val form = requireNotNull(LoginForm.parse(listOf(0 to LoginRole.Username, 1 to roles[0], 2 to roles[1])))
            assertTrue(form.fillIds.isEmpty())
            assertEquals(1, form.savePassword)
            assertNull(form.save(listOf("User", "one", "two")::get))
            assertEquals("one", form.save(listOf("User", "one", "one")::get)?.password)
        }
    }

    @Test fun distinctPagesCanCarryAUsernameOnlyToAPasswordField() {
        val pageOne = requireNotNull(LoginForm.parse(listOf("id" to LoginRole.Username)))
        val pageTwo = requireNotNull(LoginForm.parse(listOf("secret" to LoginRole.Current)))
        assertEquals(listOf("id"), pageOne.fillIds)
        assertNull(pageOne.save({ "user" }))
        assertEquals(listOf("secret"), pageTwo.fillIds)
        assertEquals("user", pageTwo.save({ "demo" }, "user")?.username)
        assertNull(pageTwo.save({ "x".repeat(10_001) }))
    }

    @Test fun ambiguousOrDuplicatedFieldsAreRejected() {
        assertNull(LoginForm.parse(listOf("first" to LoginRole.Username, "second" to LoginRole.Username)))
        assertNull(LoginForm.parse(listOf("a" to LoginRole.Current, "b" to LoginRole.Current)))
        assertNull(LoginForm.parse(listOf("x" to LoginRole.Username, "x" to LoginRole.Current)))
        assertNull(LoginForm.parse(listOf("only" to LoginRole.Confirm)))
        assertNull(LoginForm.parse(listOf("name" to LoginRole.Plain)))
    }

    @Test fun suggestionsMaskAccountsAndNeverEchoPasswordsOrControlCharacters() {
        val item = BitwardenLoginItem("id", "Lab\u202e\nSite", "exam\nple@test.invalid", "test-pass", emptyList())
        val label = AutofillLabel(item)
        assertEquals("LabSite", label.title)
        assertEquals("example@test.invalid", label.username)
        assertFalse(label.suggestion(0).contains(label.username))
        assertFalse(label.suggestion(0).contains(label.title))
        val hidden = AutofillLabel(item.copy(title = "test-pass", username = "test-\u202epass"))
        assertTrue(hidden.username.isEmpty())
        assertFalse(hidden.title.contains(item.password))
        assertFalse(hidden.suggestion(0).contains(item.password))
        assertNotEquals(hidden.suggestion(0), hidden.suggestion(1))
    }

    @Test fun submittedRequestSurvivesReentryAndOnlyAKnownFailureOfThatSessionCanReopenIt() {
        val submission = AutofillSubmission()
        assertFalse(submission.consumed)
        assertTrue(submission.start(7L))
        assertTrue(submission.consumed)
        assertFalse(submission.start(7L))
        assertFalse(submission.start(8L))
        submission.knownFailure(8L)
        assertTrue(submission.consumed)
        submission.knownFailure(7L)
        assertFalse(submission.consumed)
        assertTrue(submission.start(9L))
        submission.knownFailure(7L)
        assertTrue(submission.consumed)
        assertFalse(submission.start(9L))
    }

    @Test fun ticketExpiryIsAbsoluteAcrossUnlockAndRotation() {
        val start = 42L
        assertFalse(AutofillTicket.fresh(start, start - 1))
        assertTrue(AutofillTicket.fresh(start, start))
        assertTrue(AutofillTicket.fresh(start, start + AutofillTicket.TTL - 1))
        assertFalse(AutofillTicket.fresh(start, start + AutofillTicket.TTL))
        assertFalse(AutofillTicket.fresh(start, Long.MAX_VALUE))
    }

    @Test fun duplicateSaveRequiresSameSourceUsernameAndPassword() {
        val source = requireNotNull(CredentialOrigins.web("test.browser", "https://login.example.org"))
        val item = BitwardenLoginItem("id", "Lab", "alice", "first", listOf(source.uri))
        val values = FormValues("alice", "first")
        assertTrue(values.alreadySaved(source, listOf(item)))
        assertFalse(values.alreadySaved(source, listOf(item.copy(uris = listOf("https://example.org")))))
        assertFalse(values.alreadySaved(source, listOf(item.copy(uris = listOf("https://login.example.org:8443")))))
        assertFalse(values.alreadySaved(source, listOf(item.copy(username = "bob"))))
        assertFalse(FormValues("alice", "second").alreadySaved(source, listOf(item)))
        assertFalse(FormValues("", "first").alreadySaved(source, listOf(item)))
        assertFalse(values.alreadySaved(source, emptyList()))
    }

    @Test fun ticketsAreRandomBoundedAndConsumedExactlyOnce() {
        val store = SingleUseStore<FormValues>(2)
        val secret = FormValues("vault-test", "demo-only")
        val first = store.put(secret)
        val second = store.put(secret)
        val third = store.put(secret)
        assertNotEquals(second, third)
        assertFalse(second.contains("demo-only"))
        assertNull(store.take(first))
        val executor = Executors.newFixedThreadPool(4)
        try {
            val attempts = List(12) { executor.submit<FormValues?> { store.take(second) } }
            assertEquals(1, attempts.count { it.get() === secret })
        } finally {
            executor.shutdownNow()
        }
        assertSame(secret, store.take(third))
        assertNull(store.take(third))
    }
}
