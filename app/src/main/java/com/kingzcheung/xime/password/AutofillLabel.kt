package com.kingzcheung.xime.password

import java.lang.ref.WeakReference

internal class FillChoice(item: BitwardenLoginItem) {
    val id = item.id
    val label = AutofillLabel(item)

    // A sync replaces the immutable login objects even when the session ID stays the same.
    private val displayed = WeakReference(item)

    fun matches(item: BitwardenLoginItem): Boolean = displayed.get() === item
}

internal class AutofillLabel(item: BitwardenLoginItem) {
    private fun safe(value: String, password: String): String {
        if (password.isNotEmpty() && password in value) return ""
        return value.take(160).filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
            .takeUnless { password.isNotEmpty() && password in it }.orEmpty()
    }

    val title = safe(item.title, item.password).ifBlank { "已保存的登录" }
    val username = safe(item.username, item.password)

    fun suggestion(index: Int): String {
        val number = "登录 ${index + 1}"
        val account = PasswordSavePolicy.masked(username) ?: return number
        return "$number · $account"
    }
}
