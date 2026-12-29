package com.absinthe.libchecker.domain.monitor

import android.content.ComponentName
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.UserHandle
import android.util.LruCache
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.matchComponentRule
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.actionsByComponent
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.declaredApkPaths
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class MonitorRuleResolver(
  private val catalog: RuleCatalog,
  private val pm: PackageManager,
  private val user: Int,
  private val profiles: Array<UserHandle>
) {
  private val rules = MonitorRules(catalog::getRule)
  private val manifests = LruCache<ArtifactRevision, Manifest>(24)

  private class Manifest {
    val lock = Mutex()
    var actions: Map<Pair<Int, String>, Set<String>>? = null
  }

  // Cache ownership only within one drain of the load queue. A package update or
  // UID reuse must never inherit an earlier installation's validation result.
  inner class NativeBatch {
    private val packages = mutableMapOf<Pair<Int, String?>, PackageInfo>()

    suspend fun match(uid: Int, hint: String?, name: String): Pair<String, RuleInfo>? {
      if (uid / 100000 != user) return null
      val candidate = rules.find(name, NATIVE, true) ?: return null
      val info = packages.getOrPut(uid to hint) {
        val names = pm.getPackagesForUid(uid) ?: return null
        val pkg = if (hint != null) names.singleOrNull { it == hint } else names.singleOrNull()
        if (pkg == null) return null
        val installed = pm.getPackageInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
        if (installed.applicationInfo?.uid != uid) return null
        installed
      }
      val source = AnalysisSource.Installed(info)
      val names = listOf(name)
      val check = currentCoroutineContext()::ensureActive
      if (catalog.checkNativeLibValidations(source, names, names, checkCancelled = check)[name] == false) {
        val companions = NativeLibraryAnalyzer.getSourceLibs(info, parseElf = false, checkCancelled = check)
          .values.flatten().map { it.name }
        if (catalog.checkNativeLibValidations(source, names, companions, checkCancelled = check)[name] != true) return null
      }
      return info.packageName to candidate
    }
  }

  suspend fun resolve(component: ComponentName, userId: Int, @LibType type: Int): RuleInfo? = withContext(Dispatchers.IO) {
    // Only allow profiles visible to the unprivileged app, never the shell's full user list.
    if (userId != user && UserHandle.getUserHandleForUid(userId * 100000) !in profiles) return@withContext null
    matchComponentRule(component.className, type, rules::find) {
      // Never substitute a different profile's manifest for an inaccessible package.
      if (userId != user) return@matchComponentRule emptySet()
      val info = pm.getPackageInfo(component.packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
      val revision = ArtifactRevision.capture(info.lastUpdateTime, info.declaredApkPaths().map(::File))
      // The activity and service collectors often ask for the same APK at startup.
      val manifest = synchronized(manifests) {
        manifests.get(revision) ?: Manifest().also { manifests.put(revision, it) }
      }
      val actions = manifest.lock.withLock {
        manifest.actions ?: run {
          var complete = true
          val context = currentCoroutineContext()
          val parsed = IntentFilterUtils.readComponents(info, { context.ensureActive() }) { complete = false }
            .actionsByComponent()
          context.ensureActive()
          if (complete && revision.isCurrent()) manifest.actions = parsed
          parsed
        }
      }
      actions[type to component.className].orEmpty()
    }
  }
}
