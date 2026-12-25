package com.absinthe.libchecker.database

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.data.rules.RuleBundleStore
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.rules.BatchRuleCatalog
import com.absinthe.libchecker.domain.rules.ReferenceRuleQuery
import com.absinthe.libchecker.domain.rules.ReferenceRuleResult
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.utils.extensions.toClassDefType
import com.absinthe.rulesbundle.LCRemoteRepo
import com.absinthe.rulesbundle.LCRules
import com.absinthe.rulesbundle.Rule
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber

object RulesRepository : RuleCatalog, BatchRuleCatalog, KoinComponent {
  private val ruleSettings: RuleSettingsRepository by inject()

  private const val MISSING_RULES_TABLE_MESSAGE = "no such table: rules_table"
  private const val RECOVERY_THROTTLE_MS = 2_000L
  private val recoveryLock = Any()
  private val mutableActiveVersion = MutableStateFlow<Int?>(null)
  val activeVersion = mutableActiveVersion.asStateFlow()
  private var lastRecoveryUptime = 0L

  @Volatile private var initialized = false

  @Volatile private var activeBundle: RuleBundleStore.Installed? = null

  fun bundleStore(context: Context) = RuleBundleStore(File(context.noBackupFilesDir, "rules-v5"))

  fun init(context: Context) = synchronized(recoveryLock) initialization@{
    if (initialized) return@initialization
    synchronized(LCRules) {
      LCRules.init(context)
      val baselineVersion = LCRules.getMetadata().dataVersion
      val store = bundleStore(context)
      activeBundle = null
      val candidates = store.candidates().filter { it.manifest.dataVersion > baselineVersion }
        .sortedByDescending { it.manifest.dataVersion }.filter { candidate ->
          runCatching {
            runCatching { store.validateInstalled(candidate) }.getOrElse { _ ->
              store.install(candidate.manifest, File(candidate.directory, "archive.zip"), activate = false, repairExisting = true)
            }
          }.onFailure { Timber.w(it, "Cannot open downloaded rules; retaining previous/bundled data") }.isSuccess
        }
      runCatching { store.pruneUnreferenced(candidates.map { it.directory }.toSet(), baselineVersion.toInt()) }
        .onFailure { Timber.w(it, "Cannot prune unused rules") }
      candidates.firstOrNull { candidate ->
        runCatching { LCRules.activateDatabase(candidate.database) }
          .onSuccess { activeBundle = candidate }
          .onFailure { Timber.w(it, "Cannot activate downloaded rules; trying previous/bundled data") }.isSuccess
      }
      runCatching { pruneLegacyRules(context.noBackupFilesDir, context.filesDir, context.getDatabasePath("lcrules_database")) }
        .onFailure { Timber.w(it, "Cannot prune unused legacy rules") }
      setRemoteRepo(ruleSettings.remoteRepository)
      initialized = true
      mutableActiveVersion.value = LCRules.getMetadata().dataVersion.toInt()
    }
  }

  fun reinitialize() = synchronized(recoveryLock) {
    initialized = false
  }

  fun installBundle(context: Context, manifest: RuleBundleManifest, archive: File): Int = synchronized(recoveryLock) {
    val current = getLocalVersion(context)
    if (manifest.dataVersion <= current) return@synchronized current
    val store = bundleStore(context)
    val candidate = store.install(manifest, archive, activate = false)
    synchronized(LCRules) {
      val previous = LCRules.getDatabaseFile()
      LCRules.activateDatabase(candidate.database)
      try {
        check(LCRules.getMetadata().dataVersion.toInt() == manifest.dataVersion)
        store.publishInstalled(candidate)
      } catch (failure: Exception) {
        LCRules.activateDatabase(previous)
        throw failure
      }
      activeBundle = candidate
      mutableActiveVersion.value = manifest.dataVersion
      manifest.dataVersion
    }
  }

  fun setRemoteRepo(repo: String) {
    LCRules.setRemoteRepo(
      if (repo == Constants.REPO_GITHUB) {
        LCRemoteRepo.GitHub
      } else {
        LCRemoteRepo.GitLab
      }
    )
  }

  fun getLocalVersion(context: Context): Int {
    init(context)
    return LCRules.getMetadata().dataVersion.toInt()
  }

  fun getDatabaseFile(context: Context = LibCheckerApp.app): File {
    init(context)
    return LCRules.getDatabaseFile()
  }

