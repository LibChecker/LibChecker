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
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.SnapshotChangeSink
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.visitChanges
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
    val rules = mutableMapOf<String, RuleInfo?>()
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
    val rows = DetailRows()
    item.visitChanges(rows)
    rows.items
  }

  private suspend fun MutableMap<String, RuleInfo?>.lookup(item: SnapshotDetailItem): RuleInfo? {
    val key = "${item.itemType}:${item.name}"
    if (containsKey(key)) return this[key]
    return ruleCatalog.getRule(item.name, item.itemType, true).also { this[key] = it }
  }

  internal suspend fun render(
    items: List<SnapshotDetailItem>,
    diffTextStyle: SnapshotDetailDiffTextStyle
  ): List<SnapshotDetailSection> = withContext(Dispatchers.IO) {
    val colorfulRuleIcon = appListSettingsRepository.colorfulRuleIcon
    val ruleCache = mutableMapOf<String, RuleInfo?>()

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

  private inner class DetailRows : SnapshotChangeSink {
    val items = mutableListOf<SnapshotDetailItem>()

    override fun named(@LibType type: Int, status: Int, old: LibStringItem?, new: LibStringItem?) {
      val item = old ?: requireNotNull(new)
      val extra = when {
        type == METADATA && old != null && new != null -> "${old.source.orEmpty()} $ARROW ${new.source.orEmpty()}"

        type == METADATA -> item.source.orEmpty()

        old == null || new == null -> PackageInfoFormatter.sizeToString(context, sizes, item)

        else -> buildString {
          append("${size(old.size)} $ARROW ${size(new.size)}")
          appendLine()
          append(formatSnapshotSizeChange(context, sizes, new.size - old.size, old.size))
        }
      }
      items.add(SnapshotDetailItem(item.name, item.name, extra, status, type))
    }

    override fun component(@LibType type: Int, status: Int, old: String?, new: String?) {
      val name = new ?: requireNotNull(old)
      val title = if (status == MOVED) "$old\n$ARROW\n$new" else name
      items.add(SnapshotDetailItem(name, title, "", status, type, old.takeIf { status == MOVED }))
    }

    override fun dex(status: Int, old: DexEntryInfo?, new: DexEntryInfo?, split: Boolean) {
      val item = new ?: requireNotNull(old)
      val extra = if (old != null && new != null) {
        buildDexChangedExtra(old, new, context.getString(R.string.snapshot_content_changed), ::size, ::classes, ::size)
      } else {
        "${size(item.size)}\n${classes(item.classCount)}"
      }
      items.add(SnapshotDetailItem(item.name, buildDexDisplayName(item.name, split), extra, status, DEX))
    }

    override fun resource(status: Int, old: ResourceEntryInfo?, new: ResourceEntryInfo?, split: Boolean) {
      val item = new ?: requireNotNull(old)
      val extra = if (old != null && new != null) {
        buildResourceChangedExtra(old, new, context.getString(R.string.snapshot_content_changed), ::size, ::size)
      } else {
        size(item.size)
      }
      items.add(SnapshotDetailItem(item.name, buildDexDisplayName(item.name, split), extra, status, DEX))
    }

    override fun resourceSize(old: Long, new: Long) {
      val extra = buildSizeChangedExtra(old, new, ::size, ::size)
      items.add(SnapshotDetailItem(RESOURCES_ARSC, RESOURCES_ARSC, extra, CHANGED, DEX))
    }

    private fun size(bytes: Long) = sizes.format(context, bytes)

    private fun classes(count: Int) = context.resources.getQuantityString(
      R.plurals.snapshot_dex_classes_count,
      count,
      NumberFormat.getIntegerInstance().format(count)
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
  if (oldValue == newValue) return formatValue(newValue)
  val delta = newValue - oldValue
  return buildString {
    append(formatValue(oldValue))
    append(" $SNAPSHOT_DETAIL_DIFF_ARROW ")
    append(formatValue(newValue))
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
