package com.absinthe.libchecker.architecture

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.Location
import java.net.URI
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ROOT = "com.absinthe.libchecker."
private val persistenceTypes = setOf(
  ROOT + "database.LCDao",
  ROOT + "database.LCDatabase",
  ROOT + "database.RulesRepository",
  ROOT + "data.InstallMarkerStore",
  ROOT + "domain.app.sync.AppListInitializationStore"
)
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

private fun violations(type: JavaClass): List<String> {
  val shared = type.name.startsWith(ROOT + "view.")
  if (type.name.startsWith(ROOT + "features.")) return listOf("ARCH-006 Move to domain: ${type.name}")
  val controller = type.isController()
  val domain = type.name.startsWith(ROOT + "domain.")
  val reader = listOf("apk", "dex", "elf").any { type.name.startsWith(ROOT + "utils.$it.") }
  val owner = type.name.substringBefore('$').removeSuffix("Kt")
  val useCase = domain && (".usecase." in type.name || owner.endsWith("UseCase"))
  if (!shared && !controller && !domain && !reader) return emptyList()
  return type.directDependenciesFromSelf.mapNotNull { edge ->
    val target = edge.targetClass.name
    val persistence = (shared || controller) && (
      target.substringBefore('$') in persistenceTypes || edge.targetClass.isAnnotatedWith("androidx.room3.Dao") ||
        edge.targetClass.isAssignableTo("androidx.room3.RoomDatabase")
      )
    when {
      domain && target.startsWith(ROOT + "data.") -> "ARCH-007 Depend on domain contracts: ${edge.description}"
      (reader || useCase) && edge.targetClass.isUiDependency() -> "ARCH-008 Keep analysis and use cases independent of UI: ${edge.description}"
      shared && (target.startsWith(ROOT + "data.") || persistence) -> "ARCH-001 Pass prepared state: ${edge.description}"
      persistence -> "ARCH-002 Use a ViewModel or use case: ${edge.description}"
      else -> null
    }
  }
}

class ArchitectureTest {
  @Test fun productionBoundaries() {
    val anchors = listOf("domain.home.ui.MainActivity", "utils.manifest.ManifestReader", "view.app.ResourcePreviewButton", "database.LCDao")
    // Resolve production jars or IDE class directories without importing test fixtures.
    val locations = anchors.map {
      val resource = (ROOT + it).replace('.', '/') + ".class"
      val url = requireNotNull(javaClass.getResource("/" + resource))
      Location.of(URI(url.toExternalForm().removeSuffix(resource)))
    }.distinct()
    val classes = ClassFileImporter().importLocations(locations)
    check(classes.isNotEmpty()) { "No production classes imported from $locations" }
    anchors.forEach { classes.get(ROOT + it) }
    check(classes.get(ROOT + anchors.first()).isController())
    check(classes.none { it.name == javaClass.name })
    val actual = classes.filter { it.name.startsWith(ROOT) }.flatMap(::violations)
    check(actual.isEmpty()) { actual.sorted().joinToString("\n") }
  }

  @Test fun rejectsDataAndUiDependenciesInUseCases() {
    val named = ROOT + "domain.InvalidBoundaryUseCase"
    val facade = named + "Kt"
    val packaged = ROOT + "domain.usecase.InvalidDependency"
    val fixture = ClassFileImporter().importClasses(Class.forName(named), Class.forName(facade), Class.forName(packaged))
    assertTrue(violations(fixture.get(named)).any { it.startsWith("ARCH-007") })
    for (name in listOf(named, facade, packaged)) {
      assertTrue(name, violations(fixture.get(name)).any { it.startsWith("ARCH-008") })
    }
  }

  @Test fun detectsPersistenceInsideLambda() {
    val fixture = ClassFileImporter().importPackages(javaClass.packageName).filter { it.name.startsWith(InvalidAdapter::class.java.name) }
    val errors = fixture.flatMap(::violations)
    assertTrue(errors.any { "isMarked" in it && "ARCH-002" in it })
  }

  @Test fun distinguishesRetiredPackagesAndDaoAccessFromEntityBinding() {
    val classes = ClassFileImporter().importClasses(
      Class.forName(ROOT + "features.RetiredPackageFixture"),
      DaoAdapter::class.java,
      EntityAdapter::class.java
    )
    assertTrue(violations(classes.get(ROOT + "features.RetiredPackageFixture")).single().startsWith("ARCH-006"))
    assertTrue(violations(classes.get(DaoAdapter::class.java)).any { it.startsWith("ARCH-002") })
    assertTrue(violations(classes.get(EntityAdapter::class.java)).isEmpty())
  }

  private class DaoAdapter(val dao: com.absinthe.libchecker.database.LCDao)
  private class EntityAdapter(val item: com.absinthe.libchecker.database.entity.LCItem)

  @Test fun rejectsJavaViewField() {
    val fixture = ClassFileImporter().importClasses(Class.forName(ROOT + "view.InvalidView"))
    assertTrue(fixture.flatMap(::violations).any { it.startsWith("ARCH-001") })
  }

  private class InvalidAdapter {
    fun bind(store: com.absinthe.libchecker.data.InstallMarkerStore) = {
      store.isMarked(com.absinthe.libchecker.data.InstallMarkerStore.Marker.APP_LIST_INITIALIZED)
    }
  }
}
