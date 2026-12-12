package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.ActivityInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.ParsedComponent
import com.absinthe.libchecker.utils.actionsByComponent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun indexActions(components: Sequence<ParsedComponent>): Map<Pair<Int, String>, List<String>> {
  return components.actionsByComponent().mapValues { (_, actions) -> actions.sorted() }
}

internal suspend fun parseIntentActions(packageInfo: PackageInfo, issues: ExportIssues): Map<Pair<Int, String>, List<String>> {
  val components = IntentFilterUtils.readComponents(packageInfo, currentCoroutineContext()::ensureActive) {
    issues.missing.add("manifest")
  }
  return indexActions(components)
}

internal suspend fun buildComponents(
  packageInfo: PackageInfo,
  reader: ExportPackageReader,
  parsedActions: Map<Pair<Int, String>, List<String>>
): ComponentsExport {
  return ComponentsExport(
    activities = (reader.components("activities", PackageManager.GET_ACTIVITIES) ?: packageInfo).activities.orEmpty().map {
      buildComponent(packageInfo, it, "activity", "activities", parsedActions[ACTIVITY to it.name].orEmpty())
    },
    services = (reader.components("services", PackageManager.GET_SERVICES) ?: packageInfo).services.orEmpty().map {
      buildComponent(packageInfo, it, "service", "services", parsedActions[SERVICE to it.name].orEmpty())
    },
    receivers = (reader.components("receivers", PackageManager.GET_RECEIVERS) ?: packageInfo).receivers.orEmpty().map {
      buildComponent(packageInfo, it, "receiver", "receivers", parsedActions[RECEIVER to it.name].orEmpty())
    },
    providers = (reader.components("providers", PackageManager.GET_PROVIDERS) ?: packageInfo).providers.orEmpty().map {
      buildComponent(packageInfo, it, "provider", "providers", parsedActions[PROVIDER to it.name].orEmpty())
    }
  )
}

private fun buildComponent(
  packageInfo: PackageInfo,
  info: ComponentInfo,
  typeName: String,
  sectionName: String,
  actions: List<String>
): ComponentExport {
  val componentName = info.name.orEmpty()

  return ComponentExport(
    type = typeName,
    section = sectionName,
    name = componentName,
    shortName = shortenComponentName(packageInfo.packageName, componentName),
    exported = info.exported,
    enabled = info.enabled,
    permission = readComponentPermission(info),
    process = shortenProcessName(packageInfo.packageName, info.processName),
    authorities = (info as? ProviderInfo)?.authority,
    targetActivity = (info as? ActivityInfo)?.targetActivity,
    label = info.nonLocalizedLabel?.toString()?.takeIf { it.isNotBlank() },
    labelRef = null,
    actions = actions,
    metaData = buildMetaData(info.metaData),
    sdk = null
  )
}

private fun readComponentPermission(info: ComponentInfo): String? {
  return when (info) {
    is ActivityInfo -> info.permission
    is ServiceInfo -> info.permission
    is ProviderInfo -> info.readPermission ?: info.writePermission
    else -> null
  }?.takeIf { it.isNotBlank() }
}

@Suppress("DEPRECATION")
internal fun buildMetaData(bundle: Bundle?): List<MetaDataItemExport> {
  bundle ?: return emptyList()
  return bundle.keySet().map { key ->
    val value = bundle.get(key)
    val resourceId = (value as? Int)?.takeIf { it != 0 }
    MetaDataItemExport(
      name = key,
      value = value?.toString(),
      resourceId = resourceId,
      hasResourceReference = resourceId != null,
      resolvedFromResource = false
    )
  }.sortedBy { it.name }
}

private fun shortenComponentName(packageName: String, componentName: String): String? {
  return componentName
    .takeIf { it.isNotBlank() }
    ?.let {
      if (it.startsWith("$packageName.")) {
        it.substring(packageName.length + 1)
      } else {
        it
      }
    }
}

private fun shortenProcessName(packageName: String, processName: String?): String? {
  val value = processName?.takeIf { it.isNotBlank() && it != packageName } ?: return null
  return when {
    value.startsWith("$packageName:") -> value.removePrefix(packageName)
    value.startsWith("$packageName.") -> value.removePrefix(packageName)
    else -> value
  }
}
