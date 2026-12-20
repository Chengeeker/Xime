package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import android.view.DragEvent
import android.view.View
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.ViewCompat
import com.kingzcheung.xime.clipboard.isSensitiveForXime

/** 仅用于会把内容送给插件或存入快捷发送的输入框。 */
internal fun panelEditText(context: Context) = AppCompatEditText(context).apply {
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    ViewCompat.setOnReceiveContentListener(this, arrayOf("text/*")) { _, payload ->
        payload.takeUnless { it.clip.description.isSensitiveForXime() }
    }
    // Android 11 及以前，IME 无 Activity，AppCompat 会将拖放回退给原生控件。
    setOnDragListener { _, event ->
        event.action == DragEvent.ACTION_DROP &&
            (event.clipData?.description ?: event.clipDescription)?.isSensitiveForXime() == true
    }
}
