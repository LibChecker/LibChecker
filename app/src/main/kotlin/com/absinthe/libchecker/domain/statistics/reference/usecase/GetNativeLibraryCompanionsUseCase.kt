package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

class GetNativeLibraryCompanionsUseCase(
  private val installedAppRepository: InstalledAppRepository,
  private val computeReferences: ComputeLibReferenceUseCase,
  private val ruleCatalog: RuleCatalog
) {
  internal val revision get() = installedAppRepository.applicationRevision

  private val evidence = NativeReferenceEvidence()

  data class Request(val libraryName: String, val showSystemApps: Boolean)

  internal class Installation(info: PackageInfo) {
    private val installed = info.firstInstallTime
    private val updated = info.lastUpdateTime
    private val version = info.getVersionCode()

    fun matches(info: PackageInfo) = !info.isArchivedPackage() && installed == info.firstInstallTime && updated == info.lastUpdateTime && version == info.getVersionCode()

    fun matches(item: LCItem) = !item.isArchived && installed == item.installedTime && updated == item.lastUpdatedTime && version == item.versionCode
  }

  // One snapshot per query and installation revision. Never retain PackageInfo batches.
  internal class Membership(
    val libraryPackages: Set<String>,
    val unknown: Set<String>,
    val installations: Map<String, Installation>
  ) {
    val otherAppCount get() = installations.size - libraryPackages.size
    val canInspect get() = libraryPackages.isNotEmpty() || unknown.isNotEmpty()
    fun current(item: LCItem) = installations[item.packageName]?.matches(item) == true
  }

  internal class Result(
    val companions: List<NativeLibraryCompanion>,
    val singles: List<NativeLibraryCompanion>,
    val membership: Membership,
    val unreadable: Map<Int, Set<String>>
  ) {
    val libraryAppCount get() = membership.libraryPackages.size
    val otherAppCount get() = membership.otherAppCount
    val unknownCount get() = membership.unknown.size
  }

  internal suspend fun membership(
    request: Request,
    read: (PackageInfo, () -> Unit) -> Boolean? = { info, cancel ->
      evidence.read(info, request.libraryName, ruleCatalog, installedAppRepository.installationIdentity(info), cancel)
    }
  ): Membership = withContext(Dispatchers.IO) {
    val cancel = coroutineContext::ensureActive
    val members = linkedSetOf<String>()
    val unknown = linkedSetOf<String>()
    val installations = linkedMapOf<String, Installation>()
    for (info in installedAppRepository.getApplicationList()) {
      cancel()
      val name = info.packageName
      val app = info.applicationInfo ?: continue
      if (info.isArchivedPackage() || (!request.showSystemApps && app.flags and ApplicationInfo.FLAG_SYSTEM != 0)) continue
      if (name in installations || name in unknown) continue
      val present = runCatching { read(info, cancel) }.getOrElseRecoverable {
        Timber.w(it)
        null
      }
      if (present == null) {
        unknown.add(name)
      } else {
        installations[name] = Installation(info)
        if (present) members.add(name)
      }
    }
    Membership(members, unknown, installations)
  }

  internal suspend operator fun invoke(membership: Membership, onProgress: (Int) -> Unit = {}): Result = withContext(Dispatchers.IO) {
    val cancel = coroutineContext::ensureActive
    val failures = mutableMapOf<Int, Set<String>>()
    if (membership.unknown.isNotEmpty()) failures[NATIVE] = membership.unknown
    val common = mutableListOf<NativeLibraryCompanion>()
    val singles = mutableListOf<NativeLibraryCompanion>()
    val members = membership.libraryPackages
    if (members.isNotEmpty()) {
      val packages = installedAppRepository.getApplicationMap()
      val others = membership.installations.keys - members
      val total = membership.installations.size * TYPES.size
      var processed = 0
      var last = -1
      fun advance() {
        val percent = ++processed * 100 / total
        if (percent != last) {
          last = percent
          onProgress(percent)
        }
      }
      for (type in TYPES) {
        cancel()
        val unreadable = mutableSetOf<String>()
        val candidates = scanType(type, membership, packages, others, unreadable, cancel, ::advance)
        if (unreadable.isNotEmpty()) failures[type] = unreadable
        val eligible = members - unreadable
        val controls = others.size - unreadable.count { it in others }
        for ((name, matches) in candidates) {
          cancel()
          val both = matches.members()
          val destination = if (both.size == 1 && members.size > 1) singles else common
          destination.add(NativeLibraryCompanion(name, type, null, both, eligible, matches.others.orEmpty(), controls))
        }
      }
    }
    cancel()
    common.sortWith(RANKING)
    onProgress(100)
    Result(common, singles, membership, failures)
  }

  // Only retain names declared by a library app. The ordinary reference index
  // intentionally drops host-prefixed declarations, which cannot prove absence.
  private fun scanType(
    @LibType type: Int,
    membership: Membership,
    packages: Map<String, PackageInfo>,
    others: Set<String>,
    failures: MutableSet<String>,
    cancel: () -> Unit,
    advance: () -> Unit
  ): Map<String, Matches> {
    val resolve = computeReferences.componentBatch(type, cancel)
    val candidates = hashMapOf<String, Matches>()
    fun scan(name: String, member: Boolean) {
      cancel()
      val declarations = runCatching {
        val app = packages[name] ?: return@runCatching null
        if (app.packageName != name || membership.installations[name]?.matches(app) != true) return@runCatching null
        val info = resolve(app) ?: return@runCatching null
        val items: Array<out ComponentInfo>? = when (type) {
          SERVICE -> info.services
          ACTIVITY -> info.activities
          RECEIVER -> info.receivers
          else -> info.providers
        }
        items.orEmpty().takeUnless { list -> list.any { it.name.isNullOrBlank() } }
      }.getOrElseRecoverable {
        Timber.w(it)
        null
      }
      if (declarations == null) {
        failures.add(name)
      } else {
        for (entry in declarations) {
          val key = entry.name
          if (member) {
            val match = candidates[key]
            if (match == null) candidates[key] = Matches(name) else match.add(name)
          } else {
            candidates[key]?.addOther(name)
          }
        }
      }
      advance()
    }
    for (name in membership.libraryPackages) scan(name, true)
    if (candidates.isNotEmpty()) for (name in others) scan(name, false)
    return candidates
  }

  internal suspend fun label(entries: List<NativeLibraryCompanion>, sort: Boolean = false): List<NativeLibraryCompanion> = withContext(Dispatchers.IO) {
    val ordered = if (sort) entries.sortedWith(RANKING) else entries
    ordered.map { item ->
      currentCoroutineContext().ensureActive()
      val rule = ruleCatalog.getReferenceRule(item.name, item.type)
      if (rule == item.rule) item else item.copy(rule = rule)
    }
  }

  // Most declarations belong to one package. Allocate sets only for actual overlaps.
  private class Matches(private val first: String) {
    private var shared: MutableSet<String>? = null
    var others: MutableSet<String>? = null

    fun members(): Set<String> = shared ?: setOf(first)

    fun add(name: String) {
      if (name != first) (shared ?: hashSetOf(first).also { shared = it }).add(name)
    }

    fun addOther(name: String) {
      (others ?: hashSetOf<String>().also { others = it }).add(name)
    }
  }

  private companion object {
    val TYPES = intArrayOf(SERVICE, ACTIVITY, RECEIVER, PROVIDER)
    val RANKING = compareByDescending<NativeLibraryCompanion> { it.shareDifference }
      .thenByDescending { it.withBoth.size }
      .thenBy { it.type }
      .thenBy { it.name }
  }
}
