package com.absinthe.libchecker.domain.app.repository

interface AppDetailSettingsRepository {
  var longTapShareButtonTip: Boolean
  val sortMode: Int
  val processMode: Boolean

  fun setSortMode(sortMode: Int)
  fun setProcessMode(enabled: Boolean)
}
