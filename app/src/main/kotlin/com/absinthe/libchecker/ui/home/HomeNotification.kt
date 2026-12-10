package com.absinthe.libchecker.ui.home

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.absinthe.libchecker.domain.home.ui.MainActivity

internal fun Context.homeNotificationIntent(action: String? = null, flags: Int = 0): PendingIntent {
  val intent = Intent(this, MainActivity::class.java)
    .setAction(action)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or flags)
}
