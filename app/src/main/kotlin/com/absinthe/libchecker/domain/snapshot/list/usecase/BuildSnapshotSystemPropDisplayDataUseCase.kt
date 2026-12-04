package com.absinthe.libchecker.domain.snapshot.list.usecase

import android.os.Build
import androidx.annotation.StringRes
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropChange
import com.absinthe.libchecker.utils.fromJson

class BuildSnapshotSystemPropDisplayDataUseCase(
  private val repository: SnapshotRepository,
  private val currentSystemProps: () -> Map<String, String> = ::getCurrentSystemProps
) {

  suspend operator fun invoke(timestamp: Long) = buildList {
    val snapshotSystemProps = runCatching {
      repository.getTimeStamp(timestamp)?.systemProps?.fromJson<Map<String, String>>()
    }.getOrNull().orEmpty()
    if (snapshotSystemProps.isEmpty()) return@buildList

    val currentProps = currentSystemProps()
    SnapshotSystemProp.entries.forEach { prop ->
      val previous = snapshotSystemProps[prop.key] ?: return@forEach
      val current = currentProps[prop.key] ?: return@forEach
      if (previous != current) {
        add(
          SnapshotSystemPropChange(
            labelRes = prop.labelRes,
            displayValue = "$previous $ARROW $current"
          )
        )
      }
    }
  }

  private companion object {
    const val ARROW = "→"
  }
}

private fun getCurrentSystemProps() = mapOf(
  Constants.SystemProps.RO_BUILD_ID to Build.ID,
  Constants.SystemProps.RO_BUILD_VERSION_SECURITY_PATCH to Build.VERSION.SECURITY_PATCH
)

private enum class SnapshotSystemProp(val key: String, @StringRes val labelRes: Int) {
  BUILD_ID(Constants.SystemProps.RO_BUILD_ID, R.string.snapshot_build_id),
  SECURITY_PATCH(Constants.SystemProps.RO_BUILD_VERSION_SECURITY_PATCH, R.string.snapshot_build_security_patch)
}
