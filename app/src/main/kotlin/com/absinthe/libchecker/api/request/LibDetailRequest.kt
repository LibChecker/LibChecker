package com.absinthe.libchecker.api.request

import com.absinthe.libchecker.api.bean.LibDetailBean

fun interface LibDetailRequest {
  suspend fun requestLibDetail(root: String, categoryDir: String, libName: String): LibDetailBean
}
