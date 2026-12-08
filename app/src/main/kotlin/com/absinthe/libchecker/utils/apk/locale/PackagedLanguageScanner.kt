package com.absinthe.libchecker.utils.apk.locale

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.apk.isMatchingApkSet
import com.absinthe.libchecker.utils.apk.readApkIdentity
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.ManifestReader
import java.io.EOFException
import java.util.BitSet
import java.util.zip.ZipEntry

data class PackagedLanguageCoverage(
  val defaultStringCount: Int,
  val defaultOnlyStringCount: Int,
  val languages: List<PackagedLanguageRow>,
  val incomplete: Boolean,
  val declarationsIncomplete: Boolean,
  val defaultLanguageTag: String? = null
) {
  val coverageStringCount: Int get() = defaultStringCount - defaultOnlyStringCount
}

data class PackagedLanguageRow(val languageTag: String, val coveredStringCount: Int?)

private const val MAX_LANGUAGES = 4096
private const val TABLE_BYTE_BUDGET = 256L * 1024 * 1024

internal object PackagedLanguageScanner {
  fun scan(packageInfo: PackageInfo, isApk: Boolean, checkCancelled: () -> Unit = {}): PackagedLanguageCoverage {
    val base = packageInfo.applicationInfo?.sourceDir ?: return PackagedLanguageCoverage(0, 0, emptyList(), true, true)
    val splits = packageInfo.applicationInfo?.splitSourceDirs.orEmpty().toMutableSet()
    if (!isApk) splits.addAll(PackageUtils.getSplitsSourceDir(packageInfo).orEmpty())
    return scanPaths(packageInfo.packageName, base, splits, checkCancelled)
  }

  internal fun scanPaths(
    packageName: String,
    basePath: String,
    splitPaths: Collection<String>,
    checkCancelled: () -> Unit = {}
  ): PackagedLanguageCoverage {
    val result = LanguageCoverageIndex()
    val seenSplits = hashSetOf<String>()
    var baseIdentity: Map<String, String>? = null
    var configId: Int? = null
    val xmlIndex = LocaleConfigIndex()
    val admittedTables = mutableMapOf<String, Long>()
    var tableBudget = TABLE_BYTE_BUDGET
    var configBudget = 8L * 1024 * 1024
    for (path in listOf(basePath) + (splitPaths.toSet() - basePath)) {
      checkCancelled()
      val isBase = path == basePath
      runCatching {
        ZipFileCompat(path).use { zip ->
          if (isBase) {
            val manifest = zip.getEntry("AndroidManifest.xml")?.let {
              zip.getInputStream(it).use { input -> ManifestReader.getBytesFromInputStream(input, it.size) }
            }
            baseIdentity = manifest?.let { readOptional { ManifestReader.getApkIdentity(it) } }
            val identity = baseIdentity
            if (identity != null && identity["package"] != null && identity["package"] != packageName) {
              result.incomplete = true
              result.declarationsIncomplete = true
              return@use
            }
            if (manifest == null) {
              result.declarationsIncomplete = true
            } else {
              runCatching {
                configId = PackagedLocaleXml.configReference(manifest)
              }.getOrElse { failure ->
                if (failure !is Exception) throw failure
                result.declarationsIncomplete = true
              }
            }
          } else {
            val base = requireNotNull(baseIdentity)
            val split = zip.readApkIdentity()
            requireNotNull(split["package"])
            if (!listOf(base, split).isMatchingApkSet(packageName)) return@use
            require(seenSplits.add(split.getValue("split")))
          }

          val entry = zip.getEntry("resources.arsc") ?: return@use
          require(entry.size in 1..minOf(tableBudget, 48L * 1024 * 1024))
          tableBudget -= entry.size
          val bytes = zip.readSized(entry, checkCancelled)
          val table = LocaleResourceTable.read(bytes, path.takeIf { configId != null && !xmlIndex.truncated }, checkCancelled)
          result.add(table)
          if (configId != null) admittedTables[path] = entry.size
          xmlIndex.merge(table.xml)
        }
      }.getOrElseRecoverable { e ->
        result.incomplete = true
        if (isBase) result.declarationsIncomplete = true
      }
    }
    configId?.let { id ->
      val files = mutableSetOf<LocaleConfigIndex.File>()
      val stringIds = mutableSetOf<Int>()
      val defaultStringIds = mutableSetOf<Int>()
      if (!xmlIndex.resolve(id, files, checkCancelled)) result.declarationsIncomplete = true
      for ((owner, targets) in files.groupBy { it.apkPath }) {
        val read = readOptional {
          ZipFileCompat(owner).use { zip ->
            for (target in targets) {
              checkCancelled()
              val declared = readOptional {
                val entry = requireNotNull(zip.getEntry(target.entryName))
                require(entry.size in 1..minOf(configBudget, 1024L * 1024))
                configBudget -= entry.size
                PackagedLocaleXml.languages(zip.readSized(entry, checkCancelled))
              }
              if (declared == null || declared.incomplete) result.declarationsIncomplete = true
              if (declared == null) continue
              declared.tags.forEach(result::declare)
              declared.defaultTag?.let(result::declareDefault)
              declared.defaultStringId?.let(defaultStringIds::add)
              for (ref in declared.stringIds) {
                if (stringIds.size < MAX_LANGUAGES || ref in stringIds) stringIds.add(ref) else result.declarationsIncomplete = true
              }
            }
          }
        }
        if (read == null) result.declarationsIncomplete = true
      }
      resolveLanguageNames(stringIds, defaultStringIds, admittedTables, result, checkCancelled)
    }
    return result.finish(checkCancelled)
  }

