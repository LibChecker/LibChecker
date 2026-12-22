package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.lc.rulesbundle.R as RulesR
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.ui.app.MenuOptionItem
import com.absinthe.rulesbundle.Rule

data class ComponentMenuState(
  val itemDisplayOptions: Int,
  val colorfulRuleIcon: Boolean,
  val componentDemoItems: List<LibStringItemChip>,
  val componentOptions: List<MenuOptionItem>
)

fun buildComponentMenuState(options: Int, colorfulRuleIcon: Boolean): ComponentMenuState {
  return ComponentMenuState(
    itemDisplayOptions = options,
    colorfulRuleIcon = colorfulRuleIcon,
    componentDemoItems = buildComponentDemoItems(),
    componentOptions = listOf(
      MenuOptionItem(R.string.adv_mark_exported, AdvancedOptions.MARK_EXPORTED, options),
      MenuOptionItem(R.string.adv_mark_disabled, AdvancedOptions.MARK_DISABLED, options),
      MenuOptionItem(R.string.adv_show_marked_lib, AdvancedOptions.SHOW_MARKED_LIB, options)
    )
  )
}

internal const val DEMO_PUSH_PROCESS = ":push"
internal const val DEMO_SYNC_PROCESS = ":sync"

private fun buildComponentDemoItems(): List<LibStringItemChip> {
  val job = "androidx.work.impl.background.systemjob.SystemJobService"
  val messaging = "com.google.firebase.messaging.FirebaseMessagingService"
  return listOf(
    LibStringItemChip(
      LibStringItem(name = job, source = EXPORTED, process = DEMO_SYNC_PROCESS),
      Rule(job, SERVICE, "Jetpack", RulesR.drawable.ic_lib_jetpack, null, null, false)
    ),
    LibStringItemChip(
      LibStringItem(name = messaging, source = DISABLED, process = DEMO_PUSH_PROCESS),
      Rule(messaging, SERVICE, "FCM", RulesR.drawable.ic_lib_firebase, null, null, false)
    ),
    LibStringItemChip(LibStringItem(name = ".domain.app.detail.ui.AppDetailActivity"), null)
  )
}
