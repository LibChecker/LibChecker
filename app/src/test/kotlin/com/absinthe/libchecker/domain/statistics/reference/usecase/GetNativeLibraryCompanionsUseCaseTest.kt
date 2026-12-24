package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.app.list.model.InstalledPackageState
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Request
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Result
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GetNativeLibraryCompanionsUseCaseTest {

  @Test
  fun componentsCommonInEveryAppRankBelowTheDistinctiveOne() {
    val withLibrary = List(8) { "library.app$it" }
    val others = List(92) { "other.app$it" }
    val result = find(
      withLibrary.mapIndexed { index, name ->
        app(name, services = if (index < 7) listOf(EXAMPLE, COMMON) else emptyList())
      } + others.mapIndexed { index, name ->
        app(name, services = listOfNotNull(EXAMPLE.takeIf { index == 0 }, COMMON.takeIf { index < 85 }))
      },
      withLibrary
    )

    assertEquals(8, result.libraryAppCount)
    assertEquals(92, result.otherAppCount)
    assertEquals(listOf(EXAMPLE, COMMON), result.companions.map { it.name })
    val example = result.companions.first()
    assertEquals(withLibrary.take(7).toSet(), example.withBoth)
    assertEquals(setOf("library.app7"), example.libraryOnly)
    assertEquals(setOf("other.app0"), example.componentOnly)
    assertEquals(8, example.libraryAppCount)
    assertEquals(92, example.otherAppCount)
    assertEquals(85, result.companions.last().componentOnly.size)
  }

  @Test
  fun anAppCountsOnceAndTypesStaySeparate() {
    val apps = listOf("app.one", "app.two").map {
      app(it, services = listOf(EXAMPLE, EXAMPLE), activities = listOf(EXAMPLE))
    }
    val result = find(apps, listOf("app.one", "app.two"))

    assertEquals(setOf(SERVICE, ACTIVITY), result.companions.map { it.type }.toSet())
    assertEquals(2, result.companions.size)
    assertTrue(result.companions.all { it.withBoth.size == 2 && it.otherAppCount == 0 })
  }

  @Test
  fun aComponentOfASingleLibraryAppIsKeptOnlyWhenNoSecondAppExists() {
    val apps = listOf(
      app("app.one", services = listOf(EXAMPLE)),
      app("app.two"),
      app("other.app", services = listOf(COMMON))
    )

    assertTrue(find(apps, listOf("app.one", "app.two")).companions.isEmpty())
    assertEquals(listOf(EXAMPLE), find(apps, listOf("app.one")).companions.map { it.name })
    assertTrue(find(apps, emptyList()).companions.isEmpty())
  }

  @Test
  fun unreadableAppsLeaveBothCountsOfTheirType() {
    val apps = listOf("app.one", "app.two", "app.three", "other.one", "other.two").map {
      app(it, services = listOf(EXAMPLE), activities = listOf(COMMON))
    }
    val result = find(apps, listOf("app.one", "app.two", "app.three"), unreadableServices = setOf("app.three", "other.two"))

    val service = result.companions.single { it.type == SERVICE }
    assertEquals(2, service.libraryAppCount)
    assertEquals(1, service.otherAppCount)
    assertTrue(service.libraryOnly.isEmpty())
    val activity = result.companions.single { it.type == ACTIVITY }
    assertEquals(3, activity.libraryAppCount)
    assertEquals(2, activity.otherAppCount)
  }

  @Test
  fun systemAppsFollowTheReferenceSetting() {
    val apps = listOf(
      app("app.one", services = listOf(EXAMPLE)),
      app("app.two", services = listOf(EXAMPLE)),
      app("system.app", services = listOf(EXAMPLE), system = true)
    )
    val library = listOf("app.one", "app.two")

    val hidden = find(apps, library, showSystemApps = false)
    assertEquals(0, hidden.otherAppCount)
    assertTrue(hidden.companions.single().componentOnly.isEmpty())
    val shown = find(apps, library)
    assertEquals(1, shown.otherAppCount)
    assertEquals(setOf("system.app"), shown.companions.single().componentOnly)
  }

  private fun find(
    apps: List<PackageInfo>,
    libraryPackages: List<String>,
    showSystemApps: Boolean = true,
    unreadableServices: Set<String> = emptySet()
  ): Result = runBlocking {
    val repository = FixedInstalledAppRepository(apps, unreadableServices)
    GetNativeLibraryCompanionsUseCase(repository, ComputeLibReferenceUseCase(repository, EmptyRuleCatalog), EmptyRuleCatalog)
      .invoke(Request(libraryPackages.toSet(), showSystemApps))
  }

  private fun app(
    name: String,
    services: List<String> = emptyList(),
    activities: List<String> = emptyList(),
    system: Boolean = false
  ) = PackageInfo().apply {
    packageName = name
    applicationInfo = ApplicationInfo().apply { flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0 }
    this.services = services.map { ServiceInfo().apply { this.name = it } }.toTypedArray()
    this.activities = activities.map { ActivityInfo().apply { this.name = it } }.toTypedArray()
  }

  private companion object {
    const val EXAMPLE = "sdk.ExampleSyncService"
    const val COMMON = "sdk.CommonService"
  }
}

private class FixedInstalledAppRepository(
  private val apps: List<PackageInfo>,
  private val unreadableServices: Set<String>
) : InstalledAppRepository {
  override val applicationRevision = MutableStateFlow(0L)
  override val packageChanges: SharedFlow<List<PackageChangeState>> = MutableSharedFlow()

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> = apps

  override fun getInstalledPackages(flags: Int): List<PackageInfo> = if (flags == PackageManager.GET_SERVICES) {
    apps.filterNot { it.packageName in unreadableServices }
  } else {
    apps
  }

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> = apps.associateBy { it.packageName }

  override fun getApplicationCount(forceUpdate: Boolean): Int = apps.size

  override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? = null

  override fun getApexPackageNames(): Set<String> = emptySet()

  override fun getPackageInfo(
    packageName: String,
    flags: Int,
    resolveFrozenArchiveInfo: Boolean
  ): PackageInfo? = null

  override fun isPackageInstalled(packageName: String): Boolean = false

  override fun isPackagePreinstalled(packageName: String): Boolean = false

  override fun getInstallSource(packageName: String): AppInstallSource? = null

  override fun getPermissions(packageName: String): List<String> = emptyList()

  override fun getPackageState(packageName: String): InstalledPackageState = InstalledPackageState(packageInfo = null, isFrozen = false)
}
