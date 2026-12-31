package com.absinthe.libchecker.architecture

import com.tngtech.archunit.core.domain.Dependency
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaFieldAccess
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.Location
import java.net.URI
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val ROOT = "com.absinthe.libchecker."
private val persistenceTypes = setOf(
  ROOT + "database.LCDao",
  ROOT + "database.LCDatabase",
  ROOT + "database.RulesRepository",
  ROOT + "database.backup.RoomBackup",
  ROOT + "data.InstallMarkerStore",
  ROOT + "domain.app.sync.AppListInitializationStore"
)
private val legacyViolations = LEGACY_ARCHITECTURE_VIOLATIONS
private val controllers = setOf(
  "android.app.Activity",
  "androidx.activity.ComponentActivity",
  "androidx.appcompat.app.AppCompatActivity",
  "androidx.fragment.app.FragmentActivity",
  "androidx.fragment.app.Fragment",
  "androidx.fragment.app.DialogFragment",
  "androidx.recyclerview.widget.RecyclerView\$Adapter",
  "androidx.recyclerview.widget.RecyclerView\$ViewHolder"
)

private fun JavaClass.isController(): Boolean = "$packageName.".contains(".ui.") ||
  generateSequence(this) { it.enclosingClass.orElse(null) }.any { owner ->
    owner.allRawSuperclasses.any { it.name in controllers } || owner.simpleName.endsWith("Adapter")
  }

private fun JavaClass.isUiDependency(): Boolean {
  if (name.startsWith(ROOT) && (".ui." in name || name.startsWith(ROOT + "view."))) return true
  return generateSequence(this) { it.rawSuperclass.orElse(null) }.any {
    it.name in controllers || it.name == "android.view.View" || it.name == "android.app.Fragment"
  }
}

private data class BoundaryViolation(
  val code: String,
  val source: String,
  val target: String,
  val detail: String
) {
  val key: String get() = "$code ${source.substringBefore('$')} -> $target"
  override fun toString(): String = "$key: $detail"
}

private fun JavaClass.isDomainUi(): Boolean = name.startsWith(ROOT + "domain.") && ".ui." in name

private fun JavaClass.domainSlice(): String? = if (name.startsWith(ROOT + "domain.")) name.removePrefix(ROOT + "domain.").substringBefore('.') else null

private const val LIST = ROOT + "domain.app.list."
private const val SETTINGS = ROOT + "domain.settings."
private const val HOME = ROOT + "domain.home.presentation."
private const val CHART = ROOT + "domain.statistics.chart."
private const val REFERENCE = ROOT + "domain.statistics.reference."

private const val SNAPSHOT = ROOT + "domain.snapshot."
private val snapshotPresentation = listOf(
  "model.", "list.model.", "list.presentation.", "comparison.model.", "comparison.presentation.",
  "detail.model.", "detail.presentation.", "timenode.model.", "timenode.presentation.",
  "track.model.", "track.presentation.", "track.repository."
).map { SNAPSHOT + it }

private val platformPackages = listOf(
  "android.", "androidx.room", "androidx.compose.", "androidx.fragment.", "androidx.activity.",
  "androidx.recyclerview.", "androidx.appcompat.", "com.google.android.material.", "top.yukonga.miuix.",
  "com.absinthe.rulesbundle.", "com.absinthe.lc.rulesbundle.", "kotlinx.parcelize.", "coil3.",
  "java.net.", "java.nio.", "java.text.", "java.time.", "java.util.zip.",
  ROOT + "database.", ROOT + "services.", ROOT + "compat.", ROOT + "databinding."
)

