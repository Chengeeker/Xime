package com.kingzcheung.xime.password

// Only an explicit unlock can supply this proof. Sibling results share a single use.
internal class QueryVerification(
    private val query: CredentialQuery, private val sessionId: Long, private val verifiedAt: Long,
) {
    private var consumed = false

    @Synchronized
    fun take(caller: VerifiedCaller, json: String, hash: ByteArray?, session: Long, now: Long): Long? {
        if (consumed || sessionId != session || now - verifiedAt !in 0..30_000L ||
            !query.acceptsPasskey(caller, json, hash)
        ) return null
        consumed = true
        return verifiedAt
    }
}

internal enum class QueryRoute { Direct, Authenticate, DeferredCaller }

internal fun credentialQueryRoute(source: VerifiedCaller?, unlocked: Boolean, passkey: Boolean): QueryRoute =
    when {
        source == null -> QueryRoute.DeferredCaller
        !unlocked || (passkey && source.webHost == null) -> QueryRoute.Authenticate
        else -> QueryRoute.Direct
    }

// Android 会合并多个认证入口的结果，预先划分行号和容量以免不同入口折叠或超额。
internal fun queryWindow(position: Int, size: Int): IntRange {
    require(size in 1..12 && position in 0 until size)
    return (32 * position / size) until (32 * (position + 1) / size)
}

// 认证入口只绑定一个系统查询项，不在 Intent 中传入账号、凭据或授权状态。
internal class CredentialQuery(
    private val optionId: String,
    private val source: VerifiedCaller,
    passwordUsers: Set<String>? = null,
    private val requestJson: String? = null,
    clientHash: ByteArray? = null,
    val window: IntRange,
) {
    private val passwordUsers = passwordUsers?.toSet()
    private val hash = clientHash?.copyOf()
    init {
        require(optionId.isNotBlank() && !window.isEmpty() && window.first >= 0 && window.last < 32)
        require((passwordUsers != null) xor (requestJson != null))
        require(passwordUsers == null || clientHash == null)
    }

    fun <T> selected(options: List<T>, id: (T) -> String): T? =
        options.singleOrNull { id(it) == optionId }

    fun acceptsPassword(caller: VerifiedCaller?, users: Set<String>) =
        caller == source && passwordUsers == users

    fun acceptsPasskey(caller: VerifiedCaller?, json: String, clientHash: ByteArray?) =
        caller == source && requestJson == json && hash.contentEquals(clientHash)
}
