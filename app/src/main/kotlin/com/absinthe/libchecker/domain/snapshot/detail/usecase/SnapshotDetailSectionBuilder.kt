package com.absinthe.libchecker.domain.snapshot.detail.usecase

import android.content.Context
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.core.text.buildSpannedString
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.model.FileSizeFormatter
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.visitComponentSnapshotDiff
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.visitKeyedSnapshotDiff
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.visitNamedSnapshotDiff
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.visitSetSnapshotDiff
import com.absinthe.libchecker.domain.snapshot.detail.model.SNAPSHOT_DETAIL_DIFF_ARROW
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailDiffTextStyle
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailItemDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailItemStatusDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailSection
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailStatusCount
import com.absinthe.libchecker.domain.snapshot.detail.model.buildSnapshotDetailItemDescription
import com.absinthe.libchecker.domain.snapshot.detail.model.buildSnapshotDetailReportItemText
import com.absinthe.libchecker.domain.snapshot.detail.model.buildSnapshotDetailReportSectionText
import com.absinthe.libchecker.domain.snapshot.detail.model.buildSnapshotDetailRuleChipDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.buildSnapshotDetailSectionDescription
import com.absinthe.libchecker.domain.snapshot.detail.model.colorSnapshotDetailMetricDeltas
import com.absinthe.libchecker.domain.snapshot.detail.model.emphasizeSnapshotDetailDiffArrows
import com.absinthe.libchecker.domain.snapshot.display.formatSnapshotSizeChange
import com.absinthe.libchecker.domain.snapshot.model.ADDED
import com.absinthe.libchecker.domain.snapshot.model.CHANGED
import com.absinthe.libchecker.domain.snapshot.model.MOVED
import com.absinthe.libchecker.domain.snapshot.model.REMOVED
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDetailItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.LCAppUtils
import com.absinthe.libchecker.utils.dex.DexEntryInfo
import com.absinthe.libchecker.utils.dex.ResourceEntryInfo
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.rulesbundle.Rule
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class SnapshotDetailSectionBuilder(
  private val context: Context,
  private val sizes: FileSizeFormatter,
  private val appListSettingsRepository: AppListSettingsRepository,
  private val ruleCatalog: RuleCatalog
) {

  suspend operator fun invoke(
    item: SnapshotDiffItem,
    diffTextStyle: SnapshotDetailDiffTextStyle
  ): List<SnapshotDetailSection> = render(readChanges(item), diffTextStyle)

  internal class Report<T>(val rows: List<T>, val total: Int)

  internal suspend fun <T> report(
    item: SnapshotDiffItem,
    limit: Int,
    row: (category: String, name: String, text: String, ruleLabel: String) -> T
  ): Report<T> = withContext(Dispatchers.IO) {
    require(limit >= 0)
    val changes = readChanges(item)
    val rules = mutableMapOf<String, Rule?>()
    val rows = buildList<T> {
      for (type in orderedTypes) {
        if (size == limit) break
        val section = orderSnapshotDetailSectionItems(changes, type)
        if (section.isEmpty()) continue
        val title = context.getString(getSectionTitleRes(type))
        for (change in section) {
          if (size == limit) break
          ensureActive()
          add(row(title, change.name, buildSnapshotDetailReportItemText(change), rules.lookup(change)?.label.orEmpty()))
        }
      }
    }
    Report(rows, changes.size)
  }

  internal suspend fun readChanges(item: SnapshotDiffItem): List<SnapshotDetailItem> = withContext(Dispatchers.IO) {
    val list = mutableListOf<SnapshotDetailItem>()

    list.addAll(
      getNativeDiffList(
        item.nativeLibsDiff.old.fromJson<List<LibStringItem>>(
          List::class.java,
          LibStringItem::class.java
        ) ?: emptyList(),
        item.nativeLibsDiff.new?.fromJson<List<LibStringItem>>(
          List::class.java,
          LibStringItem::class.java
        )
      )
    )
    addComponentDiffInfoFromJson(list, item.servicesDiff, SERVICE)
    addComponentDiffInfoFromJson(list, item.activitiesDiff, ACTIVITY)
    addComponentDiffInfoFromJson(list, item.receiversDiff, RECEIVER)
    addComponentDiffInfoFromJson(list, item.providersDiff, PROVIDER)

    list.addAll(
      getPermissionsDiffList(
        item.permissionsDiff.old.fromJson<List<String>>(
          List::class.java,
          String::class.java
        ).orEmpty().toSet(),
        item.permissionsDiff.new?.fromJson<List<String>>(
          List::class.java,
          String::class.java
        )?.toSet()
      )
    )

    list.addAll(
      getMetadataDiffList(
        item.metadataDiff.old.fromJson<List<LibStringItem>>(
          List::class.java,
          LibStringItem::class.java
        ) ?: emptyList(),
        item.metadataDiff.new?.fromJson<List<LibStringItem>>(
          List::class.java,
          LibStringItem::class.java
        )
      )
    )

    list.addAll(
      getDexDiffList(
        item.dexInfoDiff.old.fromJson<List<DexEntryInfo>>(
          List::class.java,
          DexEntryInfo::class.java
        ) ?: emptyList(),
        item.dexInfoDiff.new?.fromJson<List<DexEntryInfo>>(
          List::class.java,
          DexEntryInfo::class.java
        )
      )
    )
    val resourceDiffItems = getResourceDiffList(
      item.resourceInfoDiff.old.fromJson<List<ResourceEntryInfo>>(
        List::class.java,
        ResourceEntryInfo::class.java
      ) ?: emptyList(),
      item.resourceInfoDiff.new?.fromJson<List<ResourceEntryInfo>>(
        List::class.java,
        ResourceEntryInfo::class.java
      )
    )
    if (resourceDiffItems.isEmpty()) {
      getResourcesDiffItem(item.resourcesSizeDiff)?.let(list::add)
    } else {
      list.addAll(resourceDiffItems)
    }

    list
  }

  private suspend fun MutableMap<String, Rule?>.lookup(item: SnapshotDetailItem): Rule? {
    val key = "${item.itemType}:${item.name}"
    if (containsKey(key)) return this[key]
    return ruleCatalog.getRule(item.name, item.itemType, true).also { this[key] = it }
  }

  internal suspend fun render(
    items: List<SnapshotDetailItem>,
    diffTextStyle: SnapshotDetailDiffTextStyle
  ): List<SnapshotDetailSection> = withContext(Dispatchers.IO) {
    val colorfulRuleIcon = appListSettingsRepository.colorfulRuleIcon
    val ruleCache = mutableMapOf<String, Rule?>()

    orderedTypes.mapNotNull { type ->
      val sectionItems = orderSnapshotDetailSectionItems(items, type)
        .map { item ->
          val status = buildStatusDisplayData(item.diffType)
          val rule = ruleCache.lookup(item)
          val ruleChip = buildSnapshotDetailRuleChipDisplayData(rule, colorfulRuleIcon)
          val extra = buildExtraDisplayText(item, diffTextStyle)
          SnapshotDetailItemDisplayData(
            item = item,
            title = item.title,
            extra = extra,
            description = buildSnapshotDetailItemDescription(
              statusLabel = context.getString(status.labelRes),
              title = item.title,
              extra = extra,
              ruleLabel = ruleChip?.label
            ),
            reportText = buildSnapshotDetailReportItemText(item),
            status = status,
            ruleChip = ruleChip
          )
        }
      if (sectionItems.isEmpty()) {
        null
      } else {
        val statusCounts = buildStatusCounts(sectionItems)
        val title = context.getString(getSectionTitleRes(type))
        SnapshotDetailSection(
          type = type,
          title = title,
          reportText = buildSnapshotDetailReportSectionText(title),
          expandedDescription = buildSnapshotDetailSectionDescription(
            title = title,
            statusCounts = statusCounts,
            expansionStateLabel = context.getString(R.string.a11y_state_expanded)
          ),
          collapsedDescription = buildSnapshotDetailSectionDescription(
            title = title,
            statusCounts = statusCounts,
            expansionStateLabel = context.getString(R.string.a11y_state_collapsed)
          ),
          items = sectionItems,
          statusCounts = statusCounts
        )
      }
    }
  }

  private fun buildExtraDisplayText(
    item: SnapshotDetailItem,
    style: SnapshotDetailDiffTextStyle
  ): CharSequence {
    val highlighted = if (item.diffType == CHANGED && (style.highlightColor != null || style.emphasizeDiffs)) {
      highlightChangedExtra(item.extra, style.highlightColor, style.emphasizeDiffs)
    } else {
      item.extra
    }
    val arrowEmphasized = highlighted.emphasizeSnapshotDetailDiffArrows(style.arrowColor)
    return if (item.itemType == NATIVE || item.itemType == DEX) {
      arrowEmphasized.colorSnapshotDetailMetricDeltas(style.metricDeltaColor)
    } else {
      arrowEmphasized
    }
  }

  private fun highlightChangedExtra(
    extra: CharSequence,
    @ColorInt highlightColor: Int?,
    emphasizeDiffs: Boolean
  ): CharSequence {
    return highlightSnapshotDetailChangedLines(extra, highlightColor, emphasizeDiffs)
  }

  private fun buildStatusCounts(items: List<SnapshotDetailItemDisplayData>): List<SnapshotDetailStatusCount> {
    return orderedStatuses.mapNotNull { status ->
      val count = items.count { it.item.diffType == status }
      count.takeIf { it > 0 }?.let {
        val statusDisplayData = buildStatusDisplayData(status)
        SnapshotDetailStatusCount(
          diffType = status,
          count = it,
          countText = NumberFormat.getIntegerInstance().format(it),
          label = context.getString(statusDisplayData.labelRes),
          status = statusDisplayData
        )
      }
    }
  }

  @StringRes
  private fun getSectionTitleRes(@LibType type: Int): Int {
    return when (type) {
      NATIVE -> R.string.ref_category_native
      SERVICE -> R.string.ref_category_service
      ACTIVITY -> R.string.ref_category_activity
      RECEIVER -> R.string.ref_category_br
      PROVIDER -> R.string.ref_category_cp
      PERMISSION -> R.string.ref_category_perm
      METADATA -> R.string.ref_category_metadata
      DEX -> R.string.ref_category_package
      else -> android.R.string.untitled
    }
  }

  private fun buildStatusDisplayData(status: Int): SnapshotDetailItemStatusDisplayData {
    return when (status) {
      ADDED -> SnapshotDetailItemStatusDisplayData(
        iconRes = R.drawable.ic_add,
        colorRes = R.color.snapshot_status_added,
        labelRes = R.string.snapshot_indicator_added
      )

      REMOVED -> SnapshotDetailItemStatusDisplayData(
        iconRes = R.drawable.ic_remove,
        colorRes = R.color.snapshot_status_removed,
        labelRes = R.string.snapshot_indicator_removed
      )

      CHANGED -> SnapshotDetailItemStatusDisplayData(
        iconRes = R.drawable.ic_changed,
        colorRes = R.color.snapshot_status_changed,
        labelRes = R.string.snapshot_indicator_changed
      )

      MOVED -> SnapshotDetailItemStatusDisplayData(
        iconRes = R.drawable.ic_move,
        colorRes = R.color.snapshot_status_moved,
        labelRes = R.string.snapshot_indicator_moved
      )

      else -> throw IllegalArgumentException("wrong diff type")
    }
  }

  private fun addComponentDiffInfoFromJson(
    list: MutableList<SnapshotDetailItem>,
    diffNode: SnapshotDiffItem.DiffNode<String>,
    @LibType libType: Int
  ) {
    val old =
      diffNode.old.fromJson<List<String>>(List::class.java, String::class.java).orEmpty().toSet()
    val new =
      diffNode.new?.fromJson<List<String>>(List::class.java, String::class.java)?.toSet()
    list.addAll(getComponentsDiffList(old, new, libType))
  }

  private fun getNativeDiffList(
    oldList: List<LibStringItem>,
    newList: List<LibStringItem>?
  ): List<SnapshotDetailItem> = buildList {
    if (newList == null) return@buildList
    visitNamedSnapshotDiff(oldList, newList, { old, new -> old.size != new.size }) { status, old, new ->
      val item = old ?: requireNotNull(new)
      val extra = if (old != null && new != null) {
        buildString {
          append("${sizes.format(context, old.size)} $ARROW ${sizes.format(context, new.size)}")
          appendLine()
          append(formatSnapshotSizeChange(context, sizes, new.size - old.size, old.size))
        }
      } else {
        PackageInfoFormatter.sizeToString(context, sizes, item)
      }
      add(SnapshotDetailItem(item.name, item.name, extra, status, NATIVE))
    }
  }

  private fun getComponentsDiffList(
    oldSet: Set<String>,
    newSet: Set<String>?,
    @LibType type: Int
  ): List<SnapshotDetailItem> = buildList {
    if (newSet == null) return@buildList
    visitComponentSnapshotDiff(oldSet, newSet) { status, old, new ->
      val name = new ?: requireNotNull(old)
      add(
        SnapshotDetailItem(
          name = name,
          title = if (status == MOVED) String.format("%s\n$ARROW\n%s", old, new) else name,
          extra = "",
          diffType = status,
          itemType = type,
          previousName = old.takeIf { status == MOVED }
        )
      )
    }
  }

  private fun getPermissionsDiffList(
    oldSet: Set<String>,
    newSet: Set<String>?
  ): List<SnapshotDetailItem> = buildList {
    if (newSet == null) return@buildList
    visitSetSnapshotDiff(oldSet, newSet) { status, old, new ->
      val name = new ?: requireNotNull(old)
      add(SnapshotDetailItem(name, name, "", status, PERMISSION))
    }
  }

  private fun getMetadataDiffList(
    oldList: List<LibStringItem>,
    newList: List<LibStringItem>?
  ): List<SnapshotDetailItem> = buildList {
    if (newList == null) return@buildList
    visitNamedSnapshotDiff(oldList, newList, { old, new -> old.source != new.source }) { status, old, new ->
      val item = old ?: requireNotNull(new)
      val extra = if (old != null && new != null) {
        "${old.source.orEmpty()} $ARROW ${new.source.orEmpty()}"
      } else {
        item.source.orEmpty()
      }
      add(SnapshotDetailItem(item.name, item.name, extra, status, METADATA))
    }
  }

  private fun getDexDiffList(
    oldList: List<DexEntryInfo>,
    newList: List<DexEntryInfo>?
  ): List<SnapshotDetailItem> = buildList {
    if (newList == null) return@buildList
    val oldByName = oldList.associateBy { it.name }
    val newByName = newList.associateBy { it.name }
    val hasSplitSource = (oldByName.keys + newByName.keys).any { it.startsWith("split:") }
    visitKeyedSnapshotDiff(oldByName, newByName) { status, old, new ->
      val item = new ?: requireNotNull(old)
      val extra = if (old != null && new != null) {
        buildDexChangedExtra(
          oldEntry = old,
          newEntry = new,
          contentChangedText = context.getString(R.string.snapshot_content_changed),
          formatSize = { sizes.format(context, it) },
          formatClassCount = { count ->
            context.resources.getQuantityString(
              R.plurals.snapshot_dex_classes_count,
              count,
              NumberFormat.getIntegerInstance().format(count)
            )
          },
          formatSizeDelta = { sizes.format(context, it) }
        )
      } else {
        buildDexExtra(item)
      }
      add(SnapshotDetailItem(item.name, buildDexDisplayName(item.name, hasSplitSource), extra, status, DEX))
    }
  }

  private fun buildDexExtra(entry: DexEntryInfo): String {
    return buildString {
      append(sizes.format(context, entry.size))
      appendLine()
      append(
        context.resources.getQuantityString(
          R.plurals.snapshot_dex_classes_count,
          entry.classCount,
          NumberFormat.getIntegerInstance().format(entry.classCount)
        )
      )
    }
  }

  private fun getResourceDiffList(
    oldList: List<ResourceEntryInfo>,
    newList: List<ResourceEntryInfo>?
  ): List<SnapshotDetailItem> = buildList {
    if (newList == null) return@buildList
    val oldByName = oldList.associateBy { it.name }
    val newByName = newList.associateBy { it.name }
    val hasSplitSource = (oldByName.keys + newByName.keys).any { it.startsWith("split:") }
    visitKeyedSnapshotDiff(oldByName, newByName) { status, old, new ->
      val item = new ?: requireNotNull(old)
      val extra = if (old != null && new != null) {
        buildResourceChangedExtra(
          oldEntry = old,
          newEntry = new,
          contentChangedText = context.getString(R.string.snapshot_content_changed),
          formatSize = { sizes.format(context, it) },
          formatSizeDelta = { sizes.format(context, it) }
        )
      } else {
        sizes.format(context, item.size)
      }
      add(SnapshotDetailItem(item.name, buildDexDisplayName(item.name, hasSplitSource), extra, status, DEX))
    }
  }

  private fun getResourcesDiffItem(
    diffNode: SnapshotDiffItem.DiffNode<Long>
  ): SnapshotDetailItem? {
    val newSize = diffNode.new ?: return null
    if (diffNode.old == newSize) return null
    return SnapshotDetailItem(
      name = RESOURCES_ARSC,
      title = RESOURCES_ARSC,
      extra = buildSizeChangedExtra(
        oldSize = diffNode.old,
        newSize = newSize,
        formatSize = { sizes.format(context, it) },
        formatSizeDelta = { sizes.format(context, it) }
      ),
      diffType = CHANGED,
      itemType = DEX
    )
  }

  private companion object {
    const val ARROW = "→"
    const val RESOURCES_ARSC = "resources.arsc"
    val orderedStatuses = listOf(ADDED, REMOVED, CHANGED, MOVED)
    val orderedTypes = listOf(NATIVE, SERVICE, ACTIVITY, RECEIVER, PROVIDER, PERMISSION, METADATA, DEX)
  }
}