private fun isPlatformType(name: String): Boolean = name == REFERENCE + "AndroidReferenceAppIcon" ||
  name == SNAPSHOT + "AndroidSnapshotIcon" || name == SNAPSHOT + "comparison.archive.ArchiveSnapshotItem" ||
  name == LIST + "AndroidAppListIcon" || name == LIST + "AndroidAppListRows" ||
  name == ROOT + "domain.app.packageinfo.InstalledPackageState" || name == "java.util.Locale" ||
  name == ROOT + "BuildConfig" || name == ROOT + "R" || name == ROOT + "domain.rules.AndroidRuleIcon" ||
  (name.startsWith("androidx.annotation.") && (name.endsWith("Res") || name.endsWith("ColorInt"))) ||
  (name.startsWith("java.io.") && name != "java.io.Serializable") ||
  platformPackages.any(name::startsWith)

private fun violations(type: JavaClass): List<BoundaryViolation> {
  val transport = type.packageName == ROOT + "api"
  val networkContract = type.packageName == ROOT + "api.request" || type.packageName == ROOT + "api.bean"
  val shared = type.name.startsWith(ROOT + "view.")
  if (type.name.startsWith(ROOT + "features.")) {
    return listOf(BoundaryViolation("ARCH-006", type.name, "", "Move to domain: ${type.name}"))
  }
  val controller = type.isController()
  val domain = type.name.startsWith(ROOT + "domain.")
  val appFunctions = type.name.startsWith(ROOT + "appfunctions.")
  val reader = listOf("apk", "dex", "elf").any { type.name.startsWith(ROOT + "utils.$it.") }
  val backupEngine = type.name.startsWith(ROOT + "database.backup.")
  val infrastructure = type.name.startsWith(ROOT + "utils.") ||
    type.name.startsWith(ROOT + "services.") ||
    type.name.startsWith(ROOT + "data.")
  val owner = type.name.substringBefore('$').removeSuffix("Kt")
  val useCase = domain && (".usecase." in type.name || owner.endsWith("UseCase"))

  val presentation = domain && (
    owner == ROOT + "domain.app.detail.presentation.LibraryInsightViewModel" ||
      owner.startsWith(CHART + "model.") || owner.startsWith(CHART + "presentation.") ||
      owner.endsWith("UiState") || snapshotPresentation.any(owner::startsWith) ||
      (owner.startsWith(SNAPSHOT + "display.") && owner.endsWith("DisplayData")) ||
      owner.startsWith(LIST + "model.") || owner.startsWith(LIST + "presentation.") ||
      owner == LIST + "usecase.GetAppListContentUseCase" || owner == LIST + "usecase.FilterAppListItemsUseCase" ||
      owner == LIST + "usecase.BuildAppListItemViewStatesUseCase" || owner == LIST + "usecase.AppListPackages" ||
      owner == LIST + "usecase.AppListRowFactory" || owner == ROOT + "domain.app.sync.AppListSnapshots" ||
      owner == HOME + "HomeNavigationState" || owner == HOME + "HomeDestination" || owner == HOME + "SettingsSubpage" ||
      owner == HOME + "HomeViewModel" || owner.startsWith(SETTINGS + "model.") || owner.startsWith(SETTINGS + "presentation.") ||
      owner == SETTINGS + "repository.AppearanceSettings" || owner == SETTINGS + "repository.AppearanceSettingsRepository" ||
      owner == SETTINGS + "repository.SettingsPlatform" || owner.startsWith(REFERENCE + "model.") ||
      owner.startsWith(REFERENCE + "presentation.") || owner.startsWith(REFERENCE + "repository.")
    )
  val sourceSlice = type.domainSlice()
  val ioDispatcherViolation = if (controller) {
    type.accessesFromSelf.firstOrNull { access ->
      access.target.owner.name == "kotlinx.coroutines.Dispatchers" &&
        access.target.name in setOf("getIO", "IO")
    }?.let { access ->
      BoundaryViolation(
        "ARCH-012",
        type.name,
        "kotlinx.coroutines.Dispatchers.IO",
        "Keep IO dispatch out of UI: ${access.description}"
      )
    }
  } else {
    null
  }
  return listOfNotNull(ioDispatcherViolation) + type.directDependenciesFromSelf.mapNotNull { edge ->
    val target = edge.targetClass.name
    val targetType = target.substringBefore('$')
    val targetSlice = edge.targetClass.domainSlice()
    val databaseImplementation = target.startsWith(ROOT + "database.") && !target.startsWith(ROOT + "database.entity.")
    val persistence = (shared || controller) && (
      targetType in persistenceTypes || edge.targetClass.isAnnotatedWith("androidx.room3.Dao") ||
        edge.targetClass.isAssignableTo("androidx.room3.RoomDatabase")
      )
    fun violation(code: String, detail: String) = BoundaryViolation(code, type.name, targetType, detail)
    when {
      presentation && (isPlatformType(targetType) || edge.targetClass.isUiDependency()) ->
        violation("ARCH-017", "Keep portable page state and business models independent of platform APIs: ${edge.description}")

      domain && target.startsWith("com.absinthe.rulesbundle.") ->
        violation("ARCH-016", "Keep Rules Bundle types behind the Android adapter: ${edge.description}")

      !transport && target.startsWith("retrofit2.") ->
        violation("ARCH-015", "Keep Retrofit inside the API implementation: ${edge.description}")

      (domain || networkContract) && (
        target.startsWith("okhttp3.") || targetType == ROOT + "api.ApiManager" || targetType == ROOT + "api.RetrofitRequests"
        ) ->
        violation("ARCH-015", "Keep HTTP client types out of domain and request contracts: ${edge.description}")

      appFunctions && (
        target.startsWith(ROOT + "domain.app.detail.") || target.startsWith(ROOT + "data.") ||
          databaseImplementation || edge.targetClass.isUiDependency()
        ) ->
        violation("ARCH-014", "Use domain contracts and shared analysis in AppFunctions: ${edge.description}")

      backupEngine && listOf("androidx.activity.", "androidx.fragment.", "androidx.lifecycle.", "android.app.Activity").any(target::startsWith) ->
        violation("ARCH-013", "Keep database backup independent of page lifecycle: ${edge.description}")

      domain && target.startsWith(ROOT + "data.") ->
        violation("ARCH-007", "Depend on domain contracts: ${edge.description}")

      domain && databaseImplementation ->
        violation("ARCH-009", "Keep domain off database implementations: ${edge.description}")

      (reader || useCase) && edge.targetClass.isUiDependency() ->
        violation("ARCH-008", "Keep analysis and use cases independent of UI: ${edge.description}")

      infrastructure && edge.targetClass.isDomainUi() ->
        violation("ARCH-010", "Keep infrastructure independent of feature UI: ${edge.description}")

      domain && sourceSlice != null && targetSlice != null && sourceSlice != targetSlice && edge.targetClass.isDomainUi() ->
        violation("ARCH-011", "Keep feature UI private to its slice: ${edge.description}")

      shared && (target.startsWith(ROOT + "data.") || persistence) ->
        violation("ARCH-001", "Pass prepared state: ${edge.description}")

      persistence ->
        violation("ARCH-002", "Use a ViewModel or use case: ${edge.description}")

      else -> null
    }
  }
}

