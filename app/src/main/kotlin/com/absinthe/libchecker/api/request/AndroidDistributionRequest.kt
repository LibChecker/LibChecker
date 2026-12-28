package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.api.bean.AndroidDistribution

fun interface AndroidDistributionRequest {
  suspend fun requestDistribution(): List<AndroidDistribution>
}
