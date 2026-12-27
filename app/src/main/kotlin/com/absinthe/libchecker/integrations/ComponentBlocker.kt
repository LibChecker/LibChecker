package com.absinthe.libchecker.integrations

import android.content.Context
import android.os.Bundle
import androidx.core.net.toUri
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.integrations.monkeyking.ShareCmpInfo
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.utils.toJson

internal enum class ComponentBlocker(
  private val applicationId: String,
  private val minimumVersion: Int,
  private val authority: String,
  private val queryMethod: String,
  val blockTitle: Int,
  val unblockTitle: Int
) {
  BLOCKER(
    "com.merxury.blocker",
    1264,
    "com.merxury.blocker.provider.ComponentProvider",
    "getComponents",
    R.string.integration_blocker_menu_block,
    R.string.integration_blocker_menu_unblock
  ),
  MONKEY_KING(
    "com.ext.star.wars",
    308047,
    "com.ext.star.wars.cfg.InnerProvider",
    "cmps",
    R.string.integration_monkey_king_menu_block,
    R.string.integration_monkey_king_menu_unblock
  );

  val supported by lazy {
    PackageUtils.isAppInstalled(applicationId) && PackageUtils.getVersionCode(applicationId) >= minimumVersion
  }
  private val uri by lazy { "content://$authority".toUri() }

  fun menuName(original: String, full: String): String = if (this == MONKEY_KING) original else full

  fun query(context: Context, packageName: String): List<ShareCmpInfo.Component> = runCatching {
    val result = context.contentResolver.call(uri, queryMethod, packageName, null)
    result?.getString("cmp_list")?.fromJson<ShareCmpInfo>()?.components.orEmpty()
  }.getOrDefault(emptyList())

  fun setBlocked(context: Context, packageName: String, fullName: String, @LibType type: Int, block: Boolean) {
    val request = ShareCmpInfo.change(packageName, fullName, type, block)
    val extras = Bundle().apply { putString("cmp_list", request.toJson()) }
    runCatching {
      context.contentResolver.call(uri, "blocks", packageName, extras)
    }.onFailure { e ->
      if (e !is Exception) throw e
      context.showToast(e.message.toString())
    }
  }
}
