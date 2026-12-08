package com.absinthe.libchecker.domain.home.ui

import android.graphics.PointF
import android.view.View
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.LifecycleOwner
import com.absinthe.libchecker.domain.home.ui.view.RecentVisitItem

internal interface RecentVisitHost {
  fun pinListItem(source: View, touch: PointF?, item: RecentVisitItem): Boolean
}

internal interface AppListHost : RecentVisitHost {
  fun appListVisibleBottom(list: View): Int
  fun showAppListLight(color: Int, bottom: Boolean)
  fun clearAppListLight()
}

internal interface StatisticsHost : RecentVisitHost {
  fun updateStatisticsIcon(treemap: Boolean)
  val keyboardNavigationOffset: Float
  fun observeKeyboardInsets(owner: LifecycleOwner, frame: (WindowInsetsCompat) -> Unit, end: () -> Unit)
}
