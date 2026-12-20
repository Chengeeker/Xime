package com.kingzcheung.xime.password

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FillChoiceTest {
    private fun login() = BitwardenLoginItem(
        id = "item", title = "Example", username = "sample", password = "placeholder",
        uris = listOf("https://example.test"),
    )

    @Test fun acceptsTheSameImmutableLoginAcrossListSnapshots() {
        val originals = listOf(login())
        val choice = FillChoice(originals.first())
        assertTrue(choice.matches(originals.toList().single()))
    }

    @Test fun rejectsReplacementAccountOrPasswordUnderTheSameId() {
        val original = login()
        val choice = FillChoice(original)
        assertFalse(choice.matches(original.copy(username = "different")))
        assertFalse(choice.matches(original.copy(password = "replacement")))
    }

    @Test fun rejectsChangesHiddenByTheDisplayLabel() {
        val prefix = "x".repeat(160)
        val original = login().copy(username = prefix + "1")
        val replacement = original.copy(username = prefix + "2")
        val choice = FillChoice(original)
        assertTrue(choice.label.username == AutofillLabel(replacement).username)
        assertFalse(choice.matches(replacement))
    }

    @Test fun identicalReloadRequiresFreshConfirmation() {
        val original = login()
        val reloaded = original.copy()
        assertFalse(FillChoice(original).matches(reloaded))
        assertTrue(FillChoice(reloaded).matches(reloaded))
    }
}