  // Only @string declarations need a second table pass. An alias target can live in a different split.
  private fun resolveLanguageNames(
    ids: Set<Int>,
    defaultIds: Set<Int>,
    tables: Map<String, Long>,
    result: LanguageCoverageIndex,
    checkCancelled: () -> Unit
  ) {
    var supportedIds = ids
    var defaultLanguageIds = defaultIds
    var budget = TABLE_BYTE_BUDGET
    val visited = mutableSetOf<Pair<Set<Int>, Set<Int>>>()
    while (supportedIds.isNotEmpty() || defaultLanguageIds.isNotEmpty()) {
      if (visited.size >= 32 || !visited.add(supportedIds to defaultLanguageIds)) {
        result.declarationsIncomplete = true
        return
      }
      val wanted = supportedIds + defaultLanguageIds
      val found = mutableSetOf<Int>()
      val aliases = mutableSetOf<Int>()
      val defaultAliases = mutableSetOf<Int>()
      for ((path, size) in tables) {
        checkCancelled()
        if (size > budget) {
          result.declarationsIncomplete = true
          continue
        }
        budget -= size
        val read = readOptional {
          ZipFileCompat(path).use { zip ->
            val entry = requireNotNull(zip.getEntry("resources.arsc"))
            require(entry.size == size)
            LocaleResourceTable.readStringValues(zip.readSized(entry, checkCancelled), wanted, checkCancelled) { id, text, alias ->
              found.add(id)
              if (alias != null) {
                if (id in supportedIds) {
                  if (aliases.size < MAX_LANGUAGES || alias in aliases) aliases.add(alias) else result.declarationsIncomplete = true
                }
                if (id in defaultLanguageIds) {
                  if (defaultAliases.size < MAX_LANGUAGES || alias in defaultAliases) defaultAliases.add(alias) else result.declarationsIncomplete = true
                }
              } else {
                val tag = text?.let(::canonicalLanguageTag)
                if (tag == null) {
                  result.declarationsIncomplete = true
                } else {
                  if (id in supportedIds) result.declare(tag)
                  if (id in defaultLanguageIds) result.declareDefault(tag)
                }
              }
            }
          }
        }
        if (read == null) result.declarationsIncomplete = true
      }
      if (found.size != wanted.size) result.declarationsIncomplete = true
      supportedIds = aliases
      defaultLanguageIds = defaultAliases
    }
  }

  private inline fun <T> readOptional(block: () -> T): T? = runCatching {
    block()
  }.getOrElseRecoverable { e ->
    null
  }

  private fun IZipFile.readSized(entry: ZipEntry, checkCancelled: () -> Unit): ByteArray {
    val bytes = ByteArray(entry.size.toInt())
    getInputStream(entry).use { input ->
      var offset = 0
      while (offset < bytes.size) {
        checkCancelled()
        val count = input.read(bytes, offset, minOf(bytes.size - offset, 65536))
        if (count <= 0) throw EOFException()
        offset += count
      }
      require(input.read() == -1)
    }
    return bytes
  }
}

internal class LanguageCoverageIndex {
  private val observed = mutableSetOf<String>()
  private val declared = mutableSetOf<String>()
  private var declaredDefault: String? = null
  private val keys = mutableMapOf<String, MutableMap<LocaleResourceTable.ResourceType, BitSet>>()
  private var indexBits = 0L
  var incomplete = false
  var declarationsIncomplete = false

  fun declare(tag: String) {
    if (declared.size < MAX_LANGUAGES || tag in declared) declared.add(tag) else declarationsIncomplete = true
  }

  fun declareDefault(tag: String) {
    if (declaredDefault != null && declaredDefault != tag) declarationsIncomplete = true
    declaredDefault = tag
  }

  fun add(table: LocaleResourceTable.Table) {
    for (tag in table.locales) {
      require(observed.size < MAX_LANGUAGES || tag in observed)
      observed.add(tag)
    }
    for ((tag, types) in table.stringKeys) {
      val byType = keys.getOrPut(tag) { mutableMapOf() }
      for ((type, ids) in types) {
        val existing = byType[type]
        indexBits += (ids.size() - (existing?.size() ?: 0)).coerceAtLeast(0)
        require(indexBits <= 16L * 1024 * 1024 * 8)
        if (existing == null) byType[type] = ids else existing.or(ids)
      }
    }
  }

  fun finish(checkCancelled: () -> Unit): PackagedLanguageCoverage {
    val defaults = keys[""].orEmpty()
    // Android accepts a defaultLocale only when it also occurs among the supported locales.
    val candidate = declaredDefault
    if (candidate != null && candidate !in declared) declarationsIncomplete = true
    val defaultTag = candidate.takeUnless { incomplete || declarationsIncomplete }
    val defaultOnly = defaults.mapValues { (_, ids) -> ids.clone() as BitSet }
    val languages = (observed + declared).mapNotNull { tag ->
      checkCancelled()
      val covered = if (tag in observed) {
        keys[tag].orEmpty().entries.sumOf { (type, ids) ->
          val baseline = defaults[type] ?: return@sumOf 0
          // Explicit versions in the declared default locale also count, even though its row is merged.
          defaultOnly.getValue(type).andNot(ids)
          (ids.clone() as BitSet).apply { and(baseline) }.cardinality()
        }
      } else {
        null
      }
      if (tag == defaultTag) null else PackagedLanguageRow(tag, covered)
    }.sortedWith(compareByDescending<PackagedLanguageRow> { it.coveredStringCount }.thenBy { it.languageTag })
    return PackagedLanguageCoverage(
      defaultStringCount = defaults.values.sumOf(BitSet::cardinality),
      defaultOnlyStringCount = defaultOnly.values.sumOf(BitSet::cardinality),
      languages = languages,
      incomplete = incomplete,
      declarationsIncomplete = declarationsIncomplete,
      defaultLanguageTag = defaultTag
    )
  }
}
