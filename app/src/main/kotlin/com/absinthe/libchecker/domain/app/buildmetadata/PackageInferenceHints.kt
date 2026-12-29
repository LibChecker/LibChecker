package com.absinthe.libchecker.domain.app.buildmetadata

import android.content.pm.PackageInfo

internal fun KotlinVersionInferenceHints.Companion.from(
  packageInfo: PackageInfo,
  componentPackageInfo: PackageInfo? = null
): KotlinVersionInferenceHints {
  val packageName = packageInfo.packageName.orEmpty()
  val components = componentPackageInfo ?: packageInfo
  val entryPointClassNames = buildSet<String> {
    packageInfo.applicationInfo?.className?.let { add(it.qualifyClassName(packageName)) }
    components.applicationInfo?.className?.let { add(it.qualifyClassName(packageName)) }
    components.activities.orEmpty().forEach { activity ->
      activity.name?.let { add(it.qualifyClassName(packageName)) }
      activity.targetActivity?.let { add(it.qualifyClassName(packageName)) }
    }
    components.services.orEmpty().forEach { service ->
      service.name?.let { add(it.qualifyClassName(packageName)) }
    }
    components.receivers.orEmpty().forEach { receiver ->
      receiver.name?.let { add(it.qualifyClassName(packageName)) }
    }
    components.providers.orEmpty().forEach { provider ->
      provider.name?.let { add(it.qualifyClassName(packageName)) }
    }
    components.instrumentation.orEmpty().forEach { instrumentation ->
      instrumentation.name?.let { add(it.qualifyClassName(packageName)) }
    }
  }.filterTo(linkedSetOf(), String::isNotBlank)
  return KotlinVersionInferenceHints(packageName, entryPointClassNames)
}

private fun String.qualifyClassName(packageName: String): String {
  return when {
    startsWith('.') -> "$packageName$this"
    '.' !in this && packageName.isNotBlank() -> "$packageName.$this"
    else -> this
  }
}
