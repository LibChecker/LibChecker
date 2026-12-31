package com.absinthe.libchecker.domain.snapshot.list.usecase

import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.snapshot.AndroidSnapshotIcon
import com.absinthe.libchecker.domain.snapshot.model.SnapshotPackageIconSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class GetSnapshotPackageIconSourcesUseCase(
  private val installedAppRepository: InstalledAppRepository
) {

  suspend operator fun invoke(
    packageNames: Collection<String>
  ): Map<String, SnapshotPackageIconSource> = withContext(Dispatchers.IO) {
    val installedApps = runCatching {
      installedAppRepository.getApplicationMap()
    }.getOrElse { failure ->
      if (failure !is PackageListLoadException) throw failure
      emptyMap()
    }
    packageNames.asSequence()
      .distinct()
      .associateWith { packageName ->
        installedApps[packageName]
          ?.let(::AndroidSnapshotIcon)
          ?: SnapshotPackageIconSource.Fallback
      }
  }
}