  fun deleteDatabase() = synchronized(recoveryLock) {
    synchronized(LCRules) {
      LCRules.close()
      mutableActiveVersion.value = null
      activeBundle?.let { File(it.directory, "invalid").writeText("invalid") }
      initialized = false
    }
  }

  fun isMissingRulesTableStack(stack: String): Boolean {
    return stack.contains(MISSING_RULES_TABLE_MESSAGE)
  }

  override suspend fun getReferenceRule(name: String, @LibType type: Int, onIncomplete: () -> Unit): Rule? {
    if (type == PERMISSION || type == METADATA) return null
    return withContext(Dispatchers.IO) {
      lookup(name, if (type == ACTION) ACTION_IN_RULES else type, true, ruleSettings.preferredRuleLanguage, onIncomplete)
    }
  }

  override suspend fun getReferenceRules(queries: List<ReferenceRuleQuery>): List<ReferenceRuleResult> {
    if (queries.isEmpty()) return emptyList()
    return withContext(Dispatchers.IO) {
      val language = ruleSettings.preferredRuleLanguage
      queries.map { query ->
        if (query.type == PERMISSION || query.type == METADATA) {
          ReferenceRuleResult(null, true)
        } else {
          var complete = true
          val rule = lookup(
            query.name,
            if (query.type == ACTION) ACTION_IN_RULES else query.type,
            true,
            language
          ) { complete = false }
          ReferenceRuleResult(rule, complete)
        }
      }
    }
  }

  override suspend fun getRule(name: String, @LibType type: Int, regex: Boolean): Rule? {
    return withContext(Dispatchers.IO) { lookup(name, type, regex, ruleSettings.preferredRuleLanguage) }
  }

  override suspend fun alternateLabels(rules: Set<Rule>): Map<Rule, String> = withContext(Dispatchers.IO) {
    val preferred = ruleSettings.preferredRuleLanguage.substringBefore('-').substringBefore('_')
    val language = if (preferred.equals("zh", ignoreCase = true)) "en" else "zh"
    val labels = mutableMapOf<Rule, String>()
    for (rule in rules) {
      currentCoroutineContext().ensureActive()
      val match = lookup(rule.libName, rule.libType, rule.libType != ACTION_IN_RULES, language) ?: continue
      labels[rule] = match.label
    }
    labels
  }

  private suspend fun lookup(name: String, @LibType type: Int, regex: Boolean, language: String, onIncomplete: () -> Unit = {}): Rule? {
    init(LibCheckerApp.app)
    return runCatching {
      LCRules.getRule(name, type, regex, language)
    }.getOrElse { e ->
      if (e !is SQLiteException) throw e
      if (!e.isRecoverableRulesDatabaseFailure()) throw e
      recover(e)
      runCatching {
        LCRules.getRule(name, type, regex, language)
      }.getOrElse { retryFailure ->
        if (retryFailure !is SQLiteException) throw retryFailure
        if (!retryFailure.isRecoverableRulesDatabaseFailure()) throw retryFailure
        Timber.e(retryFailure)
        onIncomplete()
        null
      }
    }
  }

  override suspend fun getNativeRules(
    names: Collection<String>,
    source: AnalysisSource,
    onIncomplete: () -> Unit
  ): Map<String, Rule?> {
    val distinctNames = if (names is Set<String>) names else names.toSet()
    val rules = distinctNames.associateWith { getRule(it, NATIVE, true) }
    val namesToValidate = rules
      .filterValues { it != null }
      .keys
      .filter(::requiresNativeLibValidation)
    if (namesToValidate.isEmpty()) {
      return rules
    }

    val validationResults = checkNativeLibValidations(
      source = source,
      nativeLibs = namesToValidate,
      otherNativeLibNames = names,
      onIncomplete = onIncomplete,
      checkCancelled = currentCoroutineContext()::ensureActive
    )
    return rules.mapValues { (name, rule) ->
      rule?.takeIf { validationResults[name] != false }
    }
  }

  private val NATIVE_SET_QIHOO = setOf("libjiagu.so", "libjiagu_a64.so", "libjiagu_x86.so", "libjiagu_x64.so")
  private val NATIVE_SET_SECNEO = setOf("libDexHelper.so", "libDexHelper-x86.so", "libdexjni.so")
  private val NATIVE_SET_FLUTTER = setOf("libapp.so")
  private val NATIVE_SET_UNITY = setOf("libmain.so")
  private val NATIVE_ALL = NATIVE_SET_QIHOO + NATIVE_SET_SECNEO + NATIVE_SET_FLUTTER + NATIVE_SET_UNITY
  private val CLASS_PATTERNS_QIHOO = setOf(
    "com.qihoo.util.*".toClassDefType(),
    "com.tianyu.util.*".toClassDefType()
  )
  private val CLASS_PATTERNS_SECNEO = setOf("com.secneo.apkwrapper.*".toClassDefType())
  private val CLASS_PATTERNS_FLUTTER = setOf("io.flutter.FlutterInjector".toClassDefType())

