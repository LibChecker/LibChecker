package com.absinthe.libchecker.domain.app.model

import android.content.Context
import android.text.format.Formatter
import android.text.format.FormatterHidden
import com.absinthe.libchecker.constant.options.SnapshotOptions
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository

class FileSizeFormatter(
  private val applicationContext: Context,
  private val settings: SnapshotSettingsRepository
) {
  val supportsIec by lazy {
    runCatching { FormatterHidden.formatFileSize(applicationContext, 0, FormatterHidden.FLAG_IEC_UNITS) }.isSuccess
  }

  fun format(context: Context, size: Long, showBytes: Boolean = true): String {
    val formatted = if (supportsIec) {
      val flag = if (settings.options and SnapshotOptions.USE_IEC_UNITS != 0) FormatterHidden.FLAG_IEC_UNITS else FormatterHidden.FLAG_SI_UNITS
      FormatterHidden.formatFileSize(context, size, flag)
    } else {
      Formatter.formatFileSize(context, size)
    }
    return if (showBytes) "$formatted ($size Bytes)" else formatted
  }
}