// Kotlin lowers common String.lowercase() to String.toLowerCase(Locale.ROOT) on the JVM.
// Keep locale-dependent calls and explicit Locale fields outside shared code.
private fun Dependency.isInvariantLowercase(): Boolean {
  if (targetClass.name != "java.util.Locale") return false
  val read = convertTo(JavaFieldAccess::class.java).singleOrNull() ?: return false
  return read.target.name == "ROOT" && originClass.methodCallsFromSelf.any { call ->
    call.origin == read.origin && call.lineNumber == read.lineNumber &&
      call.target.fullName == "java.lang.String.toLowerCase(java.util.Locale)"
  }
}

class ArchitectureTest {
  private fun productionClasses(anchors: List<String>): JavaClasses {
    // Resolve production jars or IDE class directories without importing test fixtures.
    val locations = anchors.map {
      val resource = (ROOT + it).replace('.', '/') + ".class"
      val url = requireNotNull(javaClass.getResource("/" + resource))
      Location.of(URI(url.toExternalForm().removeSuffix(resource)))
    }.distinct()
    val classes = ClassFileImporter().importLocations(locations)
    check(classes.isNotEmpty()) { "No production classes imported from $locations" }
    anchors.forEach { classes.get(ROOT + it) }
    return classes
  }

  @Test fun sharedEnginesKeepPlatformAdaptersOutsideTheirModelsAndAlgorithms() {
    val anchors = listOf("snapshot.SnapshotArchive", "domain.statistics.chart.usecase.StatisticConditionEvaluator", "domain.home.presentation.HomeViewModel")
    val classes = productionClasses(anchors)
    listOf(
      "domain.app.list.presentation.AppListViewModel",
      "domain.settings.presentation.SettingsViewModel",
      "domain.snapshot.comparison.presentation.SnapshotComparisonViewModel",
      "domain.statistics.reference.presentation.LibReferenceViewModel",
      "domain.statistics.chart.presentation.ChartViewModel",
      "domain.app.detail.insight.LibraryInsightResolver",
      "domain.app.detail.model.ComponentSdkDetector",
      "domain.app.detail.model.NativeSdkDetector",
      "domain.app.detail.model.LibStringItemDisplay",
      "domain.home.recent.RecentVisitsRepository",
      "domain.monitor.NativeSession",
      "domain.snapshot.sync.SnapshotListSyncCoordinator",
      "domain.snapshot.detail.usecase.SnapshotDetailItemOrderingKt",
      "domain.app.detail.presentation.DetailAnalysisSession",
      "domain.app.detail.presentation.DetailAnalysisTarget",
      "domain.app.detail.presentation.DetailAnalysisState",
      "domain.app.detail.presentation.DetailSessionAccess",
      "domain.rules.RuleCatalog",
      "domain.statistics.chart.presentation.ChartPresenter",
      "domain.statistics.chart.usecase.StatisticAppScanner"
    ).forEach { classes.get(ROOT + it) }
    val export = ROOT + "domain.app.list.export."
    listOf("ExportReport", "LcApps", "ExportAppListUseCase").forEach { classes.get(export + it) }
    val forbidden = listOf("timber.", "retrofit2.", "okhttp3.", "org.koin.", ROOT + "data.", ROOT + "ui.", ROOT + "view.")
    val leaks = classes.filter { it.name.startsWith(ROOT) }.flatMap { type ->
      type.directDependenciesFromSelf.filter { edge ->
        val target = edge.targetClass.name
        val urlParser = type.simpleName == "JvmReferenceUrlKt" && target == "java.net.URI"
        // Okio exceptions are typealiases on JVM. Wire also emits IOException on its adapter.
        val archiveException = (type.name == ROOT + "snapshot.SnapshotArchive" || type.name.startsWith(ROOT + "protocol.Snapshot$")) &&
          (target == "java.io.IOException" || target == "java.io.EOFException")
        // kotlin.text.CharacterCodingException is a java.nio typealias on JVM.
        val utf8Catch = type.name == ROOT + "snapshot.SnapshotArchive" && target == CharacterCodingException::class.java.name &&
          ".read(okio.Source, int)> catches type <$target>" in edge.description
        !urlParser && !archiveException && !utf8Catch && !edge.isInvariantLowercase() &&
          (isPlatformType(target.substringBefore('$')) || forbidden.any(target::startsWith) || target == "java.io.Serializable")
      }
    }
    assertTrue(leaks.isEmpty(), leaks.joinToString("\n"))
  }

