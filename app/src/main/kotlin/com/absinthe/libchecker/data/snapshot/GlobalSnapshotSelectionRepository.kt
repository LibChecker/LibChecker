package com.absinthe.libchecker.data.snapshot

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.utils.SPUtils
import java.util.UUID
import timber.log.Timber

class GlobalSnapshotSelectionRepository(
  private val preferences: SharedPreferences = SPUtils.sp
) : SnapshotSelectionRepository {
  override var currentTimestamp: Long
    get() = preferences.getLong(Constants.PREF_SNAPSHOT_TIMESTAMP, 0L)
    set(value) {
      preferences.edit().putLong(Constants.PREF_SNAPSHOT_TIMESTAMP, value).apply()
    }

  override fun acknowledge(publication: SnapshotPublication): Boolean {
    // A failed commit still updates memory. Preserve later manual selections on replay,
    // but change the attempt suffix so SharedPreferences must write to disk again.
    val previous = preferences.getString(LAST_PUBLICATION, null)?.substringBefore(':')
    val editor = preferences.edit()
    if (previous != publication.token) {
      editor.putLong(Constants.PREF_SNAPSHOT_TIMESTAMP, publication.timestamp)
    }
    editor.putString(LAST_PUBLICATION, "${publication.token}:${UUID.randomUUID()}")
    return runCatching { editor.commit() }
      .onFailure { Timber.w(it, "Snapshot selection acknowledgement failed") }
      .getOrDefault(false)
  }

  private companion object {
    const val LAST_PUBLICATION = "lastSnapshotPublication"
  }
}
