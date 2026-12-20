package com.kingzcheung.xime.password

import okhttp3.FormBody
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URI
import java.util.Base64
import java.util.Locale

enum class BitwardenVerification(val label: String) {
    Authenticator("验证器验证码"),
    Email("邮箱二步验证码"),
    NewDevice("新设备邮箱验证码"),
}

internal object BitwardenLogin {
    const val MOBILE = "mobile"
    const val LEGACY = "desktop"
    private const val API_VERSION = "2026.10.13"

    data class Endpoints(val identity: String, val api: String, val server: String)

    fun endpoints(raw: String): Endpoints {
        val uri = URI(raw.trim().trimEnd('/'))
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.query == null && uri.fragment == null)
        val host = uri.host.lowercase(Locale.ROOT)
        for (domain in listOf("bitwarden.com", "bitwarden.eu")) {
            if (host == domain || host.endsWith(".$domain")) {
                return Endpoints("https://identity.$domain", "https://api.$domain", "https://vault.$domain")
            }
        }
        val origin = "https://${uri.rawAuthority}"
        val path = uri.rawPath.trimEnd('/')
        val root = origin + when {
            path.endsWith("/identity") -> path.removeSuffix("/identity")
            path.endsWith("/api") -> path.removeSuffix("/api")
            else -> path
        }
        return Endpoints("$root/identity", "$root/api", root)
    }

    fun headers(builder: Request.Builder, client: String = MOBILE): Request.Builder {
        require(client == MOBILE || client == LEGACY)
        return builder.header("Cache-Control", "no-store")
            .header("User-Agent", "Xime/Android")
            .header("Device-Type", if (client == MOBILE) "0" else "8")
            .header("Bitwarden-Client-Name", client)
            .header("Bitwarden-Client-Version", API_VERSION)
    }

    fun signIn(
        endpoints: Endpoints,
        device: String,
        email: String,
        passwordHash: String,
        code: String,
        method: BitwardenVerification,
    ): Request {
        val form = FormBody.Builder().add("grant_type", "password")
            .add("username", email).add("password", passwordHash)
            .add("scope", "api offline_access").add("client_id", MOBILE)
            .add("deviceIdentifier", device).add("deviceType", "0").add("deviceName", "Xime Android")
        val otp = code.trim()
        if (otp.isNotEmpty()) {
            if (method == BitwardenVerification.NewDevice) {
                form.add("newDeviceOtp", otp)
            } else {
                form.add("twoFactorToken", otp)
                    .add("twoFactorProvider", if (method == BitwardenVerification.Email) "1" else "0")
                    .add("twoFactorRemember", "0")
            }
        }
        return headers(Request.Builder()).url(endpoints.identity + "/connect/token")
            .header("Device-Identifier", device)
            .header("Auth-Email", Base64.getUrlEncoder().withoutPadding().encodeToString(email.toByteArray()))
            .post(form.build()).build()
    }

    fun sendCode(
        endpoints: Endpoints,
        device: String,
        email: String,
        passwordHash: String,
        method: BitwardenVerification,
    ): Request {
        val path = when (method) {
            BitwardenVerification.NewDevice -> "/accounts/resend-new-device-otp"
            BitwardenVerification.Email -> "/two-factor/send-email-login"
            BitwardenVerification.Authenticator -> error("No email for authenticator")
        }
        val body = JSONObject().put("email", email).put("masterPasswordHash", passwordHash)
            .put("deviceIdentifier", device)
        return headers(Request.Builder()).url(endpoints.api + path)
            .header("Device-Identifier", device)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    }

    fun refresh(endpoints: Endpoints, token: String, clientId: String?): Request {
        // 升级前的刷新令牌属于 desktop，换成 mobile 会导致无效授权。
        val client = if (clientId == MOBILE) MOBILE else LEGACY
        val form = FormBody.Builder().add("grant_type", "refresh_token")
            .add("refresh_token", token).add("client_id", client).build()
        return headers(Request.Builder(), client).url(endpoints.identity + "/connect/token").post(form).build()
    }

    fun rejected(status: Int, text: String, attempted: BitwardenVerification?): BitwardenOperation {
        val response = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
        val model = response.optJSONObject("ErrorModel") ?: response.optJSONObject("errorModel")
        val error = (model?.let { it.stringOrEmpty("Message", it.stringOrEmpty("message")) }.orEmpty()
            .ifBlank { response.stringOrEmpty("error_description") }).trim().lowercase(Locale.ROOT)
        val methods = mutableSetOf<Int>()
        val providerMap = response.optJSONObject("TwoFactorProviders2") ?: response.optJSONObject("twoFactorProviders2")
        if (providerMap != null) for (field in providerMap.keys()) field.toIntOrNull()?.let { methods.add(it) }
        val providers = response.optJSONArray("TwoFactorProviders") ?: response.optJSONArray("twoFactorProviders")
        if (providers != null) for (i in 0 until providers.length()) methods.add(providers.optInt(i, -1))
        val available = buildList {
            if (0 in methods) add(BitwardenVerification.Authenticator)
            if (1 in methods) add(BitwardenVerification.Email)
        }
        return when {
            status == 429 -> BitwardenOperation.Failure("登录请求过于频繁，请稍后再试。")
            status >= 500 -> BitwardenOperation.Failure("Bitwarden 服务器暂时不可用（HTTP $status），请稍后再试。")
            error == "new device verification required" || error == "invalid new device otp" ->
                BitwardenOperation.TwoFactorRequired(
                    listOf(BitwardenVerification.NewDevice),
                    if (error == "invalid new device otp") "新设备验证码不正确或已过期，请重试。"
                    else "请查收 Bitwarden 账户邮箱中的新设备验证码。",
                )
            available.isNotEmpty() -> BitwardenOperation.TwoFactorRequired(
                available,
                when {
                    attempted != null -> "验证码未通过，请检查验证方式和最新验证码。"
                    available.first() == BitwardenVerification.Email -> "请先发送邮箱验证码，再输入收到的验证码。"
                    else -> "请输入验证器中的二步验证码。"
                },
            )
            methods.isNotEmpty() -> BitwardenOperation.Failure("账户要求的二步验证方式尚未接入。支持验证器和邮箱验证码。")
            error.contains("encryption key migration") -> BitwardenOperation.Failure("请先在 Bitwarden 网页保险库完成账户密钥迁移。")
            error.contains("captcha") || response.has("HCaptcha_SiteKey") ->
                BitwardenOperation.Failure("服务端要求人机验证，请在 Bitwarden 网页保险库完成验证后重试。")
            attempted != null -> BitwardenOperation.Failure("验证码或登录信息不正确，请重新检查。")
            status == 400 || status == 401 -> BitwardenOperation.Failure("登录失败，请检查邮箱、主密码与账户所在区域。")
            else -> BitwardenOperation.Failure("Bitwarden 登录请求失败（HTTP $status），请检查服务器地址。")
        }
    }

    fun sameAccount(existingEmail: String, existingServer: String, email: String, target: Endpoints): Boolean =
        existingEmail.equals(email, ignoreCase = true) && endpoints(existingServer) == target

    fun matchesProfile(syncJson: String, previousId: String?, email: String, key: String): Boolean {
        val profile = JSONObject(syncJson).optJSONObject("profile") ?: return false
        val id = profile.stringOrEmpty("id")
        if (!VaultWrite.validId(id) || previousId != null && id != previousId) return false
        if (!profile.stringOrEmpty("email").equals(email, ignoreCase = true)) return false
        return key.isNotBlank() && key == profile.stringOrEmpty("key")
    }

    data class Kdf(
        val type: Int,
        val iterations: Int,
        val memory: Int,
        val parallelism: Int,
        val salt: String?,
    )

    fun kdf(response: JSONObject): Kdf {
        val settings = response.optJSONObject("kdfSettings") ?: response.optJSONObject("KdfSettings")
        fun JSONObject.number(field: String, fallback: Int): Int =
            optInt(field, optInt(field.replaceFirstChar { it.uppercaseChar() }, fallback))
        fun value(field: String, legacy: String, fallback: Int = -1): Int =
            settings?.number(field, -1)?.takeIf { it >= 0 } ?: response.number(legacy, fallback)
        val type = value("kdfType", "kdf")
        val iterations = value("iterations", "kdfIterations")
        val memory = value("memory", "kdfMemory", 64)
        val parallelism = value("parallelism", "kdfParallelism", 4)
        val salt = response.stringOrEmpty("salt", response.stringOrEmpty("Salt")).takeIf { it.isNotBlank() }
        require(type in 0..1 && iterations in 1..5_000_000)
        require(type != 1 || iterations <= 100 && memory in 8..1024 && parallelism in 1..16)
        require(salt == null || salt.length <= 256)
        return Kdf(type, iterations, memory, parallelism, salt)
    }
}
