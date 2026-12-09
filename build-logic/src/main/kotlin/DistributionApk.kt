import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.BuiltArtifactsLoader
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

internal fun Project.registerDistributionApks(metadata: TaskProvider<Task>) {
  val android = extensions.getByType<ApplicationExtension>()
  val components = extensions.getByType<ApplicationAndroidComponentsExtension>()
  components.onVariants(components.selector().withBuildType("release")) { variant ->
    val signing = requireNotNull(android.buildTypes.getByName("release").signingConfig)
    val buildToolsVersion = android.buildToolsVersion
    val tools = components.sdkComponents.sdkDirectory.map { it.dir("build-tools/$buildToolsVersion") }
    val executable = if (System.getProperty("os.name").startsWith("Windows")) "zipalign.exe" else "zipalign"
    val apkSigning = variant.signingConfig
    val suffix = variant.name.replaceFirstChar { it.uppercase() }
    val assemble = "assemble$suffix"
    tasks.matching { it.name == assemble }.configureEach { dependsOn(metadata) }
    tasks.register<DistributionApk>("distribute$suffix") {
      dependsOn(assemble)
      releaseInfo.from(metadata)
      apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
      loader.set(variant.artifacts.getBuiltArtifactsLoader())
      output.set(layout.buildDirectory.dir("outputs/distribution/${variant.name}"))
      zipalign.set(tools.map { it.file(executable) })
      apkSigner.set(tools.map { it.file("lib/apksigner.jar") })
      keyStore.fileValue(signing.storeFile)
      alias.set(signing.keyAlias)
      storePassword.set(signing.storePassword)
      keyPassword.set(signing.keyPassword)
      signingFlags.addAll(
        apkSigning.enableV1Signing.zip(apkSigning.enableV2Signing) { v1, v2 ->
          listOf("--v1-signing-enabled", v1.toString(), "--v2-signing-enabled", v2.toString())
        }
      )
      signingFlags.addAll(
        apkSigning.enableV3Signing.zip(apkSigning.enableV4Signing) { v3, v4 ->
          listOf("--v3-signing-enabled", v3.toString(), "--v4-signing-enabled", v4.toString())
        }
      )
    }
  }
}

@DisableCachingByDefault(because = "Produces locally signed distribution APKs")
abstract class DistributionApk : DefaultTask() {
  @get:InputFiles abstract val releaseInfo: ConfigurableFileCollection

  @get:InputDirectory abstract val apkDirectory: DirectoryProperty

  @get:Internal abstract val loader: Property<BuiltArtifactsLoader>

  @get:InputFile abstract val zipalign: RegularFileProperty

  @get:InputFile abstract val apkSigner: RegularFileProperty

  @get:InputFile abstract val keyStore: RegularFileProperty

  @get:Input abstract val alias: Property<String>

  @get:Internal abstract val storePassword: Property<String>

  @get:Internal abstract val keyPassword: Property<String>

  @get:Input abstract val signingFlags: ListProperty<String>

  @get:OutputDirectory abstract val output: DirectoryProperty

  @get:Inject abstract val exec: ExecOperations

  @get:Inject abstract val fs: FileSystemOperations

  @TaskAction
  fun distribute() {
    val apks = requireNotNull(loader.get().load(apkDirectory.get()))
    val staged = temporaryDir.resolve("distribution")
    fs.sync {
      from(apkDirectory)
      from(releaseInfo)
      exclude("**/*.apk", "**/*.idsig")
      into(staged)
    }
    for (artifact in apks.elements) {
      val input = artifact.path.toFile()
      val signed = staged.resolve(input.relativeTo(apkDirectory.get().asFile))
      val aligned = temporaryDir.resolve("aligned.apk")
      val started = System.nanoTime()
      exec.exec { commandLine(zipalign.get(), "-f", "-P", "16", "-z", "4", input, aligned) }
      logger.lifecycle("Zopfli ${input.name}: ${(System.nanoTime() - started) / 1_000_000} ms")
      exec.javaexec {
        classpath(apkSigner)
        mainClass.set("com.android.apksigner.ApkSignerTool")
        environment("LC_STORE_PASSWORD", storePassword.get())
        environment("LC_KEY_PASSWORD", keyPassword.get())
        args("sign", "--ks", keyStore.get(), "--ks-key-alias", alias.get())
        args("--ks-pass", "env:LC_STORE_PASSWORD", "--key-pass", "env:LC_KEY_PASSWORD")
        args(signingFlags.get())
        args("--out", signed, aligned)
      }
      exec.exec { commandLine(zipalign.get(), "-c", "-P", "16", "4", signed) }
      exec.javaexec {
        classpath(apkSigner)
        mainClass.set("com.android.apksigner.ApkSignerTool")
        args("verify", signed)
      }
    }
    fs.sync {
      from(staged)
      into(output)
    }
  }
}
