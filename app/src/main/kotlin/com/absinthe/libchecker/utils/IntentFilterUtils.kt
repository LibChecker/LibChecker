package com.absinthe.libchecker.utils

import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageParser
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.utils.extensions.declaredApkPaths
import com.absinthe.libchecker.utils.manifest.ManifestReader
import java.io.File
import kotlinx.coroutines.CancellationException
import pxb.android.Res_value
import pxb.android.axml.AxmlReader
import pxb.android.axml.AxmlVisitor
import pxb.android.axml.NodeVisitor
import timber.log.Timber

data class ParsedComponent(
  @LibType val type: Int,
  val className: String,
  val intentFilters: List<ParsedIntentFilter>,
  val icon: Int = 0,
  val targetActivity: String? = null
) {
  internal val actions: Sequence<String>
    get() = intentFilters.asSequence().flatMap { it.actions }
}

data class ParsedIntentFilter(
  val actions: List<String>,
  val categories: List<String>,
  val dataSchemes: List<String>,
  val icon: Int = 0
)

// Preserve declaration order for first-match rule lookups, including repeated declarations across splits.
internal fun Sequence<ParsedComponent>.actionsByComponent(): Map<Pair<Int, String>, Set<String>> {
  val actions = mutableMapOf<Pair<Int, String>, MutableSet<String>>()
  for (component in this) {
    val merged = actions.getOrPut(component.type to component.className) { linkedSetOf() }
    merged.addAll(component.actions)
  }
  return actions
}

object IntentFilterUtils {

  internal fun readComponents(
    packageInfo: PackageInfo,
    checkCancellation: () -> Unit,
    onIncomplete: () -> Unit = {}
  ): Sequence<ParsedComponent> {
    return readComponents(AnalysisSource.Installed(packageInfo), checkCancellation, onIncomplete)
  }

  internal fun readComponents(
    source: AnalysisSource,
    checkCancellation: () -> Unit,
    onIncomplete: () -> Unit = {}
  ): Sequence<ParsedComponent> = sequence {
    if (source is AnalysisSource.Preview || source.info.applicationInfo?.sourceDir == null) {
      onIncomplete()
      return@sequence
    }
    if (source.trustedInstallation()) {
      yieldAll(readComponents(source.info.declaredApkPaths(), checkCancellation, onIncomplete))
      return@sequence
    }
    val members = source.resolveApks(checkCancellation)
    if (!members.complete) onIncomplete()
    yieldAll(readComponents(members.files.map(File::getPath), checkCancellation, onIncomplete))
    if (members.complete && !members.revision.isCurrent()) onIncomplete()
  }

  internal fun readComponents(
    paths: List<String>,
    checkCancellation: () -> Unit = {},
    onIncomplete: () -> Unit = {},
    requireProviders: Boolean = true,
    readFallback: (String) -> List<ParsedComponent>? = ::parseComponentsWithPackageParser,
    readApk: (String) -> List<ParsedComponent>? = ::parseComponentsFromManifest
  ): Sequence<ParsedComponent> = paths.asSequence().flatMap { path ->
    checkCancellation()
    var usedFallback = false
    val components = runCatching {
      try {
        readApk(path)
      } catch (failure: Exception) {
        logParseFailure("manifest", path, failure)
        checkCancellation()
        usedFallback = true
        readFallback(path)
      }
    }.getOrElse { failure ->
      // The hidden PackageParser fallback may be unavailable on this system.
      if (failure is CancellationException || (failure !is Exception && failure !is LinkageError)) throw failure
      Timber.w(failure, "Unable to read components from %s", path)
      null
    }
    // PackageParser recovers receiver, activity and service filters, but not providers.
    if (components == null || (usedFallback && requireProviders)) onIncomplete()
    components.orEmpty()
  }

  private fun parseComponentsFromManifest(apkPath: String): List<ParsedComponent>? {
    val bytes = ZipFileCompat(File(apkPath)).use { zip ->
      val entry = zip.getEntry("AndroidManifest.xml") ?: return null
      zip.getInputStream(entry).use { requireNotNull(ManifestReader.getBytesFromInputStream(it, entry.size)) }
    }
    return parseComponentsFromManifest(bytes).filter { it.intentFilters.isNotEmpty() }
  }