internal fun highlightSnapshotDetailChangedLines(
  extra: CharSequence,
  @ColorInt highlightColor: Int?,
  emphasizeDiffs: Boolean
): CharSequence {
  val separator = " $SNAPSHOT_DETAIL_DIFF_ARROW "
  return buildSpannedString {
    parseSnapshotDetailChangedLines(extra).forEachIndexed { index, line ->
      if (index > 0) {
        append('\n')
      }
      if (line.oldValue == null || line.newValue == null) {
        append(line.rawText)
        return@forEachIndexed
      }

      val highlighted = LCAppUtils.getHighlightDifferences(
        oldString = line.oldValue,
        newString = line.newValue,
        highlightDiffColor = highlightColor,
        emphasizeDiffs = emphasizeDiffs
      )
      append(highlighted.first)
      append(separator)
      append(highlighted.second)
    }
  }
}

internal fun parseSnapshotDetailChangedLines(
  extra: CharSequence
): List<SnapshotDetailChangedLine> {
  val separator = " $SNAPSHOT_DETAIL_DIFF_ARROW "
  return extra.lineSequence().map { line ->
    val separatorStart = line.indexOf(separator)
    val newValueStart = separatorStart + separator.length
    if (separatorStart <= 0 || newValueStart >= line.length) {
      SnapshotDetailChangedLine(line, null, null)
    } else {
      SnapshotDetailChangedLine(
        rawText = line,
        oldValue = line.substring(0, separatorStart),
        newValue = line.substring(newValueStart)
      )
    }
  }.toList()
}

