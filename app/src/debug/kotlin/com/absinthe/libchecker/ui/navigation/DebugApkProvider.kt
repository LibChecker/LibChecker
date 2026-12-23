package com.absinthe.libchecker.ui.navigation

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.File
import java.io.FileNotFoundException

// One pending transfer. The shell writes bytes, only the app can consume them.
// Unlink on open so cancellation and failed parses cannot leave a second APK behind.
class DebugApkProvider : ContentProvider() {
  override fun onCreate() = true

  @Synchronized
  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    val key = uri.pathSegments.singleOrNull()?.takeIf(DebugRoute.UPLOAD::matches) ?: throw FileNotFoundException()
    val directory = File(checkNotNull(context).cacheDir, "debug-apk-inbox")
    val file = File(directory, "$key.apk")
    return when {
      mode == "w" -> {
        directory.mkdirs()
        directory.listFiles()?.forEach { it.delete() }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
      }

      mode == "r" && Binder.getCallingUid() == Process.myUid() ->
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }

      else -> throw FileNotFoundException()
    }
  }

  override fun getType(uri: Uri) = "application/vnd.android.package-archive"
  override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

  companion object {
    fun uri(context: Context, key: String): Uri = Uri.Builder().scheme("content").authority("${context.packageName}.debugapk").appendPath(key).build()
  }
}
