package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.ApplicationInfo

fun interface ExportIconSource {
  fun png(application: ApplicationInfo): ByteArray
}
