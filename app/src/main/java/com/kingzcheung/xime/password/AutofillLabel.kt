package com.kingzcheung.xime.password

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
