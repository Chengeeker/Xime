package com.kingzcheung.xime.password

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import androidx.credentials.provider.CallingAppInfo
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class VerifiedCaller(
    val packageName: String,
    val origin: String,
    val webHost: String?,
) {
    val uri: String get() = if (webHost == null) "androidapp://$packageName" else origin

    override fun toString() = "VerifiedCaller(web=${webHost != null})"

    fun matches(uris: List<String>): Boolean = uris.any { saved ->
        if (webHost == null) saved == uri || saved == "$uri/"
        else CredentialOrigins.savedOrigin(saved) == origin
    }
}

internal object CredentialTrust {
    fun password(caller: CallingAppInfo?): VerifiedCaller? {
        caller ?: return null
        val name = caller.packageName
        val certificate = digest(caller.signingInfo) ?: return null
        if (!caller.isOriginPopulated()) return CredentialOrigins.android(name, certificate)
        if (!CredentialBrowsers.matches(name, fingerprint(certificate))) return null
        val origin = try {
            caller.getOrigin(CredentialBrowsers.allowlistFor(name, history(caller.signingInfo, certificate)))
        } catch (_: Exception) {
            null
        } ?: return null
        return CredentialOrigins.web(name, origin)
    }

    suspend fun passkey(
        caller: CallingAppInfo?,
        rpId: String,
        clientDataHash: ByteArray?,
    ): VerifiedCaller? = withContext(Dispatchers.IO) {
        val identity = password(caller) ?: return@withContext null
        if (!CredentialOrigins.accepts(identity, rpId, clientDataHash)) return@withContext null
        if (identity.webHost == null) {
            val signing = caller?.signingInfo ?: return@withContext null
            val cert = digest(signing) ?: return@withContext null
            if (!CredentialAssetLinks.verified(rpId, identity.packageName, history(signing, cert))) return@withContext null
        }
        identity
    }

    fun trustedBrowser(context: Context, packageName: String): Boolean {
        if (!CredentialBrowsers.recognizes(packageName)) return false
        val certificate = installedDigest(context, packageName) ?: return false
        return CredentialBrowsers.matches(packageName, fingerprint(certificate))
    }

    fun autofill(
        context: Context,
        packageName: String,
        webDomain: String?,
        webScheme: String?,
    ): VerifiedCaller? {
        if (webDomain.isNullOrEmpty() && webScheme.isNullOrEmpty()) {
            if (CredentialBrowsers.recognizes(packageName)) return null
            return CredentialOrigins.android(packageName, installedDigest(context, packageName) ?: return null)
        }
        if (webDomain.isNullOrEmpty() || !webScheme.equals("https", true)) return null
        if (!trustedBrowser(context, packageName)) return null
        return CredentialOrigins.web(packageName, "https://$webDomain")
    }

    @Suppress("DEPRECATION")
    private fun installedDigest(context: Context, packageName: String): ByteArray? = try {
        digest(context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun history(signing: SigningInfo?, current: ByteArray): Set<String> = buildSet {
        add(fingerprint(current))
        signing?.signingCertificateHistory?.forEach {
            add(fingerprint(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())))
        }
    }

    private fun digest(signing: SigningInfo?): ByteArray? {
        if (signing == null || signing.hasMultipleSigners()) return null
        val bytes = signing.apkContentsSigners?.singleOrNull()?.toByteArray() ?: return null
        if (bytes.isEmpty()) return null
        return MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    private fun fingerprint(digest: ByteArray) = digest.joinToString(":") { it.toHexString(HexFormat.UpperCase) }
}

internal object CredentialOrigins {
    // The credential that opens the vault must remain available when the vault is locked.
    fun isVaultRegistration(rpId: String, webHost: String?, serverUrl: String): Boolean {
        val server = serverUrl.toHttpUrlOrNull()?.host?.trimEnd('.') ?: return true
        return listOfNotNull(rpId, webHost).any { host ->
            val normalized = host.trimEnd('.').lowercase(java.util.Locale.ROOT)
            normalized == server || normalized == "bitwarden.com" || normalized.endsWith(".bitwarden.com") ||
                normalized == "bitwarden.eu" || normalized.endsWith(".bitwarden.eu")
        }
    }

    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")

    fun android(packageName: String, digest: ByteArray): VerifiedCaller? {
        if (digest.size != 32 || packageName.length > 255 || !packagePattern.matches(packageName)) return null
        val certificate = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return VerifiedCaller(packageName, "android:apk-key-hash:$certificate", null)
    }

    fun web(packageName: String, origin: String): VerifiedCaller? {
        val parsed = parse(origin, originOnly = true) ?: return null
        return VerifiedCaller(packageName, parsed.first, parsed.second)
    }

    fun savedOrigin(saved: String): String? {
        val value = if ("://" in saved) saved else "https://$saved"
        return parse(value, originOnly = false)?.first
    }

    private fun parse(value: String, originOnly: Boolean): Pair<String, String>? {
        if (value.length !in 9..8192 || !value.startsWith("https://", ignoreCase = true) || value[8] == '/') return null
        val parsed = try {
            URI(value)
        } catch (_: java.net.URISyntaxException) {
            return null
        }
        if (parsed.rawUserInfo != null || parsed.rawAuthority?.endsWith(':') != false) return null
        if (originOnly && ((parsed.rawPath != "" && parsed.rawPath != "/") ||
            parsed.rawQuery != null || parsed.rawFragment != null)) return null
        val host = parsed.host?.lowercase() ?: return null
        if (!isDomain(host)) return null
        val port = when (parsed.port) {
            -1, 443 -> ""
            in 1..65535 -> ":${parsed.port}"
            else -> return null
        }
        return "https://$host$port" to host
    }

    private fun isDomain(value: String): Boolean =
        value.length <= 253 && '.' in value && value.substringAfterLast('.').any { it in 'a'..'z' } &&
            value.split('.').all(label::matches)

    fun accepts(caller: VerifiedCaller, rpId: String, clientDataHash: ByteArray?): Boolean {
        val host = caller.webHost
        if (clientDataHash != null && (host == null || clientDataHash.size != 32)) return false
        // A verified browser supplies WebAuthn client data and checks Related Origin Requests.
        if (host != null && host != rpId && !host.endsWith(".$rpId") &&
            (clientDataHash == null || !CredentialBrowsers.recognizes(caller.packageName))) return false
        if (!isDomain(rpId)) return false
        // OkHttp 自带 ICANN 和私有后缀，不能把共用托管域当作一个站点。
        return try {
            val url = "https://$rpId/".toHttpUrlOrNull() ?: return false
            url.host == rpId && url.topPrivateDomain() != null
        } catch (_: IllegalStateException) {
            false
        }
    }
}
