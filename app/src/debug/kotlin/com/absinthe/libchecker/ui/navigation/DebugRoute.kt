package com.absinthe.libchecker.ui.navigation

import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PACKAGE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.SHARED_UID
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.domain.app.detail.action.DetailTabActions

internal enum class Category(val type: Int, val option: Int? = null, val detail: Boolean = true) {
  Native(NATIVE, LibReferenceOptions.NATIVE_LIBS),
  Service(SERVICE, LibReferenceOptions.SERVICES),
  Activity(ACTIVITY, LibReferenceOptions.ACTIVITIES),
  Receiver(RECEIVER, LibReferenceOptions.RECEIVERS),
  Provider(PROVIDER, LibReferenceOptions.PROVIDERS),
  Signatures(SIGNATURES),
  Static(STATIC),
  Permission(PERMISSION, LibReferenceOptions.PERMISSIONS),
  Metadata(METADATA, LibReferenceOptions.METADATA),
  Package(PACKAGE, LibReferenceOptions.PACKAGES, false),
  Uid(SHARED_UID, LibReferenceOptions.SHARED_UID, false),
  Action(ACTION, LibReferenceOptions.ACTION, false)
}

internal data class DebugRoute(
  val page: String,
  val pkg: String?,
  val tab: String?,
  val item: String?,
  val open: String?,
  val from: String? = null,
  val to: String? = null,
  val upload: String? = null
) {
  val category = Category.entries.firstOrNull { it.name.lowercase() == tab }

  fun valid(): Boolean {
    if (page == "apk") {
      return upload != null && UPLOAD.matches(upload) && listOf(pkg, tab, item, open, from, to).all { it == null }
    }
    if (upload != null) return false
    if (page == "snapshot") {
      if (tab != null || item != null || open != null || (pkg != null && !PACKAGE_NAME.matches(pkg))) return false
      if (from == null) return to == null && pkg == null
      if (from != "latest" && !from.isTimestamp()) return false
      return to == null || (from != "latest" && to.isTimestamp() && to.toLong() > from.toLong())
    }
    if (from != null || to != null) return false
    if (item != null && (item.isBlank() || item.length > 1024)) return false
    if (page == "detail") {
      if (pkg == null || !PACKAGE_NAME.matches(pkg)) return false
      if (tab == null) return item == null && open == null
      if (category?.detail != true) return false
      if (open == null) return true
      return open == "info" && item != null && DetailTabActions.forTab(category.type, false).click == DetailTabActions.Click.DETAIL
    }
    if (pkg != null || open != null) return false
    if (page == "reference") return category?.option != null && category != Category.Package && category != Category.Uid && item != null
    if (item != null) return false
    return when (page) {
      "statistics" -> tab == null || category?.option != null
      "chart" -> tab == null || CHART_ID.matches(tab)
      "settings" -> tab == null || tab == "appearance" || tab == "about"
      "apps", "track" -> tab == null
      else -> false
    }
  }

  companion object {
    val UPLOAD = Regex("[a-zA-Z0-9_-]{1,64}")
    private fun String.isTimestamp() = (toLongOrNull() ?: 0L) > 0L && first() != '+'
    private val PACKAGE_NAME = Regex("[a-zA-Z][a-zA-Z0-9_.]{0,254}")
    private val CHART_ID = Regex("[a-zA-Z0-9_.:-]{1,128}")
  }
}
