package com.absinthe.libchecker.data.app.export

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import com.absinthe.libchecker.domain.app.list.export.ExportIconSource
import java.io.ByteArrayOutputStream

internal class AndroidExportIconSource(private val packages: PackageManager) : ExportIconSource {
  override fun png(application: ApplicationInfo): ByteArray {
    val bitmap = packages.getApplicationIcon(application).toBitmap(128, 128, Bitmap.Config.ARGB_8888)
    val buffer = ByteArrayOutputStream()
    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, buffer) && buffer.size() > 0)
    return buffer.toByteArray()
  }
}