  override fun requiresNativeLibValidation(nativeLib: String): Boolean {
    return nativeLib in NATIVE_ALL
  }

  private fun hasCompanionNativeLibValidation(
    nativeLib: String,
    otherNativeLibNames: Collection<String>?
  ): Boolean {
    return when {
      nativeLib in NATIVE_SET_FLUTTER -> otherNativeLibNames?.contains("libflutter.so") == true
      nativeLib in NATIVE_SET_UNITY -> otherNativeLibNames?.contains("libunity.so") == true
      else -> false
    }
  }

  override fun checkNativeLibValidations(
    source: AnalysisSource,
    nativeLibs: Collection<String>,
    otherNativeLibNames: Collection<String>?,
    onIncomplete: () -> Unit,
    checkCancelled: () -> Unit
  ): Map<String, Boolean> = validateNativeLibraries(nativeLibs, otherNativeLibNames) { patterns ->
    source.findClasses(patterns, checkCancelled, onIncomplete)
  }

  internal fun validateNativeLibraries(
    nativeLibs: Collection<String>,
    otherNativeLibNames: Collection<String>? = null,
    findClasses: (Set<String>) -> Set<String>
  ): Map<String, Boolean> {
    val patterns = buildSet {
      nativeLibs.forEach { nativeLib ->
        if (!hasCompanionNativeLibValidation(nativeLib, otherNativeLibNames)) {
          when {
            nativeLib in NATIVE_SET_QIHOO -> addAll(CLASS_PATTERNS_QIHOO)
            nativeLib in NATIVE_SET_SECNEO -> addAll(CLASS_PATTERNS_SECNEO)
            nativeLib in NATIVE_SET_FLUTTER -> addAll(CLASS_PATTERNS_FLUTTER)
          }
        }
      }
    }
    val foundClasses = if (patterns.isEmpty()) emptySet() else findClasses(patterns)

    return nativeLibs.associateWith { nativeLib ->
      when {
        hasCompanionNativeLibValidation(nativeLib, otherNativeLibNames) -> true
        nativeLib in NATIVE_SET_QIHOO -> foundClasses.any(CLASS_PATTERNS_QIHOO::contains)
        nativeLib in NATIVE_SET_SECNEO -> foundClasses.any(CLASS_PATTERNS_SECNEO::contains)
        nativeLib in NATIVE_SET_FLUTTER -> foundClasses.any(CLASS_PATTERNS_FLUTTER::contains)
        nativeLib in NATIVE_SET_UNITY -> false
        else -> true
      }
    }
  }

  private fun SQLiteException.isRecoverableRulesDatabaseFailure(): Boolean {
    return this is SQLiteDatabaseCorruptException ||
      message?.contains(MISSING_RULES_TABLE_MESSAGE, ignoreCase = true) == true
  }

  private fun recover(cause: SQLiteException) {
    synchronized(recoveryLock) {
      val now = SystemClock.elapsedRealtime()
      if (now - lastRecoveryUptime < RECOVERY_THROTTLE_MS) {
        return
      }
      lastRecoveryUptime = now

      Timber.w(cause, "Rules database is missing or corrupt, rebuilding.")
      LCRules.close()
      deleteDatabase()
      reinitialize()
      init(LibCheckerApp.app)
    }
  }

  internal fun pruneLegacyRules(noBackup: File, files: File, database: File) {
    check(File(noBackup, "rules-legacy").deleteRecursively())
    File(noBackup, "lcrules").listFiles()?.filter {
      it.name.matches(Regex("rules-v[0-9]+\\.db(?:-wal|-shm|-journal)?"))
    }?.forEach { check(it.delete()) }
    File(files, "lcrules/version").listFiles()?.filter { it.name.toIntOrNull() != null }
      ?.forEach { check(it.delete()) }
    listOf("", "-wal", "-shm", "-journal").map { File(database.path + it) }
      .filter(File::exists).forEach { check(it.delete()) }
  }
}
