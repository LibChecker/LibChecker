package com.absinthe.libchecker.domain.app.detail.model

import kotlinx.serialization.Serializable

@Serializable
data class StaticLibItem(val name: String, val version: Int, val certDigest: String, var path: String = "")
