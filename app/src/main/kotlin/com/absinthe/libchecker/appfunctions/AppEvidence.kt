package com.absinthe.libchecker.appfunctions

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.feature.PackageFeatureEvidence
import com.absinthe.libchecker.domain.app.feature.readPackageFeatures
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getPermissionsList
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koin.android.ext.android.get

internal suspend fun BaseAppFunctionService.analyzeEvidence(
  info: PackageInfo,
  item: LCItem,
  category: String,
  installed: InstalledAppRepository
): List<EvidenceRecord> {
  if (category != "features") referenceOption(category)
  if (item.isArchived) {
    throw AppFunctionInvalidArgumentException("Archived app has no installed payload to analyze")
  }
  val results = when (category) {
    "features" -> {
      val evidence = readPackageFeatures(AnalysisSource.Installed(info), installed, get())
      val source = if (OsUtils.atLeastR()) installed.getInstallSource(info.packageName) else null
      buildList {
        addAll(evidence.toEvidence())
        if (source?.installingPackageName != null) {
          add(EvidenceRecord(category, "install_source", source.initiatingPackageName.orEmpty(), ""))
        }
      }
    }

    "native" -> {
      val rules = get<RuleCatalog>()
      val source = AnalysisSource.Installed(info)
      val context = currentCoroutineContext()
      val libraries = NativeLibraryAnalyzer.sourceLibraryNames(info, item.abi.toInt(), context::ensureActive)
      libraries.flatMap { (abi, names) ->
        context.ensureActive()
        val matches = rules.getNativeRules(names, source) {}
        names.map { EvidenceRecord(category, it, abi, matches[it]?.label.orEmpty()) }
      }
    }

    "permissions" -> {
      val permissions = installed.getPackageInfo(info.packageName, PackageManager.GET_PERMISSIONS)
        ?: throw AppFunctionElementNotFoundException("Package became unavailable: ${info.packageName}")
      permissions.getPermissionsList().map { EvidenceRecord(category, it, "declared", "") }
    }

    else -> {
      val type = when (category) {
        "services" -> SERVICE
        "activities" -> ACTIVITY
        "receivers" -> RECEIVER
        else -> PROVIDER
      }
      val packageInfo = installed.getPackageInfo(info.packageName, PackageUtils.getComponentPackageInfoFlag(type))
        ?: throw AppFunctionElementNotFoundException("Package became unavailable: ${info.packageName}")
      val rules = get<RuleCatalog>()
      PackageUtils.getComponentStringList(packageInfo, type, false).map {
        currentCoroutineContext().ensureActive()
        EvidenceRecord(category, it, "", rules.getRule(it, type, true)?.label.orEmpty())
      }
    }
  }
  return results.sortedWith(compareBy({ it.name }, { it.value }))
}

internal fun PackageFeatureEvidence.toEvidence(): List<EvidenceRecord> = buildList {
  fun record(name: String, version: String? = null) {
    add(EvidenceRecord("features", name, version.orEmpty(), ""))
  }
  record("application")
  for ((name, flag) in featureNames) {
    if (flag == Features.COMPOSE_MULTIPLATFORM_RESOURCES) {
      if (hasComposeResources) record(name)
    } else if (flags and flag != 0) {
      val version = when (flag) {
        Features.KOTLIN_USED -> kotlin.kotlinVersion
        Features.JETPACK_COMPOSE -> compose
        Features.AGP -> agp
        else -> null
      }
      record(name, version)
    }
  }
  if (flags and Features.PLAY_SIGNING != 0) record("play_signing")
  if (fonts.isNotEmpty()) record("bundled_fonts")
  if (appFunctions.isNotEmpty()) record("app_function")
  if (isPageSizeCompat) record("16kb_compatibility")
}
