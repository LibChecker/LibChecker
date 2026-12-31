package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.reference.AndroidReferenceAppIcon
import com.absinthe.libchecker.domain.statistics.reference.model.ReferenceAppIcon

class GetLibReferenceIconPackagesUseCase(
  private val installedAppRepository: InstalledAppRepository
) {
  // One lazy inventory per publication. Only package and shared UID rows draw app previews.
  fun snapshot(): (Set<String>) -> List<ReferenceAppIcon> {
    val packages by lazy(LazyThreadSafetyMode.NONE) { installedAppRepository.getApplicationMap() }
    return { names ->
      buildList {
        for (name in names) {
          val info = packages[name] ?: installedAppRepository.getPackageInfo(name) ?: continue
          add(AndroidReferenceAppIcon(info))
          if (size == 4) break
        }
      }
    }
  }
}
