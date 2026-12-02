package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.res.Configuration
import android.graphics.Typeface
import android.view.ContextThemeWrapper
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.descendants
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.BundledFontPreview
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.apk.font.FontCategory
import com.absinthe.libchecker.utils.apk.font.FontFaceMetadata
import com.absinthe.libchecker.utils.extensions.dp
import java.text.NumberFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BundledFontsBottomSheetInstrumentedTest {
  @Test
  fun reattachmentKeepsAnIconSampleUntilRebindingRestoresNaturalSpacing() {
    val entry = BundledFontEntry("fonts.apk", "assets/fonts/application/transportation/icons/transportation_symbols_regular.ttf", 0)
    val icons = FontFaceMetadata("Icons", "🚀🚁🚂🚃🚄🚅🚆🚇", isIconSample = true)
    val cursive = Typeface.create("cursive", Typeface.NORMAL)
    val iconLoaded = CountDownLatch(1)
    val reloading = CountDownLatch(1)
    val next = CompletableDeferred<BundledFontPreview>()
    var showIcons = true
    var iconLoads = 0
    lateinit var sheet: BundledFontsBottomSheetView
    lateinit var sample: TextView

    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        val config = Configuration(activity.resources.configuration).apply { fontScale = 2f }
        sheet = BundledFontsBottomSheetView(ContextThemeWrapper(activity.createConfigurationContext(config), activity.theme))
        activity.setContentView(FrameLayout(activity).apply { addView(sheet, FrameLayout.LayoutParams(320.dp, WRAP_CONTENT)) })
        sheet.bind(listOf(entry), activity.lifecycleScope) {
          if (showIcons) {
            iconLoads++
            iconLoaded.countDown()
            BundledFontPreview(icons, Typeface.DEFAULT)
          } else {
            reloading.countDown()
            next.await()
          }
        }
      }
      assertTrue(iconLoaded.await(5, TimeUnit.SECONDS))
      scenario.onActivity {
        val labels = sheet.descendants.filterIsInstance<TextView>().associateBy { it.text.toString() }
        sample = labels.getValue(requireNotNull(icons.sample))
        assertEquals(0.125f, sample.letterSpacing, 0f)
        val path = labels.getValue(entry.entryName)
        assertTrue(path.lineCount > 1)
        for (text in listOf(sample, path)) {
          val layout = text.layout
          assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
          assertEquals(text.length(), layout.getLineEnd(layout.lineCount - 1))
          assertTrue(text.height >= layout.height + text.compoundPaddingTop + text.compoundPaddingBottom)
        }
        val parent = sheet.parent as FrameLayout
        parent.removeView(sheet)
        assertFalse(sample.isAttachedToWindow)
        parent.addView(sheet)
        assertTrue(sample.isAttachedToWindow)
        assertEquals(icons.sample, sample.text.toString())
        assertEquals(1, iconLoads)
        showIcons = false
        requireNotNull(sheet.descendants.filterIsInstance<RecyclerView>().single().adapter).notifyItemChanged(0)
      }
      assertTrue(reloading.await(5, TimeUnit.SECONDS))
      scenario.onActivity { activity ->
        assertEquals(activity.getString(R.string.loading), sample.text.toString())
        assertEquals(0f, sample.letterSpacing, 0f)
        next.complete(BundledFontPreview(FontFaceMetadata("Cursive", "Aa 0123"), cursive))
      }
      scenario.onActivity {
        assertEquals("Aa 0123", sample.text.toString())
        assertSame(cursive, sample.typeface)
        assertEquals(0f, sample.letterSpacing, 0f)
      }
    }
  }

  @Test
  fun rowsUseTheirOwnTypefaceAndDiscardPreviewsWhenTheSourceChanges() {
    val face = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
    val first = BundledFontEntry("first.apk", "res/RV.ttf", 0)
    val pending = first.copy(entryName = "assets/pending.ttf")
    val second = BundledFontEntry("second.apk", "assets/fonts/subset/RV.ttf", 0)
    val variable = second.copy(entryName = "assets/variable.otf")
    val metadata = FontFaceMetadata("Sans Italic", "Aa 0123", weight = 400f, category = FontCategory.SANS_SERIF)
    val started = CountDownLatch(1)
    val cancelled = CountDownLatch(1)
    val rebound = CountDownLatch(2)
    lateinit var sheet: BundledFontsBottomSheetView

    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        sheet = BundledFontsBottomSheetView(activity)
        activity.setContentView(sheet)
        sheet.bind(listOf(first, pending), activity.lifecycleScope) { entry ->
          if (entry == pending) {
            started.countDown()
            try {
              awaitCancellation()
            } finally {
              cancelled.countDown()
            }
          }
          BundledFontPreview(metadata, face)
        }
      }
      assertTrue(started.await(5, TimeUnit.SECONDS))
      scenario.onActivity { activity ->
        val labels = sheet.descendants.filterIsInstance<TextView>().associateBy { it.text.toString() }
        assertSame(face, labels.getValue("Aa 0123").typeface)
        assertNotSame(face, labels.getValue("Sans Italic").typeface)
        val category = activity.getString(R.string.bundled_font_sans_serif)
        val numbers = NumberFormat.getIntegerInstance(activity.resources.configuration.locales[0])
        val regularWeight = activity.getString(R.string.bundled_font_weight, numbers.format(400))
        val row = listOf("Sans Italic", "Aa 0123", "TTF · $category · $regularWeight", first.entryName).map(labels::getValue)
        assertTrue(row.zipWithNext().all { (above, below) -> above.bottom <= below.top })
        assertTrue(labels.containsKey(pending.entryName))
        sheet.bind(listOf(second, variable), activity.lifecycleScope) { entry ->
          rebound.countDown()
          if (entry == variable) {
            BundledFontPreview(metadata.copy(name = "Variable Sans", weightRange = 100f..900f, isVariable = true), face)
          } else {
            BundledFontPreview(null, null)
          }
        }
      }
      assertTrue(cancelled.await(5, TimeUnit.SECONDS))
      assertTrue(rebound.await(5, TimeUnit.SECONDS))
      scenario.onActivity { activity ->
        val labels = sheet.descendants.filterIsInstance<TextView>().associateBy { it.text.toString() }
        assertTrue(labels.containsKey("RV.ttf"))
        assertTrue(labels.containsKey(second.entryName))
        assertTrue(labels.containsKey("TTF · " + activity.getString(R.string.bundled_font_weight_unknown)))
        val variableProperties = labels.keys.single { it.startsWith("OTF · ") }
        val numbers = NumberFormat.getIntegerInstance(activity.resources.configuration.locales[0])
        val weightRange = activity.getString(R.string.bundled_font_variable_weight, numbers.format(400), numbers.format(100), numbers.format(900))
        assertTrue(variableProperties.contains(weightRange))
        assertTrue(variableProperties.contains(activity.getString(R.string.bundled_font_variable)))
        assertFalse(labels.containsKey(first.entryName))
        assertFalse(labels.containsKey(pending.entryName))
        val unavailable = labels.getValue(activity.getString(R.string.bundled_font_preview_unavailable))
        assertSame(Typeface.DEFAULT, unavailable.typeface)
        assertEquals(0f, unavailable.letterSpacing, 0f)
      }
    }
  }
}
