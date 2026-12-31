package com.absinthe.libchecker.domain.snapshot.list.usecase

import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemProp
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropChange
import com.absinthe.libchecker.utils.fromJson
import kotlinx.coroutines.CancellationException

class BuildSnapshotSystemPropDisplayDataUseCase(
  private val repository: SnapshotRepository,
  private val currentSystemProps: () -> Map<String, String>
) {

  suspend operator fun invoke(timestamp: Long) = buildList {
    val snapshotSystemProps = try {
      repository.getTimeStamp(timestamp)?.systemProps?.fromJson<Map<String, String>>().orEmpty()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return@buildList
    }
    if (snapshotSystemProps.isEmpty()) return@buildList

    val currentProps = currentSystemProps()
    fun compare(property: SnapshotSystemProp, key: String) {
      val previous = snapshotSystemProps[key] ?: return
      val current = currentProps[key] ?: return
      if (previous != current) add(SnapshotSystemPropChange(property, previous, current))
    }
    compare(SnapshotSystemProp.BUILD_ID, Constants.SystemProps.RO_BUILD_ID)
    compare(SnapshotSystemProp.SECURITY_PATCH, Constants.SystemProps.RO_BUILD_VERSION_SECURITY_PATCH)
  }
}
