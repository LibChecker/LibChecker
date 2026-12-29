package com.absinthe.libchecker.domain.app.list.export

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Clock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.buffer
import okio.sink

class ExportAppListToUriUseCase(
  private val contentResolver: ContentResolver,
  private val appListRepository: AppListRepository,
  private val exportAppListUseCase: ExportAppListUseCase
) {

  suspend operator fun invoke(
    uri: Uri,
    format: ExportAppListUseCase.Format
  ) {
    val generatedAt = formatAppListTime(Clock.System.now().toEpochMilliseconds())
    val items = appListRepository.getItems()
    currentCoroutineContext().ensureActive()
    contentResolver.openOutputStream(uri)?.sink()?.buffer()?.use { sink ->
      exportAppListUseCase(sink, format, items, generatedAt, System.lineSeparator())
    }
  }
}

// Human-readable dates follow the user's locale and calendar, not the .lcapps wire format.
internal fun formatAppListTime(timestampMillis: Long): String = SimpleDateFormat("yyyy-MM-dd, HH:mm:ss", Locale.getDefault()).format(Date(timestampMillis))
