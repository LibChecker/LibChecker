package com.absinthe.libchecker.integrations.monkeyking

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class ShareCmpInfo(
  val pkg: String,
  val components: List<Component>
) {

  companion object {
    internal fun change(pkg: String, fullName: String, @LibType type: Int, block: Boolean): ShareCmpInfo {
      val componentType = when (type) {
        ACTIVITY -> "activity"
        SERVICE -> "service"
        RECEIVER -> "receiver"
        PROVIDER -> "provider"
        else -> throw IllegalStateException("wrong type")
      }
      return ShareCmpInfo(pkg, listOf(Component(componentType, fullName, block)))
    }
  }

  @JsonClass(generateAdapter = true)
  data class Component(
    val type: String,
    val name: String,
    val block: Boolean
  )
}
