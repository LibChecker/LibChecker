package com.absinthe.libchecker.domain.app.detail.ui.view

import android.view.View
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.utils.apk.locale.PackagedLanguageCoverage
import com.absinthe.libchecker.utils.apk.locale.PackagedLanguageRow
import com.absinthe.libchecker.utils.extensions.dp
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.text.NumberFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguageResourcesBottomSheetInstrumentedTest {
  @Test
  fun zeroHasAnEmptyTrackButMissingResourcesAndUncertainResultsHaveNoTrack() {
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        val sheet = LanguageResourcesContentView(activity)
        activity.setContentView(sheet)
        val data = PackagedLanguageCoverage(
          defaultStringCount = 701,
          defaultOnlyStringCount = 32,
          languages = listOf(PackagedLanguageRow("de", 669), PackagedLanguageRow("pt-BR", 409), PackagedLanguageRow("fi", 0), PackagedLanguageRow("fr", null)),
          incomplete = false,
          declarationsIncomplete = false
        )
        fun layout() {
          sheet.measure(View.MeasureSpec.makeMeasureSpec(380.dp, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000.dp, View.MeasureSpec.AT_MOST))
          sheet.layout(0, 0, sheet.measuredWidth, sheet.measuredHeight)
        }
        fun row(tag: String) = sheet.children.single { it.findViewById<TextView>(R.id.language_tag)?.text == tag }
        fun track(tag: String) = row(tag).findViewById<LinearProgressIndicator>(R.id.track)
        fun value(tag: String) = row(tag).findViewById<TextView>(R.id.coverage).text.toString()
        val locale = activity.resources.configuration.locales[0]
        val integer = NumberFormat.getIntegerInstance(locale)
        fun showsExcluded(count: Int) = sheet.descendants.filterIsInstance<TextView>().any {
          it.isShown && it.text == activity.getString(R.string.language_untranslatable_count, integer.format(count))
        }
        val defaultName = activity.getString(R.string.language_default_strings)
        fun firstLanguageRow(expectedTag: String? = null): View {
          val first = sheet.children.first { it.findViewById<TextView>(R.id.language_name)?.isShown == true }
          assertEquals(defaultName, first.findViewById<TextView>(R.id.language_name).text)
          val tag = first.findViewById<TextView>(R.id.language_tag)
          assertEquals(expectedTag != null, tag.isShown)
          assertEquals(expectedTag.orEmpty(), tag.text.toString())
          return first
        }
        fun assertUnknownDefault() {
          val first = firstLanguageRow()
          assertFalse(first.findViewById<View>(R.id.track).isShown)
          assertFalse(first.findViewById<View>(R.id.counts).isShown)
          assertEquals("—", first.findViewById<TextView>(R.id.coverage).text.toString())
        }

        sheet.showLoading()
        layout()
        assertTrue(sheet.descendants.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.loading) && it.isVisible })
        sheet.bind(data.copy(defaultLanguageTag = "en-US"))
        layout()
        val first = firstLanguageRow("en-US")
        val total = integer.format(669)
        assertTrue(showsExcluded(32))
        assertEquals(NumberFormat.getPercentInstance(locale).format(1), first.findViewById<TextView>(R.id.coverage).text.toString())
        assertEquals("$total / $total", first.findViewById<TextView>(R.id.counts).text.toString())
        assertTrue(first.findViewById<View>(R.id.track).isShown)
        assertEquals(669, first.findViewById<LinearProgressIndicator>(R.id.track).progress)
        assertEquals(669, track("de").progress)
        assertEquals(669, track("pt-BR").max)
        assertEquals(409, track("pt-BR").progress)
        val percent = NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 1 }
        assertEquals(percent.format(409.0 / 669), value("pt-BR"))
        assertEquals(
          activity.getString(R.string.language_coverage_counts, integer.format(409), total),
          row("pt-BR").findViewById<TextView>(R.id.counts).contentDescription
        )
        assertTrue(track("fi").isVisible)
        assertEquals(0, track("fi").progress)
        assertFalse(track("fr").isVisible)
        assertEquals(activity.getString(R.string.language_resources_unavailable), value("fr"))

        sheet.bind(data.copy(defaultStringCount = 32, languages = listOf(PackagedLanguageRow("fi", 0))))
        layout()
        assertUnknownDefault()
        assertTrue(showsExcluded(32))
        assertFalse(track("fi").isVisible)
        assertEquals("—", value("fi"))
        assertTrue(sheet.descendants.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.language_no_default_strings) && it.isVisible })

        sheet.bind(data.copy(incomplete = true))
        layout()
        assertUnknownDefault()
        assertFalse(showsExcluded(32))
        assertTrue(data.languages.all { !track(it.languageTag).isVisible && value(it.languageTag) == "—" })
        assertTrue(sheet.descendants.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.language_resources_partial) && it.isVisible })

        sheet.bind(
          data.copy(defaultStringCount = 80, defaultOnlyStringCount = 0, declarationsIncomplete = true, languages = listOf(PackagedLanguageRow("fr", 80)))
        )
        layout()
        assertTrue(showsExcluded(0))
        assertTrue(track("fr").isVisible)
        assertEquals(80, track("fr").progress)
        assertTrue(row("fr").findViewById<TextView>(R.id.counts).isVisible)

        sheet.showLoading()
        layout()
        assertFalse(showsExcluded(0))
        assertFalse(sheet.descendants.filterIsInstance<TextView>().any { it.text == defaultName && it.isShown })
      }
    }
  }
}
