package com.absinthe.libchecker.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailBottomSheetState
import com.absinthe.libchecker.domain.app.detail.model.LibraryDetailHeaderDisplay
import com.absinthe.libchecker.domain.app.detail.ui.view.DetailsTitleView
import com.absinthe.libchecker.domain.app.detail.ui.view.LibDetailBottomSheetView
import com.absinthe.libchecker.domain.app.list.ui.view.AppItemView
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailItemDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailItemStatusDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotDetailItemView
import com.absinthe.libchecker.domain.snapshot.model.ADDED
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDetailItem
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.domain.statistics.reference.ui.view.LibReferenceTreemapView
import com.absinthe.libchecker.view.app.AppIdentityHeaderRenderState
import com.absinthe.libraries.utils.view.HeightAnimatableViewFlipper
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class CoreScreenshotTest(private val variant: String, private val locale: Locale, private val night: Int, private val scale: Float) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf(
      arrayOf("english-light", Locale.US, Configuration.UI_MODE_NIGHT_NO, 1f),
      arrayOf("chinese-dark-large", Locale.SIMPLIFIED_CHINESE, Configuration.UI_MODE_NIGHT_YES, 1.5f)
    )
  }

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val label = if (locale == Locale.US) "Example Gallery" else "示例图库"
  private val packageName = "com.example.gallery"

  @Test
  fun homeRow() = checkView("home-$variant") { context ->
    AppItemView.AppItemContainerView(context).apply {
      setPaddingRelative(32, 16, 32, 16)
      resetIconToPlaceholder()
      setAppName(label)
      setPackageName(this@CoreScreenshotTest.packageName)
      setVersionInfo("2.5.6 (2999)")
      setAbiInfo("arm64-v8a")
      setChips(listOf("Kotlin", "Jetpack Compose"))
    }
  }

  @Test
  fun detailHeader() = checkView("detail-$variant") { context ->
    DetailsTitleView(context).apply {
      iconView.setImageResource(R.drawable.ic_logo)
      renderIdentity(AppIdentityHeaderRenderState(label, label, packageName, "2.5.6 (2999)"))
    }
  }

  @Test
  fun librarySheet() {
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      val ready = CountDownLatch(1)
      lateinit var sheet: LibDetailBottomSheetView
      scenario.onActivity { activity ->
        sheet = LibDetailBottomSheetView(themedContext())
        val flipper = sheet.descendants.filterIsInstance<HeightAnimatableViewFlipper>().single()
        flipper.animationDuration = 0
        flipper.inAnimation = null
        flipper.outAnimation = null
        activity.addContentView(sheet, FrameLayout.LayoutParams(720, FrameLayout.LayoutParams.WRAP_CONTENT))
        val message = sheet.context.getString(R.string.not_found)
        sheet.viewTreeObserver.addOnPreDrawListener {
          if (sheet.descendants.filterIsInstance<TextView>().any { it.text == message && it.isShown && it.width > 0 }) {
            ready.countDown()
          }
          true
        }
        sheet.bind(LibraryDetailBottomSheetState.NotFound("libexample.so", LibraryDetailHeaderDisplay(R.drawable.ic_logo, false)))
      }
      check(ready.await(10, TimeUnit.SECONDS)) { "Library sheet did not finish loading" }
      instrumentation.waitForIdleSync()
      checkView("library-$variant") { sheet }
    }
  }

  @Test
  fun referenceChart() = checkView("chart-$variant", height = 480) { context ->
    LibReferenceTreemapView(context).apply {
      val references = listOf(12, 7, 4, 2).mapIndexed { index, count ->
        LibReference("libsample$index.so", null, (1..count).map { "app$it" }.toSet(), NATIVE)
      }
      submitReferences(references)
    }
  }

  @Test
  fun snapshotRow() = checkView(variant) { context ->
    val row = SnapshotDetailItemView(context)
    val library = "libexample_rendering_engine.so"
    row.render(
      SnapshotDetailItemDisplayData(
        item = SnapshotDetailItem(library, library, "", ADDED, NATIVE),
        title = library,
        extra = "arm64-v8a · 128 KiB",
        status = SnapshotDetailItemStatusDisplayData(R.drawable.ic_add, R.color.snapshot_status_added, R.string.snapshot_indicator_added),
        description = library,
        reportText = library,
        ruleChip = null
      )
    )
    row
  }

  private fun themedContext(): Context {
    val config = Configuration().apply {
      setLocale(this@CoreScreenshotTest.locale)
      uiMode = Configuration.UI_MODE_TYPE_NORMAL or night
      densityDpi = 320
      fontScale = scale
    }
    return ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), R.style.AppTheme)
  }

  private fun checkView(name: String, height: Int? = null, create: (Context) -> View) {
    lateinit var actual: Bitmap
    instrumentation.runOnMainSync {
      val context = themedContext()
      val view = create(context)
      if (name != variant) {
        val colors = context.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground))
        view.setBackgroundColor(colors.getColor(0, Color.TRANSPARENT))
        colors.recycle()
      }
      val widthSpec = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
      val heightSpec = height?.let { View.MeasureSpec.makeMeasureSpec(it, View.MeasureSpec.EXACTLY) }
        ?: View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.AT_MOST)
      view.measure(widthSpec, heightSpec)
      view.layout(0, 0, view.measuredWidth, view.measuredHeight)
      actual = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(actual))
    }
    val expected = runCatching {
      instrumentation.context.assets.open("screenshots/$name.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
    }.getOrElse { failure ->
      if (failure !is FileNotFoundException) throw failure
      throw AssertionError("Missing baseline: $name\n" + actual.attachment("$name-actual"))
    }
    if (expected.width != actual.width || expected.height != actual.height) {
      throw AssertionError("$name changed to ${actual.width}x${actual.height}\n" + actual.attachment("$name-actual"))
    }
    val diff = Bitmap.createBitmap(actual.width, actual.height, Bitmap.Config.ARGB_8888)
    var changed = 0
    for (y in 0 until actual.height) {
      for (x in 0 until actual.width) {
        val a = actual.getPixel(x, y)
        val b = expected.getPixel(x, y)
        if ((0..24 step 8).any { abs((a ushr it and 255) - (b ushr it and 255)) > 16 }) {
          diff.setPixel(x, y, Color.MAGENTA)
          changed++
        }
      }
    }
    if (changed > actual.width * actual.height / 200) {
      throw AssertionError(
        "$name changed at $changed pixels\n" + actual.attachment("$name-actual") + diff.attachment("$name-diff")
      )
    }
  }

  private fun Bitmap.attachment(name: String): String {
    val bytes = ByteArrayOutputStream()
    check(compress(Bitmap.CompressFormat.PNG, 100, bytes))
    return "SCREENSHOT $name " + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP) + "\n"
  }
}
