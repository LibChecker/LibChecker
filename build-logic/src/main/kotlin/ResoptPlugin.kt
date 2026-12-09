import com.android.aapt.ConfigurationOuterClass.Configuration
import com.android.aapt.Resources.ResourceTable
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.newInstance
import org.gradle.process.ExecOperations

interface Injected {
  @get:Inject
  val exec: ExecOperations
}

class ResoptPlugin : Plugin<Project> {
  @Suppress("NewApi")
  override fun apply(project: Project) {
    project.plugins.withId("com.android.application") {
      val androidComponents = project.extensions.getByType<ApplicationAndroidComponentsExtension>()
      val androidExtension = project.extensions.getByType(CommonExtension::class.java)
      val injected = project.objects.newInstance<Injected>()

      val executable = if (System.getProperty("os.name").startsWith("Windows")) "aapt2.exe" else "aapt2"
      val cfg = project.layout.projectDirectory.file("aapt2-resources.cfg")

      androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        val buildTools = androidExtension.buildToolsVersion
        val aapt2 = androidComponents.sdkComponents.sdkDirectory.map { it.file("build-tools/$buildTools/$executable") }
        val capName = variant.name.replaceFirstChar { it.uppercase() }
        val minSdk = variant.minSdk.apiLevel
        project.tasks.matching { it.name == "optimize${capName}Resources" }.configureEach {
          inputs.file(cfg).withPropertyName("resourceConfig").withPathSensitivity(PathSensitivity.NONE)
          inputs.file(aapt2).withPropertyName("resourceOptimizer").withPathSensitivity(PathSensitivity.NONE)
          inputs.property("rasterMinSdk", minSdk)
          doLast {
            val original = outputs.files.asFileTree.filter { it.extension == "ap_" }.singleFile
            val work = Files.createTempDirectory(temporaryDir.toPath(), "resopt").toFile()
            try {
              val proto = work.resolve("resources.proto")
              val filtered = work.resolve("filtered.proto")
              val binary = work.resolve("resources.apk")
              val optimized = work.resolve("optimized.apk")
              injected.exec.exec {
                commandLine(aapt2.get().asFile, "convert", "--output-format", "proto", "-o", proto, original)
              }
              val removed = removeRedundantRasters(proto, filtered, minSdk)
              injected.exec.exec {
                commandLine(
                  aapt2.get().asFile,
                  "convert",
                  "--output-format", "binary",
                  "--collapse-resource-names",
                  "--deduplicate-entry-values",
                  "--resources-config-path", cfg.asFile,
                  "-o", binary,
                  filtered
                )
              }
              // Keep the original binary XML, including manifest escaping.
              val table = ZipFile(binary).use { it.getInputStream(it.getEntry("resources.arsc")).readBytes() }
              rewriteArchive(original, optimized, removed, "resources.arsc", table)
              Files.move(
                optimized.toPath(),
                original.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
              )
            } finally {
              work.deleteRecursively()
            }
          }
        }
      }
    }
  }
}

private fun removeRedundantRasters(input: File, output: File, minSdk: Int): Set<String> {
  val table = ZipFile(input).use {
    ResourceTable.parseFrom(it.getInputStream(it.getEntry("resources.pb"))).toBuilder()
  }
  val removed = mutableSetOf<String>()
  for (pkg in table.packageBuilderList) {
    for (type in pkg.typeBuilderList) {
      if (type.name != "drawable" && type.name != "mipmap") continue
      for (entry in type.entryBuilderList) {
        // An unqualified anydpi resource wins over every concrete density on supported APIs.
        val hasVector = entry.configValueList.any {
          it.config.density == 0xfffe && it.config.sdkVersion <= minSdk &&
            it.config.onlyDensityAndVersion() && it.value.item.file.path.endsWith(".xml")
        }
        if (!hasVector) continue
        for (index in entry.configValueCount - 1 downTo 0) {
          val value = entry.getConfigValue(index)
          if (value.config.density in 1..0xfffd && value.config.sdkVersion <= minSdk &&
            value.config.onlyDensityAndVersion() && value.value.item.file.path.endsWith(".png")
          ) {
            removed += value.value.item.file.path
            entry.removeConfigValue(index)
          }
        }
      }
    }
  }
  // AAPT may share a file between entries. Keep it if any surviving value still uses it.
  for (pkg in table.packageList) {
    for (type in pkg.typeList) {
      for (entry in type.entryList) {
        for (value in entry.configValueList) removed -= value.value.item.file.path
      }
    }
  }
  rewriteArchive(input, output, removed, "resources.pb", table.build().toByteArray())
  println("Removed ${removed.size} raster files superseded by anydpi resources at minSdk $minSdk")
  return removed
}

private fun Configuration.onlyDensityAndVersion() = toBuilder().clearDensity().clearSdkVersion().build() == Configuration.getDefaultInstance()

private fun rewriteArchive(input: File, output: File, removed: Set<String>, replaced: String, data: ByteArray) {
  ZipFile(input).use { source ->
    ZipOutputStream(output.outputStream()).use { target ->
      target.setLevel(9)
      for (entry in source.entries()) {
        if (entry.name in removed) continue
        val bytes = if (entry.name == replaced) data else source.getInputStream(entry).use { it.readBytes() }
        target.putNextEntry(
          ZipEntry(entry.name).apply {
            time = entry.time
            method = entry.method
            size = bytes.size.toLong()
            crc = CRC32().apply { update(bytes) }.value
          }
        )
        target.write(bytes)
        target.closeEntry()
      }
    }
  }
}
