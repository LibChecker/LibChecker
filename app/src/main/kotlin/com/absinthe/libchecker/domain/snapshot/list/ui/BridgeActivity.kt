package com.absinthe.libchecker.domain.snapshot.list.ui

import android.app.Activity
import android.os.Bundle
import com.absinthe.libchecker.constant.LCUris
import com.absinthe.libchecker.domain.snapshot.SnapshotBridgeAuthorization
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.services.ShootService
import org.koin.android.ext.android.inject
import timber.log.Timber

class BridgeActivity : Activity() {
  private val authorization: SnapshotBridgeAuthorization by inject()
  private val selection: SnapshotSelection by inject()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    intent.data?.let { uri ->
      if (uri.scheme != LCUris.SCHEME || uri.host != LCUris.Bridge.AUTHORITY) {
        return@let
      }
      val action = uri.getQueryParameter(LCUris.Bridge.PARAM_ACTION)

      if (action == LCUris.Bridge.ACTION_SHOOT) {
        val authority = uri.getQueryParameter(LCUris.Bridge.PARAM_AUTHORITY)?.toIntOrNull() ?: return@let

        if (authority == authorization.key()) {
          val dropPrevious = uri.getQueryParameter(LCUris.Bridge.PARAM_DROP_PREVIOUS)?.toBoolean() == true

          ShootService.request(this, if (dropPrevious) SnapshotWrites.target(selection.getCurrentTimestamp()) else null)
        } else {
          Timber.w("Authority mismatch: $authority")
        }
      }
    }
    finish()
  }
}
