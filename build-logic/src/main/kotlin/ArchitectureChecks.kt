import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.work.DisableCachingByDefault

private fun Configuration.checkedGraph(app: Boolean, foss: Boolean, runtime: Boolean) =
  incoming.resolutionResult.rootComponent.map { root ->
    val visited = mutableSetOf(root.id)
    val queue = ArrayDeque<Pair<ResolvedComponentResult, String>>()
    queue.add(root to root.id.displayName)
    while (queue.isNotEmpty()) {
      val (parent, path) = queue.removeFirst()
      for (dependency in parent.dependencies) {
        check(dependency is ResolvedDependencyResult) { "Unresolved dependency via $path: $dependency" }
        val child = dependency.selected
        val id = child.id
        if (!visited.add(id)) continue
        val route = "$path -> ${id.displayName}"
        if (id is ProjectComponentIdentifier) {
          check(app || id.projectPath != ":app") { "ARCH-003 Library depends on product: $route" }
          check(!app || !runtime || id.projectPath != ":hidden-api") { "ARCH-003 Compile-only stubs at runtime: $route" }
        }
        if (foss && id is ModuleComponentIdentifier) {
          check(id.group !in setOf("com.google.firebase", "com.google.android.gms")) { "ARCH-005 Market dependency in FOSS: $route" }
        }
        queue.add(child to route)
      }
    }
    if (app && !runtime) {
      check(visited.filterIsInstance<ProjectComponentIdentifier>().any { it.projectPath == ":hidden-api" }) {
        "ARCH-003 Missing compile-time hidden API stubs"
      }
    }
    visited.map { it.displayName }.sorted()
  }

@DisableCachingByDefault(because = "Validates resolved graphs and asset ownership without producing files")
abstract class CheckArchitecture : DefaultTask() {
  @get:Input abstract val graphs: ListProperty<String>

  @get:InputFiles abstract val assets: ConfigurableFileCollection

  @TaskAction
  fun verify() {
    check(graphs.get().isNotEmpty()) { "No production dependency graphs checked" }
    for (root in assets.files) {
      for (file in root.walkTopDown().filter { it.isFile }) {
        val path = file.relativeTo(root).invariantSeparatorsPath
        check(file.name != "rules.db" && !(path.startsWith("lcrules/") && file.name == "metadata.json")) {
          "ARCH-004 App overrides bundled Rules data: $file"
        }
      }
    }
  }
}

fun Project.registerLibraryBoundaries() {
  val verify = tasks.register<CheckArchitecture>("checkArchitectureBoundaries")
  extensions.getByType<LibraryAndroidComponentsExtension>().onVariants { variant ->
    val compile = variant.compileConfiguration.checkedGraph(app = false, foss = false, runtime = false)
    val runtime = variant.runtimeConfiguration.checkedGraph(app = false, foss = false, runtime = true)
    verify.configure {
      graphs.addAll(compile)
      graphs.addAll(runtime)
    }
  }
}

fun Project.registerAppBoundaries(bundle: Configuration) {
  val expected = bundle.incoming.resolutionResult.rootComponent.map { root ->
    (root.dependencies.single() as ResolvedDependencyResult).selected.id.displayName
  }
  val verify = tasks.register<CheckArchitecture>("checkArchitectureBoundaries") {
    dependsOn(":compat:checkArchitectureBoundaries", ":hidden-api:checkArchitectureBoundaries")
  }
  extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    val name = variant.name
    val foss = variant.productFlavors.any { it.second == "foss" }
    val compile = variant.compileConfiguration.checkedGraph(app = true, foss = foss, runtime = false)
    val runtime = variant.runtimeConfiguration.checkedGraph(app = true, foss = foss, runtime = true)
    val directories = requireNotNull(variant.sources.assets).all
    verify.configure {
      graphs.addAll(compile)
      graphs.addAll(runtime.zip(expected) { graph, rules ->
        check(rules in graph) { "ARCH-004 $name must use the tested Rules component $rules" }
        graph
      })
      assets.from(directories)
    }
  }
}
