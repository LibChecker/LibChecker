package com.absinthe.libchecker.domain.snapshot.timenode.model

import com.absinthe.libraries.utils.utils.UiUtils
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal fun Long.toSnapshotDate(timeZone: TimeZone): LocalDate = Instant.fromEpochMilliseconds(this).toLocalDateTime(timeZone).date

object SnapshotPalette {

  /**
   * Precomputed OKLCH perceptually uniform palette (12 golden-ratio hues).
   * In Light Mode: L = 0.62, C = 0.14
   * In Dark Mode:  L = 0.74, C = 0.13
   */
  val LIGHT_COLORS = intArrayOf(
    0xFFCD605A.toInt(), // Coral (Hue 25.0°)
    0xFF009F6C.toInt(), // Emerald (Hue 162.5°)
    0xFF9470CD.toInt(), // Purple (Hue 300.0°)
    0xFFB47900.toInt(), // Amber (Hue 77.5°)
    0xFF0099BA.toInt(), // Cyan-Teal (Hue 215.0°)
    0xFFC45E8E.toInt(), // Rose (Hue 352.5°)
    0xFF699630.toInt(), // Olive Green (Hue 130.0°)
    0xFF6181DA.toInt(), // Royal Blue (Hue 267.6°)
    0xFFC96736.toInt(), // Tangerine (Hue 45.1°)
    0xFF00A08D.toInt(), // Mint-Teal (Hue 182.6°)
    0xFFAB67BA.toInt(), // Magenta-Violet (Hue 320.1°)
    0xFF9E8500.toInt() // Gold (Hue 97.6°)
  )

  val DARK_COLORS = intArrayOf(
    0xFFF28881.toInt(), // Coral
    0xFF4DC492.toInt(), // Emerald
    0xFFB897F0.toInt(), // Lilac Purple
    0xFFD89F3E.toInt(), // Soft Amber
    0xFF07BFDE.toInt(), // Cyan-Sky
    0xFFE987B3.toInt(), // Pastel Rose
    0xFF8FBB5F.toInt(), // Light Olive
    0xFF87A7FD.toInt(), // Periwinkle Blue
    0xFFEE8F63.toInt(), // Peach
    0xFF12C5B2.toInt(), // Mint
    0xFFCF8FDE.toInt(), // Violet
    0xFFC1AB3C.toInt() // Sand Gold
  )

  val COLORS = LIGHT_COLORS

  fun getColor(index: Int, isDarkMode: Boolean = isSystemDarkMode()): Int {
    val palette = if (isDarkMode) DARK_COLORS else LIGHT_COLORS
    val positiveIndex = Math.floorMod(index, palette.size)
    return palette[positiveIndex]
  }

  private fun isSystemDarkMode(): Boolean = runCatching { UiUtils.isDarkMode() }.getOrDefault(false)
}

data class SnapshotUpdatedAppItem(
  val packageName: String,
  val label: String,
  val previousSnapshotTimestamp: Long? = null,
  val currentSnapshotTimestamp: Long? = null
)

data class DayContribution(
  val date: LocalDate,
  val updateCount: Int = 0,
  val snapshotTimestamp: Long? = null,
  val snapshotColor: Int? = null,
  val isSnapshotDay: Boolean = false,
  val updatedApps: List<SnapshotUpdatedAppItem> = emptyList(),
  val previousSnapshotTimestamp: Long? = null,
  val currentSnapshotTimestamp: Long? = null
)

data class SnapshotContributionData(
  val days: Map<LocalDate, DayContribution>,
  val startDate: LocalDate,
  val endDate: LocalDate,
  val snapshotColors: Map<Long, Int>,
  val totalUpdates: Int
)