  private class CaseMapping {
    fun invariant(value: String) = value.lowercase()
    fun localized(value: String) = value.lowercase(Locale.getDefault())
    fun root() = Locale.ROOT
  }

  @Test fun invariantCaseMappingDoesNotAllowLocaleAccessInSharedCode() {
    val fixture = ClassFileImporter().importClasses(CaseMapping::class.java).get(CaseMapping::class.java)
    val locale = fixture.directDependenciesFromSelf.filter { it.targetClass.name == "java.util.Locale" }
    assertTrue(locale.any { ".invariant(" in it.description && it.isInvariantLowercase() })
    assertTrue(locale.any { ".localized(" in it.description })
    assertTrue(locale.any { ".root(" in it.description })
    assertFalse(locale.any { ".invariant(" !in it.description && it.isInvariantLowercase() })
  }

  @Test fun productionBoundaries() {
    val anchors = listOf(
      "domain.home.ui.MainActivity",
      "domain.home.presentation.HomeViewModel",
      "utils.manifest.ManifestReader",
      "view.app.ResourcePreviewButton",
      "database.LCDao",
      "appfunctions.BaseAppFunctionService"
    )
    val classes = productionClasses(anchors)
    check(classes.get(ROOT + anchors.first()).isController())
    check(classes.none { it.name == javaClass.name })
    val actual = classes.filter { it.name.startsWith(ROOT) }.flatMap(::violations)
    val actualKeys = actual.map { it.key }.toSet()
    val unexpected = actual.filter { it.key !in legacyViolations }
    val stale = legacyViolations - actualKeys
    check(unexpected.isEmpty() && stale.isEmpty()) {
      buildString {
        if (unexpected.isNotEmpty()) {
          appendLine("Unexpected architecture violations:")
          appendLine(unexpected.sortedBy { it.key }.joinToString("\n"))
        }
        if (stale.isNotEmpty()) {
          appendLine("Stale architecture baseline entries:")
          appendLine(stale.sorted().joinToString("\n"))
        }
      }
    }
  }

