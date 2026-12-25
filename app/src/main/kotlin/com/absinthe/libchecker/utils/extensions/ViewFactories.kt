package com.absinthe.libchecker.utils.extensions

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.annotation.StyleRes
import androidx.appcompat.widget.AppCompatTextView

internal inline fun <T : ViewGroup.LayoutParams> wrapContentParams(create: (Int, Int) -> T): T = create(WRAP_CONTENT, WRAP_CONTENT)

internal inline fun <T : ViewGroup.LayoutParams> fullWidthParams(create: (Int, Int) -> T): T = create(MATCH_PARENT, WRAP_CONTENT)

internal inline fun <T : ViewGroup.LayoutParams> matchParentParams(create: (Int, Int) -> T): T = create(MATCH_PARENT, MATCH_PARENT)

internal fun Context.styledTextView(@StyleRes style: Int): AppCompatTextView = AppCompatTextView(ContextThemeWrapper(this, style))
