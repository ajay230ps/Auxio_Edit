package com.ajay.auxiopopup

import android.content.Context
import android.util.AttributeSet
import androidx.annotation.AttrRes
import androidx.appcompat.widget.AppCompatButton
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton

open class RippleFixMaterialButton
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttr: Int = MaterialR.attr.materialButtonStyle,
) : MaterialButton(context, attrs, defStyleAttr) {
    init {
        runCatching {
            AppCompatButton::class.java.getDeclaredField("mBackgroundTintHelper").apply {
                isAccessible = true
                set(this@RippleFixMaterialButton, null)
            }
        }
    }
}
