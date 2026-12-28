package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.domain.rules.RuleBundleManifest

fun interface CloudRuleBundleRequest {
  suspend fun requestV5Manifest(url: String): RuleBundleManifest?
}
