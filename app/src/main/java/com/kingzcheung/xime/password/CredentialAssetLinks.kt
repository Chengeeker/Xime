package com.kingzcheung.xime.password

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal object CredentialAssetLinks {
    // Require the explicit credential-sharing grant.
    private const val RELATION = "delegate_permission/common.get_login_creds"
    private const val MAX_BYTES = 512L * 1024

    @OptIn(ExperimentalSerializationApi::class)
    private val parser = Json { maxNestingDepth = 16 }

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .followSslRedirects(false)
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    Dns.SYSTEM.lookup(hostname).filter(::publicAddress).ifEmpty { throw UnknownHostException() }
            })
            .build()
    }

    // RP 由外部应用提供，仅访问其 HTTPS 站点，不能将验证请求转到设备或内网。
    internal fun publicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        if (bytes.size == 16) return first in 0x20..0x3F
        return first in 1..223 && !(first == 100 && second in 64..127) &&
            !(first == 198 && second in 18..19) && !(first == 192 && second == 0 && bytes[2].toInt() == 0)
    }

    suspend fun verified(rpId: String, packageName: String, fingerprints: Set<String>): Boolean =
        withTimeoutOrNull(6500) {
            val request = Request.Builder().url("https://$rpId/.well-known/assetlinks.json")
                .header("Accept", "application/json").build()
            suspendCancellableCoroutine<Boolean> { continuation ->
                val call = client.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = continuation.resume(false)

                    override fun onResponse(call: Call, response: Response) {
                        val allowed = try {
                            response.use { permits(it, packageName, fingerprints) }
                        } catch (_: Exception) {
                            false
                        }
                        continuation.resume(allowed)
                    }
                })
            }
        } ?: false

    internal fun permits(response: Response, packageName: String, fingerprints: Set<String>): Boolean {
        if (response.code != 200) return false
        val body = response.body
        val media = body.contentType() ?: return false
        if (media.type != "application" || media.subtype != "json") return false
        if (body.contentLength() > MAX_BYTES || body.source().request(MAX_BYTES + 1)) return false
        return matches(body.source().readUtf8(), packageName, fingerprints)
    }

    internal fun matches(document: String, packageName: String, fingerprints: Set<String>): Boolean {
        val statements = try {
            parser.parseToJsonElement(document) as? JsonArray
        } catch (_: IllegalArgumentException) {
            null
        } ?: return false
        val required = JsonPrimitive(RELATION)
        return statements.any { element ->
            val statement = element as? JsonObject ?: return@any false
            val relations = statement["relation"] as? JsonArray ?: return@any false
            if (required !in relations) return@any false
            val target = statement["target"] as? JsonObject ?: return@any false
            if (target["namespace"] != JsonPrimitive("android_app") ||
                target["package_name"] != JsonPrimitive(packageName)) return@any false
            val hashes = target["sha256_cert_fingerprints"] as? JsonArray ?: return@any false
            hashes.any { hash -> hash is JsonPrimitive && hash.isString && hash.content.uppercase() in fingerprints }
        }
    }
}
