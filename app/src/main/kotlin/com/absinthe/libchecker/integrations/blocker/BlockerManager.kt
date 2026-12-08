package com.absinthe.libchecker.integrations.blocker

import android.content.Context
import android.os.Bundle
import androidx.core.net.toUri
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.integrations.monkeyking.ShareCmpInfo
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.utils.toJson

private const val URI_AUTHORIZATION = "content://com.merxury.blocker.provider.ComponentProvider"
private const val BLOCKER_APPLICATION_ID = "com.merxury.blocker"
private const val FIRST_SUPPORT_VERSION_CODE = 1264

class BlockerManager {

  fun queryBlockedComponent(context: Context, packageName: String): List<ShareCmpInfo.Component> {
    val contentResolver = context.contentResolver
    val uri = URI_AUTHORIZATION.toUri()
    return runCatching {
      val bundle = contentResolver.call(uri, "getComponents", packageName, null)
      val shareCmpInfoString = bundle?.getString("cmp_list") ?: return emptyList()
      shareCmpInfoString.fromJson<ShareCmpInfo>()?.components ?: emptyList()
    }.getOrElse { e ->
      emptyList()
    }
  }

  fun addBlockedComponent(
    context: Context,
    packageName: String,
    componentName: String,
    @LibType type: Int,
    shouldBlock: Boolean
  ) {
    val fullComponentName = if (componentName.startsWith(".")) {
      packageName + componentName
    } else {
      componentName
    }
    val shareCmpInfo = ShareCmpInfo(
      packageName,
      listOf(
        ShareCmpInfo.Component(
          type = ShareCmpInfo.componentType(type),
          name = fullComponentName,
          block = shouldBlock
        )
      )
    )
    val bundle = Bundle().apply {
      putString("cmp_list", shareCmpInfo.toJson())
    }
    runCatching {
      context.contentResolver.call(URI_AUTHORIZATION.toUri(), "blocks", packageName, bundle)
    }.onFailure { e ->
      if (e !is Exception) throw e
      context.showToast(e.message.toString())
    }
  }

  companion object {
    val isSupportInteraction =
      PackageUtils.isAppInstalled(BLOCKER_APPLICATION_ID) &&
        PackageUtils.getVersionCode(BLOCKER_APPLICATION_ID) >= FIRST_SUPPORT_VERSION_CODE
  }
}
