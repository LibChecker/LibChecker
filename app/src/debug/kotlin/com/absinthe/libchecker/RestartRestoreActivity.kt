package com.absinthe.libchecker

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.database.backup.RoomBackup
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotDatabaseBackupUseCase
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import org.koin.core.parameter.parametersOf

// Android force-stops the target when instrumentation dies. Run the real restart outside that runner.
class RestartRestoreActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    packageManager.setComponentEnabledSetting(
      componentName,
      PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
      PackageManager.DONT_KILL_APP
    )
    lifecycleScope.launch {
      val restore = GlobalContext.get().get<RestoreSnapshotDatabaseBackupUseCase> { parametersOf(RoomBackup(applicationContext)) }
      restore(Uri.fromFile(getDatabasePath("restart-source")), cacheDir)
    }
  }
}
