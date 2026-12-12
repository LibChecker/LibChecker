package com.absinthe.libchecker.data.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.model.PackageDisplayChange
import kotlinx.coroutines.flow.StateFlow

interface AppDataSource {

  val applicationRevision: StateFlow<Long>
  val displayChanges: StateFlow<PackageDisplayChange>

  fun getApplicationList(forceUpdate: Boolean = false): List<PackageInfo>

  fun getApplicationMap(forceUpdate: Boolean = false): Map<String, PackageInfo>

  fun refreshApplicationMap(knownPackages: Set<String>): Map<String, PackageInfo>

  fun getApplicationCount(forceUpdate: Boolean = false): Int

  fun getRandomApplicationInfo(forceUpdate: Boolean = false): ApplicationInfo?

  fun getApexPackageNames(): Set<String>

  fun updateApplications(changes: List<PackageChangeState>): List<PackageChangeState>

  fun refreshPackageStates(names: Set<String>)
}
