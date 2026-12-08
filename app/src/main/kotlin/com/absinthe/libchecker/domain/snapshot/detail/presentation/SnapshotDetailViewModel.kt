package com.absinthe.libchecker.domain.snapshot.detail.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailDiffTextStyle
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailSection
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailPayloadRepository
import com.absinthe.libchecker.domain.snapshot.detail.usecase.SnapshotDetailSectionBuilder
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber

internal class SnapshotDetailViewModel(
  private val payloads: SnapshotDetailPayloadRepository,
  private val buildSections: SnapshotDetailSectionBuilder,
  private val apps: AppListRepository,
  private val iconSources: GetSnapshotPackageIconSourcesUseCase,
  private val settings: SnapshotSettingsRepository
) : ViewModel() {
  private val content = MutableStateFlow<List<SnapshotDetailSection>?>(null)
  val sections = content.asStateFlow()
  private var sectionJob: Job? = null

  val options get() = settings.options
  val legacyDetail get() = settings.legacyDetail

  suspend fun loadPayload(id: String?): SnapshotDiffItem? = try {
    id?.let { payloads.load(it) }
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Timber.e(e, "Failed to load snapshot detail")
    null
  }

  fun show(item: SnapshotDiffItem, style: SnapshotDetailDiffTextStyle) {
    sectionJob?.cancel()
    content.value = null
    sectionJob = viewModelScope.launch {
      GlobalValues.ruleLanguage.collectLatest {
        content.value = buildSections(item, style)
      }
    }
  }

  suspend fun getAppListItem(packageName: String) = apps.getItem(packageName)

  suspend fun iconSource(packageName: String) = iconSources(listOf(packageName))[packageName]
}
