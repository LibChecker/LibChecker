package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Membership
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import timber.log.Timber

/** Build display rows for a verified scan without refreshing or writing the home list. */
internal class ResolveNativeReferenceItemsUseCase(
  private val installed: InstalledAppRepository,
  private val factory: AppListItemFactory
) {
  suspend operator fun invoke(result: Membership, names: Set<String>, stored: List<LCItem>): List<LCItem> = withContext(Dispatchers.IO) {
    val items = stored.filterTo(ArrayList(names.size)) { it.packageName in names && result.current(it) }
    if (items.size == names.size) return@withContext items

    val available = items.mapTo(hashSetOf()) { it.packageName }
    for (name in names) {
      ensureActive()
      if (name in available) continue
      val scan = result.installations[name] ?: continue
      // A replacement after the scan is not evidence for the version we counted.
      runCatching {
        val info = installed.getPackageInfo(name, resolveFrozenArchiveInfo = false) ?: return@runCatching null
        if (info.packageName != name || info.applicationInfo == null || !scan.matches(info)) return@runCatching null
        factory.create(info, delayInitFeatures = true).takeIf { it.packageName == name && scan.matches(it) }
      }.getOrElseRecoverable {
        Timber.w(it, "Could not build native reference row for %s", name)
        null
      }?.let(items::add)
    }
    // SQLite BINARY compares UTF-8 bytes, not Kotlin's UTF-16 code units.
    // Stable sorting preserves the DAO's rowid tie-break for existing labels.
    val keys = items.associate { it.packageName to it.label.encodeUtf8() }
    items.sortedBy { keys.getValue(it.packageName) }
  }
}
