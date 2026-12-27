package com.absinthe.libchecker.domain.app.detail.header

data class DetailHeaderRenderState(
  val renderId: Int,
  val title: AppDetailHeaderTitleData,
  val extraInfo: AppDetailHeaderExtraInfo? = null
) {
  val packageName: String
    get() = title.packageName

  fun withExtraInfo(
    renderId: Int,
    extraInfo: AppDetailHeaderExtraInfo
  ): DetailHeaderRenderState {
    if (this.renderId != renderId) {
      return this
    }
    return copy(extraInfo = extraInfo)
  }
}
