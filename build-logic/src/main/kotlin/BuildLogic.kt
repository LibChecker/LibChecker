import com.android.build.api.dsl.LibraryExtension
import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.JavaBasePlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType

internal val javaToolchainVersion = JavaLanguageVersion.of(25)

class BuildLogic : Plugin<Project> {
  override fun apply(project: Project) {
    with(project) {
      pluginManager.withPlugin("com.android.application") {
        configureApplication()
      }
      pluginManager.withPlugin("com.android.library") {
        extensions.configure<LibraryExtension> { setupBaseModule() }
      }

      val ktlintVersion = extensions
        .getByType<VersionCatalogsExtension>()
        .named("libs")
        .findVersion("ktlint")
        .get()
        .requiredVersion

      pluginManager.apply("com.diffplug.spotless")
      extensions.configure<SpotlessExtension> {
        kotlin {
          target("src/**/*.kt")
          ktlint(ktlintVersion)
        }
        kotlinGradle {
          ktlint(ktlintVersion)
        }
      }

      plugins.withType<JavaBasePlugin>().configureEach {
        extensions.configure<JavaPluginExtension> {
          toolchain.languageVersion.set(javaToolchainVersion)
        }
      }

      tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
      }
    }
  }
}