  private class LeakyRequest(val response: retrofit2.Response<String>)

  @Test fun rejectsRetrofitTypesOutsideNetworkImplementation() {
    val fixture = ClassFileImporter().importClass(LeakyRequest::class.java)
    assertTrue(violations(fixture).any { it.code == "ARCH-015" && it.target == "retrofit2.Response" })
  }

  @Test fun rejectsDataAndUiDependenciesInUseCases() {
    val named = ROOT + "domain.InvalidBoundaryUseCase"
    val facade = named + "Kt"
    val packaged = ROOT + "domain.usecase.InvalidDependency"
    val fixture = ClassFileImporter().importClasses(Class.forName(named), Class.forName(facade), Class.forName(packaged))
    assertTrue(violations(fixture.get(named)).any { it.code == "ARCH-007" })
    for (name in listOf(named, facade, packaged)) {
      assertTrue(violations(fixture.get(name)).any { it.code == "ARCH-008" }, message = name)
    }
  }

  @Test fun detectsPersistenceInsideLambda() {
    val fixture = ClassFileImporter().importPackages(javaClass.packageName).filter { it.name.startsWith(InvalidAdapter::class.java.name) }
    val errors = fixture.flatMap(::violations)
    assertTrue(errors.any { "isMarked" in it.detail && it.code == "ARCH-002" })
  }

  @Test fun distinguishesRetiredPackagesAndDaoAccessFromEntityBinding() {
    val classes = ClassFileImporter().importClasses(
      Class.forName(ROOT + "features.RetiredPackageFixture"),
      DaoAdapter::class.java,
      EntityAdapter::class.java
    )
    assertTrue(violations(classes.get(ROOT + "features.RetiredPackageFixture")).single().code == "ARCH-006")
    assertTrue(violations(classes.get(DaoAdapter::class.java)).any { it.code == "ARCH-002" })
    assertTrue(violations(classes.get(EntityAdapter::class.java)).isEmpty())
  }

  private class DaoAdapter(val dao: com.absinthe.libchecker.database.LCDao)
  private class EntityAdapter(val item: com.absinthe.libchecker.database.entity.LCItem)
  private class BackupAdapter(val backup: com.absinthe.libchecker.database.backup.RoomBackup)

  @Test fun rejectsJavaViewField() {
    val fixture = ClassFileImporter().importClasses(Class.forName(ROOT + "view.InvalidView"))
    assertTrue(fixture.flatMap(::violations).any { it.code == "ARCH-001" })
  }

