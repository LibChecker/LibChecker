package com.absinthe.libchecker.utils

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast

object OsUtils {
  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.CINNAMON_BUN)
  fun atLeastCinnamonBun2(): Boolean = atLeastCinnamonBun() && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.CINNAMON_BUN)
  fun atLeastCinnamonBun(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.BAKLAVA)
  fun atLeastBaklava(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.VANILLA_ICE_CREAM)
  fun atLeastV(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  fun atLeastU(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
  fun atLeastT(): Boolean = atLeastT(Build.VERSION.SDK_INT)

  internal fun atLeastT(sdk: Int): Boolean = sdk >= Build.VERSION_CODES.TIRAMISU

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
  fun atLeastS(): Boolean = atLeastS(Build.VERSION.SDK_INT)

  internal fun atLeastS(sdk: Int): Boolean = sdk >= Build.VERSION_CODES.S

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
  fun atLeastR(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
  fun atLeastQ(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

  @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.P)
  fun atLeastP(): Boolean = atLeastP(Build.VERSION.SDK_INT)

  internal fun atLeastP(sdk: Int): Boolean = sdk >= Build.VERSION_CODES.P

  fun higherThan(api: Int): Boolean {
    return Build.VERSION.SDK_INT > api
  }
}
