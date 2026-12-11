package com.absinthe.libchecker.domain.app.list.usecase

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libraries.utils.manager.TimeRecorder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import timber.log.Timber

class InitializeAppListUseCase(
  private val installedAppRepository: InstalledAppRepository,
  private val appListRepository: AppListRepository,
  private val appListItemFactory: AppListItemFactory
) {

  suspend operator fun invoke(onProgress: (Int) -> Unit): Boolean {
    Timber.d("initItems: START")
    val timeRecorder = TimeRecorder()
    timeRecorder.start()

    val appList = installedAppRepository.getApplicationList(true)
    val progressTotal = appList.size.coerceAtLeast(1)
    val lcItems = ArrayList<LCItem>(appList.size)
    onProgress(0)
    for (info in appList) {
      if (!currentCoroutineContext().isActive) return false
      val item = runCatching {
        appListItemFactory.create(info, delayInitFeatures = true)
      }.getOrElseRecoverable { e ->
        Timber.e(e, "initItems: ${info.packageName}")
        continue
      }
      lcItems.add(item)
      onProgress(lcItems.size * 100 / progressTotal)
    }

    if (!currentCoroutineContext().isActive) return false
    appListRepository.replaceItems(lcItems)
    timeRecorder.end()
    Timber.d("initItems: END, $timeRecorder")
    return true
  }
}
