package com.kingzcheung.xime.password

import android.text.InputType

internal enum class LoginRole { Username, Current, New, Confirm, Plain }

// 只读字段的语义和类型，绝不通过已输入内容猜测字段。
internal object LoginRoles {
    private val ignored = listOf(
        "onetime", "smsotp", "otpcode", "verificationcode", "verifycode", "otppassword", "passcodeotp", "smscode", "2facode", "otpauth", "securitycode", "authcode", "creditcard",
        "cardnumber", "cardcode", "cardsecurity", "captcha", "cvv", "cvc", "2fa", "mfa", "验证码",
        "安全码", "支付密码", "交易密码", "动态密码", "一次性", "口令码", "确认码", "校验码",
    )
    private val notLogin = setOf("pin", "pinentry", "pininput", "pincode", "otp", "code", "off", "ccnumber", "cccsc")
    private val confirm = listOf("confirm", "retype", "repeat", "again", "verify", "确认", "再次", "重复")
    private val secret = listOf("password", "passwd", "passcode", "pwd", "密码")
    private val usernames = setOf("username", "newusername", "email", "emailaddress", "login", "loginid", "user", "account")
    private val userLabels = listOf("username", "loginname", "email", "accountname", "用户", "账号", "帐号", "邮箱", "手机号")

    fun classify(hints: List<String>, labels: List<String>, inputType: Int, htmlType: String?): LoginRole? {
        val values = (hints + labels).map { it.take(160).lowercase().filter(Char::isLetterOrDigit) }
        if (values.any { value -> value in notLogin || ignored.any(value::contains) || value.startsWith("otp") ||
                value.endsWith("otp") }) return null
        val type = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val masked = type == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        // Compose virtual fields may expose a platform autofill hint without an inputType.
        val virtualPassword = inputType == 0 && htmlType == null && hints.any {
            it.equals("password", true) || it.equals("newPassword", true)
        }
        if (type == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return null
        if (masked || htmlType == "password" || virtualPassword) {
            if (type == InputType.TYPE_CLASS_NUMBER) return null
            return when {
                values.any { value -> confirm.any(value::contains) } -> LoginRole.Confirm
                values.any { "new" in it || "新密码" in it || "设置密码" in it || "createpassword" in it } -> LoginRole.New
                else -> LoginRole.Current
            }
        }
        if (values.any { value -> secret.any(value::contains) }) return null
        if (values.any { value -> value in usernames || userLabels.any(value::contains) } ||
            htmlType == "email" || (type == InputType.TYPE_CLASS_TEXT &&
                (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))) return LoginRole.Username
        return if (type == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_NORMAL &&
            hints.isEmpty() && labels.isEmpty() && htmlType == null) LoginRole.Plain else null
    }
}

internal data class LoginForm<T : Any>(
    val username: T?,
    val password: T?,
    val newPassword: T?,
    val confirm: T?,
) {
    val savePassword get() = newPassword ?: password
    val fillIds get() = if (newPassword != null && password == null) emptyList() else listOfNotNull(username, password)

    fun save(read: (T) -> String?, priorUsername: String? = null): FormValues? {
        val value = savePassword?.let(read) ?: return null
        if (value.length !in 1..10_000 || (confirm != null && read(confirm) != value)) return null
        val name = if (username == null) priorUsername.orEmpty() else read(username).orEmpty()
        if (name.length > 10_000) return null
        return FormValues(name, value)
    }

    companion object {
        fun <T : Any> parse(fields: List<Pair<T, LoginRole>>): LoginForm<T>? {
            if (fields.isEmpty() || fields.map { it.first }.distinct().size != fields.size) return null
            fun matching(role: LoginRole) = fields.filter { it.second == role }.map { it.first }
            val users = matching(LoginRole.Username)
            val current = matching(LoginRole.Current)
            val fresh = matching(LoginRole.New)
            val repeat = matching(LoginRole.Confirm)
            if (users.size > 1 || current.size > 1 || fresh.size > 2 || repeat.size > 1) return null
            if (fresh.size == 2 && repeat.isNotEmpty()) return null
            val username = users.singleOrNull() ?: matching(LoginRole.Plain).singleOrNull()?.takeIf { field ->
                current.isNotEmpty() && fields.indexOfFirst { it.first == field } < fields.indexOfFirst { it.second == LoginRole.Current }
            }
            // 有确认栏但没有明确的新密码时，首个密码框视为待创建的密码。
            val registration = repeat.isNotEmpty() && fresh.isEmpty()
            val old = current.singleOrNull().takeUnless { registration }
            val new = if (registration) current.singleOrNull() else fresh.firstOrNull()
            if (username == null && old == null && new == null || registration && new == null) return null
            return LoginForm(username, old, new, repeat.singleOrNull() ?: fresh.getOrNull(1))
        }
    }
}

internal class FormValues(val username: String, val password: String) {
    fun alreadySaved(source: VerifiedCaller, items: List<BitwardenLoginItem>): Boolean =
        items.any { it.username == username && it.password == password && source.matches(it.uris) }
}
