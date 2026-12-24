package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Finds the components declared by the apps that contain a native library, and
 * compares how often the remaining scanned apps declare them.
 */
class GetNativeLibraryCompanionsUseCase(
  private val installedAppRepository: InstalledAppRepository,
  private val computeReferences: ComputeLibReferenceUseCase,
  private val ruleCatalog: RuleCatalog
) {

  suspend operator fun invoke(request: Request, onProgress: (Int) -> Unit = {}): Result = withContext(Dispatchers.IO) {
    // An archived app keeps neither its components nor its libraries, so it belongs to neither side.
    val inventory = installedAppRepository.getApplicationList().filterNot { it.isArchivedPackage() }
    val config = ComputeLibReferenceUseCase.ReferenceConfig(request.showSystemApps, COMPONENT_OPTIONS)
    val index = computeReferences.buildIndex(config, inventory, onProgress)
    currentCoroutineContext().ensureActive()
    checkNotNull(index)

    val scanned = index.sources.keys
    val libraryApps = scanned.filterTo(hashSetOf()) { it in request.libraryPackages }
    // One shared app is only meaningful when no second app contains the library.
    val minimumMatches = minOf(libraryApps.size, MINIMUM_MATCHES)
    val otherAppCounts = mutableMapOf<Int, Int>()
    val companions = index.snapshotReferences().mapNotNull { entry ->
      currentCoroutineContext().ensureActive()
      // An unreadable app says nothing about whether it declares the component.
      val unreadable = index.failures[entry.type].orEmpty()
      val declaring = entry.packageNames - unreadable
      val withBoth = declaring intersect libraryApps
      if (entry.name.isBlank() || withBoth.isEmpty() || withBoth.size < minimumMatches) return@mapNotNull null
      NativeLibraryCompanion(
        name = entry.name,
        type = entry.type,
        rule = ruleCatalog.getReferenceRule(entry.name, entry.type),
        withBoth = withBoth,
        libraryOnly = libraryApps - unreadable - declaring,
        componentOnly = declaring - libraryApps,
        otherAppCount = otherAppCounts.getOrPut(entry.type) { scanned.count { it !in libraryApps && it !in unreadable } }
      )
    }
    Result(
      companions = companions.sortedWith(RANKING),
      libraryAppCount = libraryApps.size,
      otherAppCount = scanned.size - libraryApps.size
    )
  }

  data class Request(
    val libraryPackages: Set<String>,
    val showSystemApps: Boolean
  )

  data class Result(
    val companions: List<NativeLibraryCompanion>,
    val libraryAppCount: Int,
    val otherAppCount: Int
  )

  private companion object {
    const val MINIMUM_MATCHES = 2
    const val COMPONENT_OPTIONS = LibReferenceOptions.SERVICES or LibReferenceOptions.ACTIVITIES or
      LibReferenceOptions.RECEIVERS or LibReferenceOptions.PROVIDERS

    // A component common in every app is a weak lead, however many matches it has.
    val RANKING = compareByDescending<NativeLibraryCompanion> { it.shareDifference }
      .thenByDescending { it.withBoth.size }
      .thenBy { it.type }
      .thenBy { it.name }
  }
}
