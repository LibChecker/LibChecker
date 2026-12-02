package com.absinthe.libchecker.domain.app.maintenance

import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import java.io.File

class CheckRequiredPackageAvailabilityUseCase(
  private val installedAppRepository: InstalledAppRepository
) {

  operator fun invoke(packageName: String): Boolean {
    val file = File(packageName)
    return if (file.isAbsolute && file.name == Constants.TEMP_PACKAGE) {
      // Already parsed by the detail loader, including APKS/XAPK and standalone splits.
      file.isFile && file.canRead()
    } else {
      installedAppRepository.getPackageInfo(packageName) != null
    }
  }
}
