package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.ui.app.MenuOptionItem

data class ComponentMenuState(
  val itemDisplayOptions: Int,
  val colorfulRuleIcon: Boolean,
  val demo: ComponentDemo,
  val componentOptions: List<MenuOptionItem>
)

fun buildComponentMenuState(options: Int, colorfulRuleIcon: Boolean, demo: ComponentDemo): ComponentMenuState {
  return ComponentMenuState(
    itemDisplayOptions = options,
    colorfulRuleIcon = colorfulRuleIcon,
    demo = demo,
    componentOptions = listOf(
      MenuOptionItem(R.string.adv_mark_exported, AdvancedOptions.MARK_EXPORTED, options),
      MenuOptionItem(R.string.adv_mark_disabled, AdvancedOptions.MARK_DISABLED, options),
      MenuOptionItem(R.string.adv_show_marked_lib, AdvancedOptions.SHOW_MARKED_LIB, options)
    )
  )
}

internal const val DEMO_PUSH_PROCESS = ":push"
internal const val DEMO_SYNC_PROCESS = ":sync"

class ComponentDemo(
  val items: List<LibStringItemChip>,
  val grouped: List<LibStringItemChip>
) {
  companion object {
    val Empty = ComponentDemo(emptyList(), emptyList())
  }
}

internal suspend fun loadComponentDemo(catalog: RuleCatalog): ComponentDemo {
  val items = listOf(
    LibStringItem("androidx.work.impl.background.systemjob.SystemJobService", source = EXPORTED, process = DEMO_SYNC_PROCESS),
    LibStringItem("com.google.firebase.messaging.FirebaseMessagingService", source = DISABLED, process = DEMO_PUSH_PROCESS),
    LibStringItem(".domain.app.detail.ui.AppDetailActivity"),
    LibStringItem("androidx.work.impl.background.systemalarm.SystemAlarmService", source = EXPORTED, process = DEMO_SYNC_PROCESS)
  ).map { item ->
    val rule = if (item.name.startsWith('.')) null else catalog.getRule(item.name, SERVICE, true)
    LibStringItemChip(item, rule)
  }
  val labels = catalog.alternateLabels(items.mapNotNull { it.rule }.toSet())
  return ComponentDemo(items.dropLast(1), items.groupBySdk(labels))
}
