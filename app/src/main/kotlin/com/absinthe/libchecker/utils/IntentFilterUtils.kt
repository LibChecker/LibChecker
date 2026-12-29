package com.absinthe.libchecker.utils

import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageParser
import android.util.TypedValue
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.utils.extensions.declaredApkPaths
import com.absinthe.libchecker.utils.manifest.ANDROID_NS
import com.absinthe.libchecker.utils.manifest.ManifestReader
import com.absinthe.libchecker.utils.manifest.manifestText
import com.absinthe.libchecker.utils.manifest.node
import com.absinthe.libchecker.utils.manifest.visitXml
import io.github.libchecker.kapk.AndroidValue
import io.github.libchecker.kapk.XmlAttribute
import io.github.libchecker.kapk.XmlElementVisitor
import io.github.libchecker.kapk.XmlName
import java.io.File
import kotlinx.coroutines.CancellationException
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
    readApk: (String) -> List<ParsedComponent>? = { parseComponentsFromManifest(it, checkCancellation, onIncomplete) }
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

  internal fun parseComponentsFromManifest(apkPath: String, checkCancelled: () -> Unit = {}, onIncomplete: () -> Unit = {}): List<ParsedComponent>? {
    val bytes = ZipFileCompat(File(apkPath)).use { zip ->
      val entry = zip.getEntry("AndroidManifest.xml") ?: return null
      zip.getInputStream(entry).use { requireNotNull(ManifestReader.getBytesFromInputStream(it, entry.size)) }
    }
    return parseComponentsFromManifest(bytes, checkCancelled, onIncomplete).filter { it.intentFilters.isNotEmpty() }
  }

  internal fun parseComponentsFromManifest(bytes: ByteArray, checkCancelled: () -> Unit = {}, onIncomplete: () -> Unit = {}): List<ParsedComponent> {
    val result = mutableListOf<ParsedComponent>()
    bytes.visitXml(checkCancelled, onIncomplete) { _, tag -> if (tag == "manifest") ComponentFilters(result).root else null }
    return result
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

  private class ComponentFilters(private val result: MutableList<ParsedComponent>) : XmlElementVisitor {
    private var pkg = ""
    private var type = 0
    private var className: String? = null
    private var target: String? = null
    private var icon = 0
    private val filters = mutableListOf<ParsedIntentFilter>()
    private val filter = FilterVisitor(filters)

    override fun attribute(attribute: XmlAttribute) {
      val name = attribute.name.local
      val ns = attribute.name.namespace
      val value = attribute.value
      when {
        name == "name" -> className = value.asString(attribute.raw)
        ns != ANDROID_NS -> return
        name == "targetActivity" -> target = value.asString(attribute.raw)
        name == "icon" && value.type == TypedValue.TYPE_REFERENCE -> icon = value.data
      }
    }

    override fun child(name: XmlName): XmlElementVisitor? = if (name.local == "intent-filter") filter else null

    override fun end() {
      // An activity without filters can supply the icon of a launcher alias.
      if (filters.isNotEmpty() || (type == ACTIVITY && icon != 0)) {
        normalizeClassName(pkg, className)?.let { name ->
          result.add(ParsedComponent(type, name, filters.toList(), icon, normalizeClassName(pkg, target)))
        }
        filters.clear()
      }
      className = null
      target = null
      icon = 0
    }

    private val application = node { _, tag ->
      type = when (tag) {
        "service" -> SERVICE
        "activity", "activity-alias" -> ACTIVITY
        "receiver" -> RECEIVER
        "provider" -> PROVIDER
        else -> return@node null
      }
      this@ComponentFilters
    }
    val root = node(onAttr = { _, name, _, raw, value ->
      if (name == "package") pkg = value.asString(raw).orEmpty()
    }) { _, tag -> if (tag == "application") application else null }
  }

  private class FilterVisitor(private val filters: MutableList<ParsedIntentFilter>) : XmlElementVisitor {
    private var icon = 0
    private val actions = mutableListOf<String>()
    private val categories = mutableListOf<String>()
    private val schemes = mutableListOf<String>()

    private fun values(key: String, list: MutableList<String>) = node(onAttr = { _, name, _, raw, value ->
      if (name == key) value.asString(raw)?.let(list::add)
    })

    private val action = values("name", actions)
    private val category = values("name", categories)
    private val data = values("scheme", schemes)

    override fun attribute(attribute: XmlAttribute) {
      val name = attribute.name.local
      val ns = attribute.name.namespace
      val value = attribute.value
      if (ns == ANDROID_NS && name == "icon" && value.type == TypedValue.TYPE_REFERENCE) icon = value.data
    }

    override fun child(name: XmlName): XmlElementVisitor? = when (name.local) {
      "action" -> action
      "category" -> category
      "data" -> data
      else -> null
    }

    override fun end() {
      filters.add(ParsedIntentFilter(actions.toList(), categories.toList(), schemes.toList(), icon))
      actions.clear()
      categories.clear()
      schemes.clear()
      icon = 0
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

  private fun AndroidValue?.asString(raw: String?): String? {
    if (this == null || type == TypedValue.TYPE_NULL) {
      return raw
    }
    return if (type == TypedValue.TYPE_STRING) {
      text
    } else {
      raw ?: manifestText()
    }
  }
}