  internal fun parseComponentsFromManifest(bytes: ByteArray): List<ParsedComponent> {
    val parsedComponents = mutableListOf<ParsedComponent>()
    AxmlReader(bytes).accept(object : AxmlVisitor() {
      override fun child(ns: String?, name: String?): NodeVisitor? {
        return if (name == TAG_MANIFEST) {
          ManifestTagVisitor(parsedComponents)
        } else {
          null
        }
      }
    })
    return parsedComponents
  }

  private fun parseComponentsWithPackageParser(apkPath: String): List<ParsedComponent>? {
    val parsedComponents = mutableListOf<ParsedComponent>()

    val parser = PackageParser()
    val pkg = runCatching {
      parser.parsePackage(
        File(apkPath),
        PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES
      )
    }.onFailure {
      logParseFailure("APK", apkPath, it)
    }.getOrNull() ?: return null

    val allComponents = mutableListOf<Pair<Int, List<PackageParser.Component<*>>>>()
    allComponents.add(ACTIVITY to pkg.activities)
    allComponents.add(RECEIVER to pkg.receivers)
    allComponents.add(SERVICE to pkg.services)

    allComponents.forEach {
      val (type, components) = it
      components.forEach { component ->
        if (component.intents.isNullOrEmpty()) return@forEach

        val intentFilters = component.intents.map { parseIntentFilter(it) }
        parsedComponents.add(
          ParsedComponent(
            type = type,
            className = component.className,
            intentFilters = intentFilters
          )
        )
      }
    }

    return parsedComponents
  }

  private class ManifestTagVisitor(
    private val parsedComponents: MutableList<ParsedComponent>
  ) : NodeVisitor() {
    private var packageName = ""

    override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value?) {
      if (name == ATTR_PACKAGE) {
        packageName = value.asString(raw).orEmpty()
      }
      super.attr(ns, name, resourceId, raw, value)
    }

