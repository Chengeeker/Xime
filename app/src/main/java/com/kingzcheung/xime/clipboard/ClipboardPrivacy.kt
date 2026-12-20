package com.kingzcheung.xime.clipboard

import android.content.ClipData
import android.content.ClipDescription

// ClipDescription.EXTRA_IS_SENSITIVE 的兼容键。低于 Android 13 的应用也能设置它。
private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

@Suppress("DEPRECATION") // 保留原始类型，标记损坏时拒绝采集，不触发 Bundle 的类型警告日志。
internal fun ClipDescription.isSensitiveForXime(): Boolean = try {
    val metadata = extras
    metadata != null && metadata.containsKey(SENSITIVE) && metadata.get(SENSITIVE) != false
} catch (_: RuntimeException) {
    true
}

// 检查和取值必须使用同一份 ClipData，避免两次系统查询期间剪贴板发生变化。
internal fun ClipData?.shareableText(): String? {
    if (this == null || description.isSensitiveForXime() || itemCount == 0) return null
    return getItemAt(0).text?.toString()
}