internal data class SnapshotDetailChangedLine(
  val rawText: String,
  val oldValue: String?,
  val newValue: String?
)

internal fun buildDexChangedExtra(
  oldEntry: DexEntryInfo,
  newEntry: DexEntryInfo,
  contentChangedText: String,
  formatSize: (Long) -> String,
  formatClassCount: (Int) -> String,
  formatSizeDelta: (Long) -> String
): String {
  if (
    oldEntry.crc32 != newEntry.crc32 &&
    oldEntry.size == newEntry.size &&
    oldEntry.classCount == newEntry.classCount
  ) {
    return "$contentChangedText\n${formatSize(newEntry.size)}\n" +
      formatClassCount(newEntry.classCount)
  }
  val sizeExtra = buildMetricChangedExtra(
    oldValue = oldEntry.size,
    newValue = newEntry.size,
    formatValue = formatSize,
    formatDelta = formatSizeDelta
  )
  val classesExtra = buildMetricChangedExtra(
    oldValue = oldEntry.classCount.toLong(),
    newValue = newEntry.classCount.toLong(),
    formatValue = { formatClassCount(it.toInt()) },
    formatDelta = { formatClassCount(it.toInt()) }
  )
  return "$sizeExtra\n$classesExtra"
}

internal fun buildResourceChangedExtra(
  oldEntry: ResourceEntryInfo,
  newEntry: ResourceEntryInfo,
  contentChangedText: String,
  formatSize: (Long) -> String,
  formatSizeDelta: (Long) -> String
): String {
  return if (oldEntry.size == newEntry.size && oldEntry.crc32 != newEntry.crc32) {
    "$contentChangedText\n${formatSize(newEntry.size)}"
  } else {
    buildSizeChangedExtra(
      oldSize = oldEntry.size,
      newSize = newEntry.size,
      formatSize = formatSize,
      formatSizeDelta = formatSizeDelta
    )
  }
}