  @Test fun rejectsDomainDatabaseDependencies() {
    val classes = ClassFileImporter().importClasses(
      Class.forName(ROOT + "domain.InvalidDatabaseDependency"),
      Class.forName(ROOT + "domain.ValidEntityDependency")
    )
    assertTrue(violations(classes.get(ROOT + "domain.InvalidDatabaseDependency")).any { it.code == "ARCH-009" })
    assertTrue(violations(classes.get(ROOT + "domain.ValidEntityDependency")).none { it.code == "ARCH-009" })
  }

  @Test fun keepsAppFunctionsOnSharedAnalysisAndDomainContracts() {
    val invalid = ROOT + "appfunctions.InvalidAppFunctionDependency"
    val valid = ROOT + "appfunctions.ValidAppFunctionDependency"
    val classes = ClassFileImporter().importClasses(Class.forName(invalid), Class.forName(invalid + "Kt"), Class.forName(valid))
    val errors = violations(classes.get(invalid)) + violations(classes.get(invalid + "Kt"))
    val targets = errors.filter { it.code == "ARCH-014" }.map { it.target }
    assertTrue(ROOT + "domain.app.detail.presentation.DetailViewModel" in targets)
    assertTrue(ROOT + "data.snapshot.LocalSnapshotRepository" in targets)
    assertTrue(ROOT + "database.RulesRepository" in targets)
    assertTrue("android.view.View" in targets)
    assertTrue(violations(classes.get(valid)).isEmpty())
  }

  @Test fun rejectsInfrastructureAndCrossSliceUiDependencies() {
    val classes = ClassFileImporter().importClasses(
      Class.forName(ROOT + "utils.InvalidUiDependency"),
      Class.forName(ROOT + "domain.statistics.InvalidCrossSliceUi")
    )
    assertTrue(violations(classes.get(ROOT + "utils.InvalidUiDependency")).any { it.code == "ARCH-010" })
    assertTrue(violations(classes.get(ROOT + "domain.statistics.InvalidCrossSliceUi")).any { it.code == "ARCH-011" })
  }

  @Test fun detectsRoomBackupAccessFromController() {
    val fixture = ClassFileImporter().importClasses(BackupAdapter::class.java)
    assertTrue(violations(fixture.get(BackupAdapter::class.java)).any { it.code == "ARCH-002" })
  }

  @Test fun rejectsBackupEngineLifecycleDependencies() {
    val fixture = ClassFileImporter().importClasses(Class.forName(ROOT + "database.backup.InvalidLifecycleBackup"))
    val errors = fixture.flatMap(::violations)
    assertTrue(errors.any { it.code == "ARCH-013" && it.target == "androidx.activity.ComponentActivity" })
    assertTrue(errors.any { it.code == "ARCH-013" && it.target == "androidx.activity.result.ActivityResultLauncher" })
    assertTrue(errors.any { it.code == "ARCH-013" && it.target == "androidx.lifecycle.LifecycleOwner" })
  }

  @Test fun rejectsPlatformTypesInPageStateIncludingGenericArguments() {
    val fixture = ClassFileImporter().importClass(Class.forName(ROOT + "domain.InvalidUiState"))
    val targets = violations(fixture).filter { it.code == "ARCH-017" }.map { it.target }.toSet()
    assertTrue(targets.containsAll(listOf("android.content.pm.PackageInfo", ROOT + "database.entity.LCItem", "java.io.File")), targets.toString())
  }

  @Test fun rejectsIoDispatcherInUi() {
    val fixture = ClassFileImporter().importClasses(Class.forName(ROOT + "domain.about.ui.InvalidIoDispatcher"))
    assertTrue(violations(fixture.get(ROOT + "domain.about.ui.InvalidIoDispatcher")).any { it.code == "ARCH-012" })
  }

  private class InvalidAdapter {
    fun bind(store: com.absinthe.libchecker.data.InstallMarkerStore) = {
      store.isMarked(com.absinthe.libchecker.data.InstallMarkerStore.Marker.APP_LIST_INITIALIZED)
    }
  }
}
