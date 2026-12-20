package com.kingzcheung.xime.password

import org.json.JSONArray
import org.json.JSONObject

// 仅列稳定版公开签名，取自 https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json
internal object CredentialBrowsers {
    private val certificates = mapOf(
        "app.vanadium.browser" to setOf("C6:AD:B8:B8:3C:6D:4C:17:D2:92:AF:DE:56:FD:48:8A:51:D3:16:FF:8F:2C:11:C5:41:02:23:BF:F8:A7:DB:B3"),
        "com.android.browser" to setOf("C9:00:9D:01:EB:F9:F5:D0:30:2B:C7:1B:2F:E9:AA:9A:47:A4:32:BB:A1:73:08:A3:11:1B:75:D7:B2:14:90:25"),
        "com.android.chrome" to setOf("F0:FD:6C:5B:41:0F:25:CB:25:C3:B5:33:46:C8:97:2F:AE:30:F8:EE:74:11:DF:91:04:80:AD:6B:2D:60:DB:83"),
        "com.brave.browser" to setOf("9C:2D:B7:05:13:51:5F:DB:FB:BC:58:5B:3E:DF:3D:71:23:D4:DC:67:C9:4F:FD:30:63:61:C1:D7:9B:BF:18:AC"),
        "com.duckduckgo.mobile.android" to setOf("BB:7B:B3:1C:57:3C:46:A1:DA:7F:C5:C5:28:A6:AC:F4:32:10:84:56:FE:EC:50:81:0C:7F:33:69:4E:B3:D2:D4"),
        "com.heytap.browser" to setOf(
            "B2:9A:A0:BB:DC:9F:D9:DE:F5:5D:C5:6E:A7:D7:45:76:D5:84:6C:BC:F5:E5:AB:D3:05:E2:D9:31:9E:4F:42:AE",
            "AF:F8:A7:49:CF:0E:7D:75:44:65:D0:FB:FA:7B:8D:0C:64:5E:22:5C:10:C6:E2:32:AD:A0:D9:74:88:36:B8:E5",
            "A8:FE:A4:CA:FB:93:32:DA:26:B8:E6:81:08:17:C1:DA:90:A5:03:0E:35:A6:0A:79:E0:6C:90:97:AA:C6:A4:42",
        ),
        "com.microsoft.emmx" to setOf("01:E1:99:97:10:A8:2C:27:49:B4:D5:0C:44:5D:C8:5D:67:0B:61:36:08:9D:0A:76:6A:73:82:7C:82:A1:EA:C9"),
        "com.naver.whale" to setOf("0B:8B:85:23:BB:4A:EF:FA:34:6E:4B:DD:4F:BF:7D:19:34:50:56:9A:A1:4A:AA:D4:AD:FD:94:A3:F7:B2:27:BB"),
        "com.opera.browser" to setOf("5D:6A:FB:F8:7F:65:2A:F0:46:47:AD:A0:DF:63:4C:F2:23:70:90:0B:16:4B:09:D5:0B:D2:3A:A2:CB:52:85:B8"),
        "com.sec.android.app.sbrowser" to setOf("34:DF:0E:7A:9F:1C:F1:89:2E:45:C0:56:B4:97:3C:D8:1C:CF:14:8A:40:50:D1:1A:EA:4A:C5:A6:5F:90:0A:42"),
        "com.vivaldi.browser" to setOf("E8:A7:85:44:65:5B:A8:C0:98:17:F7:32:76:8F:56:89:B1:66:2E:C4:B2:BC:5A:0B:C0:EC:13:8D:33:CA:3D:1E"),
        "com.yandex.browser" to setOf("AC:A4:05:DE:D8:B2:5C:B2:E8:C6:DA:69:42:5D:2B:43:07:D0:87:C1:27:6F:C0:6A:D5:94:27:31:CC:C5:1D:BA"),
        "net.waterfox.android.release" to setOf("29:39:99:7A:2D:8F:07:30:3C:EB:37:AD:68:10:AF:EF:0B:DA:71:0B:E2:11:64:76:E3:52:5A:73:79:EC:2E:1A"),
        "org.mozilla.firefox" to setOf("A7:8B:62:A5:16:5B:44:94:B2:FE:AD:9E:76:A2:80:D2:2D:93:7F:EE:62:51:AE:CE:59:94:46:B2:EA:31:9B:04"),
        "org.mozilla.focus" to setOf("62:03:A4:73:BE:36:D6:4E:E3:7F:87:FA:50:0E:DB:C7:9E:AB:93:06:10:AB:9B:9F:A4:CA:7D:5C:1F:1B:4F:FC"),
    )

    fun recognizes(packageName: String) = packageName in certificates

    fun matches(packageName: String, fingerprint: String) =
        certificates[packageName]?.contains(fingerprint) == true

    val allowlist: String by lazy { list(certificates) }

    fun allowlistFor(packageName: String, history: Set<String>): String {
        require(history.any { matches(packageName, it) })
        return if (history.size == 1) allowlist else list(mapOf(packageName to history))
    }

    private fun list(source: Map<String, Set<String>>): String {
        val apps = JSONArray()
        source.forEach { (name, fingerprints) ->
            val signatures = JSONArray()
            fingerprints.forEach { fingerprint ->
                signatures.put(JSONObject().put("build", "release").put("cert_fingerprint_sha256", fingerprint))
            }
            val info = JSONObject().put("package_name", name).put("signatures", signatures)
            apps.put(JSONObject().put("type", "android").put("info", info))
        }
        return JSONObject().put("apps", apps).toString()
    }
}