internal fun buildSizeChangedExtra(
  oldSize: Long,
  newSize: Long,
  formatSize: (Long) -> String,
  formatSizeDelta: (Long) -> String
): String {
  return buildMetricChangedExtra(
    oldValue = oldSize,
    newValue = newSize,
    formatValue = formatSize,
    formatDelta = formatSizeDelta
  )
}

internal fun buildDexDisplayName(
  name: String,
  allEntryNames: Collection<String>
): String {
  val hasSplitSource = allEntryNames.any { it.startsWith("split:") }
  return buildDexDisplayName(name, hasSplitSource)
}

private fun buildDexDisplayName(name: String, hasSplitSource: Boolean): String {
  return if (!hasSplitSource) name.removePrefix("base/") else name
}

private fun buildMetricChangedExtra(
  oldValue: Long,
  newValue: Long,
  formatValue: (Long) -> String,
  formatDelta: (Long) -> String
): String {
  val delta = newValue - oldValue
  return buildString {
    append(formatValue(oldValue))
    append(" $SNAPSHOT_DETAIL_DIFF_ARROW ")
    append(formatValue(newValue))
    if (delta != 0L) {
      appendLine()
      append(if (delta > 0L) "+" else "-")
      append(formatDelta(abs(delta)))
      if (oldValue != 0L) {
        append(", ")
        if (delta > 0L) {
          append("+")
        }
        append(String.format(Locale.getDefault(), "%.1f%%", delta.toDouble() / oldValue * 100))
      }
    }
  }
}
