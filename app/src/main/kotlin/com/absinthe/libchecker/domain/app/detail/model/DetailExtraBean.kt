package com.absinthe.libchecker.domain.app.detail.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class DetailExtraBean(
  val variant: Short
) : Parcelable