    override fun child(ns: String?, name: String?): NodeVisitor? {
      return if (name == TAG_APPLICATION) {
        ApplicationTagVisitor(parsedComponents) { packageName }
      } else {
        null
      }
    }
  }

  private class ApplicationTagVisitor(
    private val parsedComponents: MutableList<ParsedComponent>,
    private val packageName: () -> String
  ) : NodeVisitor() {

    override fun child(ns: String?, name: String?): NodeVisitor? {
      return when (name) {
        TAG_SERVICE -> ComponentTagVisitor(SERVICE, parsedComponents, packageName)
        TAG_ACTIVITY, TAG_ACTIVITY_ALIAS -> ComponentTagVisitor(ACTIVITY, parsedComponents, packageName)
        TAG_RECEIVER -> ComponentTagVisitor(RECEIVER, parsedComponents, packageName)
        TAG_PROVIDER -> ComponentTagVisitor(PROVIDER, parsedComponents, packageName)
        else -> null
      }
    }
  }

  private class ComponentTagVisitor(
    @LibType private val type: Int,
    private val parsedComponents: MutableList<ParsedComponent>,
    private val packageName: () -> String
  ) : NodeVisitor() {
    private var className: String? = null
    private var targetActivity: String? = null
    private var icon = 0
    private val intentFilters = mutableListOf<ParsedIntentFilter>()

    override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value?) {
      if (name == ATTR_NAME) {
        className = value.asString(raw)
      } else if (ns == ANDROID_NAMESPACE) {
        when (name) {
          "targetActivity" -> targetActivity = value.asString(raw)
          "icon" -> if (value?.type == Res_value.TYPE_REFERENCE) icon = value.data
        }
      }
      super.attr(ns, name, resourceId, raw, value)
    }

    override fun child(ns: String?, name: String?): NodeVisitor? {
      return if (name == TAG_INTENT_FILTER) {
        IntentFilterTagVisitor(intentFilters)
      } else {
        null
      }
    }

    override fun end() {
      val normalizedClassName = normalizeClassName(packageName(), className)
      // An activity without filters can supply the icon of a launcher alias.
      if (normalizedClassName != null && (intentFilters.isNotEmpty() || (type == ACTIVITY && icon != 0))) {
        parsedComponents.add(
          ParsedComponent(
            type = type,
            className = normalizedClassName,
            intentFilters = intentFilters.toList(),
            icon = icon,
            targetActivity = normalizeClassName(packageName(), targetActivity)
          )
        )
      }
      super.end()
    }
  }

  private class IntentFilterTagVisitor(
    private val intentFilters: MutableList<ParsedIntentFilter>
  ) : NodeVisitor() {
    private val actions = mutableListOf<String>()
    private val categories = mutableListOf<String>()
    private val dataSchemes = mutableListOf<String>()
    private var icon = 0

    override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value?) {
      if (ns == ANDROID_NAMESPACE && name == "icon" && value?.type == Res_value.TYPE_REFERENCE) icon = value.data
      super.attr(ns, name, resourceId, raw, value)
    }

    override fun child(ns: String?, name: String?): NodeVisitor? {
      return when (name) {
        TAG_ACTION -> NamedValueTagVisitor(actions)
        TAG_CATEGORY -> NamedValueTagVisitor(categories)
        TAG_DATA -> DataTagVisitor(dataSchemes)
        else -> null
      }
    }

    override fun end() {
      intentFilters.add(
        ParsedIntentFilter(
          actions = actions.toList(),
          categories = categories.toList(),
          dataSchemes = dataSchemes.toList(),
          icon = icon
        )
      )
      super.end()
    }
  }

  private class NamedValueTagVisitor(
    private val values: MutableList<String>
  ) : NodeVisitor() {

    override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value?) {
      if (name == ATTR_NAME) {
        value.asString(raw)?.let(values::add)
      }
      super.attr(ns, name, resourceId, raw, value)
    }
  }

  private class DataTagVisitor(
    private val dataSchemes: MutableList<String>
  ) : NodeVisitor() {

    override fun attr(ns: String?, name: String?, resourceId: Int, raw: String?, value: Res_value?) {
      if (name == ATTR_SCHEME) {
        value.asString(raw)?.let(dataSchemes::add)
      }
      super.attr(ns, name, resourceId, raw, value)
    }
  }

  private fun parseIntentFilter(filter: IntentFilter): ParsedIntentFilter {
    val actions = mutableListOf<String>()
    val categories = mutableListOf<String>()
    val dataSchemes = mutableListOf<String>()

    val actionsIter = filter.actionsIterator()
    while (actionsIter.hasNext()) {
      actions.add(actionsIter.next())
    }

    val categoriesIter = filter.categoriesIterator()
    if (categoriesIter != null) {
      while (categoriesIter.hasNext()) {
        categories.add(categoriesIter.next())
      }
    }

    val count = filter.countDataSchemes()
    for (i in 0 until count) {
      filter.getDataScheme(i)?.let { dataSchemes.add(it) }
    }

    return ParsedIntentFilter(actions, categories, dataSchemes)
  }

  private fun normalizeClassName(packageName: String, className: String?): String? {
    if (className.isNullOrBlank()) {
      return null
    }
    return when {
      className.startsWith(".") -> packageName + className
      "." in className -> className
      packageName.isNotBlank() -> "$packageName.$className"
      else -> className
    }
  }

  private fun logParseFailure(source: String, apkPath: String, throwable: Throwable) {
    if (throwable is CancellationException) throw throwable
    Timber.d(
      "Failed to parse intent filters from $source: $apkPath " +
        "(${throwable::class.java.simpleName}: ${throwable.message})"
    )
  }

  private fun Res_value?.asString(raw: String?): String? {
    if (this == null || type == Res_value.TYPE_NULL) {
      return raw
    }
    return if (type == Res_value.TYPE_STRING) {
      toString()
    } else {
      raw ?: toString()
    }
  }

  private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
  private const val TAG_MANIFEST = "manifest"
  private const val TAG_APPLICATION = "application"
  private const val TAG_SERVICE = "service"
  private const val TAG_ACTIVITY = "activity"
  private const val TAG_ACTIVITY_ALIAS = "activity-alias"
  private const val TAG_RECEIVER = "receiver"
  private const val TAG_PROVIDER = "provider"
  private const val TAG_INTENT_FILTER = "intent-filter"
  private const val TAG_ACTION = "action"
  private const val TAG_CATEGORY = "category"
  private const val TAG_DATA = "data"
  private const val ATTR_PACKAGE = "package"
  private const val ATTR_NAME = "name"
  private const val ATTR_SCHEME = "scheme"
}
