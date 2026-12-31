package com.absinthe.libchecker.domain.snapshot.display

import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotTimestampFormatter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FormatSnapshotTimestampUseCase : SnapshotTimestampFormatter {

  override operator fun invoke(timestamp: Long): String {
    val formatter = SimpleDateFormat(DISPLAY_PATTERN, Locale.getDefault())
    return formatter.format(Date(timestamp))
  }

  private companion object {
    private const val DISPLAY_PATTERN = "yyyy-MM-dd, HH:mm:ss"
  }
}
