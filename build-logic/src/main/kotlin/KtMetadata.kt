import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.tooling.BuildKotlinToolingMetadataTask

internal fun Project.includeKotlinToolingMetadataInApk() {
  val name = BuildKotlinToolingMetadataTask.defaultTaskName
  val metadata = if (name in tasks.names) {
    tasks.named<BuildKotlinToolingMetadataTask>(name)
  } else {
    tasks.register<BuildKotlinToolingMetadataTask.FromKotlinExtension>(name) {
      group = "build"
      description = "Build metadata json file containing information about the used Kotlin tooling"
    }
  }
  extensions.configure<ApplicationAndroidComponentsExtension> {
    onVariants { variant ->
      if (!variant.debuggable) {
        val capName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val appendTask = tasks.register<CopyKotlinToolingMetadataForApkTask>(
          "include${capName}KotlinToolingMetadataInApk"
        ) {
          inputFile.fileProvider(metadata.map { it.outputFile })
        }
        variant.artifacts
          .forScope(ScopedArtifacts.Scope.PROJECT)
          .use(appendTask)
          .toAppend(ScopedArtifact.JAVA_RES) { it.outputDirectory }
      }
    }
  }
}

abstract class CopyKotlinToolingMetadataForApkTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val inputFile: RegularFileProperty

  @get:OutputDirectory
  abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun run() {
    val input = inputFile.get().asFile
    input.copyTo(outputDirectory.file(input.name).get().asFile, overwrite = true)
  }
}
