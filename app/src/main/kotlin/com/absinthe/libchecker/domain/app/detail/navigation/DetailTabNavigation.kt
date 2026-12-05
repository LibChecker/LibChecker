package com.absinthe.libchecker.domain.app.detail.navigation

import android.os.Parcelable
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.annotation.isComponentType
import kotlinx.parcelize.Parcelize

const val STATIC_LIBRARY_POSITION = 1

@Parcelize
internal data class DetailScrollAnchor(val name: String, val offset: Int) : Parcelable

// Identity distinguishes two requests for the same name while an idle callback is queued.
@Parcelize
class DetailLocationRequest(val name: String) : Parcelable

@Parcelize
data class DetailTabNavigation(
  val selectedType: Int? = null,
  val pending: DetailLocationRequest? = null,
  val highlights: Map<Int, String> = emptyMap()
) : Parcelable {
  companion object {
    fun fromReference(packageName: String, type: Int, name: String): DetailTabNavigation {
      val target = if (isComponentType(type)) name.removePrefix(packageName) else name
      return DetailTabNavigation().locate(type, target)
    }
  }

  fun select(type: Int) = if (selectedType == type) this else copy(selectedType = type, pending = null)

  fun locate(type: Int, name: String) = copy(selectedType = type, pending = DetailLocationRequest(name))

  fun resolve(types: List<Int>, staticPending: Boolean): DetailTabNavigation {
    if (selectedType in types || (selectedType == STATIC && staticPending)) return this
    return copy(selectedType = types.firstOrNull(), pending = null)
  }

  fun complete(type: Int, request: DetailLocationRequest, found: Boolean): DetailTabNavigation {
    if (selectedType != type || pending !== request) return this
    return copy(pending = null, highlights = if (found) highlights + (type to request.name) else highlights)
  }
}
