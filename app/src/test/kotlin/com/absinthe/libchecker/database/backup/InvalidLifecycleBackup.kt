package com.absinthe.libchecker.database.backup

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.lifecycle.LifecycleOwner

internal class InvalidLifecycleBackup(
  val activity: ComponentActivity,
  val launcher: ActivityResultLauncher<String>,
  val owner: LifecycleOwner
)
