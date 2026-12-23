package com.absinthe.libchecker.domain.app.detail.action

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.ParcelFileDescriptor
import android.util.TypedValue
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IconShareFileInstrumentedTest {
  @Test
  @SdkSuppress(minSdkVersion = 31)
  fun samePathInBaseCannotShadowTheResourceOwnedByASplit() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val value = TypedValue()
    context.resources.getValue(R.drawable.pic_logo, value, true)
    // Put a decoy in the base. Only the split (the real APK) owns the resource table.
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
      zip.putNextEntry(ZipEntry(value.string.toString()))
      Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, zip)
    }
    val base = "/data/local/tmp/lc-icon-${UUID.randomUUID()}.apk"
    fun shell(command: String) {
      ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { assertEquals(-1, it.read()) }
    }
    try {
      val (out, input) = instrumentation.uiAutomation.executeShellCommandRw("tee $base")
      ParcelFileDescriptor.AutoCloseInputStream(out).use { echo ->
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { bytes.writeTo(it) }
        assertArrayEquals(bytes.toByteArray(), echo.readBytes())
      }
      shell("chmod 644 $base")
      assertEquals(bytes.size().toLong(), File(base).length())
      val info = ApplicationInfo(context.applicationInfo).apply {
        icon = R.drawable.pic_logo
        splitSourceDirs = arrayOf(sourceDir)
        splitPublicSourceDirs = splitSourceDirs
        sourceDir = base
        publicSourceDir = base
      }
      val uri = prepareIconShare(context, ColorDrawable(Color.RED), IconSource(info.packageName, info))
      try {
        val actual = context.contentResolver.openInputStream(uri).use { checkNotNull(BitmapFactory.decodeStream(it)) }
        val original = context.resources.openRawResource(info.icon).use { checkNotNull(BitmapFactory.decodeStream(it)) }
        assertEquals(original.width, actual.width)
        assertEquals(original.height, actual.height)
      } finally {
        context.contentResolver.delete(uri, null, null)
      }
    } finally {
      shell("rm -f $base")
    }
  }

  @Test
  fun inlineCompositeKeepsOverlayForForegroundAndFullIcon() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = ApplicationInfo(context.applicationInfo).apply { icon = R.drawable.ic_test_composite_adaptive }
    for (layer in listOf("foreground", null)) {
      val icon = checkNotNull(context.getDrawable(info.icon))
      val uri = prepareIconShare(context, icon, IconSource(info.packageName, info, layer))
      try {
        val result = context.contentResolver.openInputStream(uri).use { checkNotNull(BitmapFactory.decodeStream(it)) }
        assertEquals(Color.rgb(18, 171, 52), result.getPixel(result.width / 2, result.height / 2))
      } finally {
        context.contentResolver.delete(uri, null, null)
      }
    }
  }

  @Test
  fun bitmapWrappersKeepSourceDimensionsAndInsetPadding() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val original = context.resources.openRawResource(R.drawable.pic_logo).use { checkNotNull(BitmapFactory.decodeStream(it)) }
    for (id in listOf(R.drawable.ic_test_bitmap_wrapper, R.drawable.ic_test_inset_icon)) {
      val info = ApplicationInfo(context.applicationInfo).apply { icon = id }
      val uri = prepareIconShare(context, checkNotNull(context.getDrawable(id)), IconSource(info.packageName, info))
      try {
        val bitmap = context.contentResolver.openInputStream(uri).use { checkNotNull(BitmapFactory.decodeStream(it)) }
        assertEquals(original.width, bitmap.width)
        assertEquals(original.height, bitmap.height)
        if (id == R.drawable.ic_test_inset_icon) {
          assertEquals(Color.TRANSPARENT, bitmap.getPixel(bitmap.width / 5, bitmap.height / 2))
          assertEquals(255, Color.alpha(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)))
        }
      } finally {
        context.contentResolver.delete(uri, null, null)
      }
    }
  }

  @Test
  fun shareAndSaveUseSourcePixelsEvenWhenPreviewIsDifferent() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = ApplicationInfo(context.applicationInfo).apply { icon = R.drawable.pic_logo }
    val source = IconSource(info.packageName, info)
    val original = context.resources.openRawResource(info.icon).use { checkNotNull(BitmapFactory.decodeStream(it)) }
    val resolver = context.contentResolver
    val first = prepareIconShare(context, ColorDrawable(Color.RED), source)
    val second = prepareIconShare(context, ColorDrawable(Color.BLUE), source)
    val target = File.createTempFile("icon-export", ".png", context.cacheDir)
    try {
      assertNotEquals(first, second)
      assertEquals("image/png", resolver.getType(first))
      val bytes = checkNotNull(resolver.openInputStream(first)).use { it.readBytes() }
      val decoded = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
      assertEquals(original.width, decoded.width)
      assertEquals(original.height, decoded.height)
      assertEquals(original.getPixel(original.width / 2, original.height / 2), decoded.getPixel(decoded.width / 2, decoded.height / 2))
      val destination = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
      saveSharedIcon(context, first, destination)
      assertArrayEquals(bytes, target.readBytes())
    } finally {
      target.delete()
      resolver.delete(first, null, null)
      resolver.delete(second, null, null)
    }
  }
}
