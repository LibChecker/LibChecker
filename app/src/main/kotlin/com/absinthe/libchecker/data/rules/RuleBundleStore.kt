package com.absinthe.libchecker.data.rules

import android.util.AtomicFile
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleBundleMetadata
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.copyToLimited
import com.absinthe.rulesbundle.RuleReader
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.zip.ZipFile
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.sink
import okio.source

/** Immutable directories remain available to readers until process restart. */
class RuleBundleStore(
  private val root: File,
  private val validateDatabase: (File) -> Unit = { RuleReader.open(it).use { } },
  private val readPointer: (File) -> ByteArray = { AtomicFile(it).readFully() },
  private val writePointer: (File, ByteArray) -> Unit = { file, bytes ->
    val atomic = AtomicFile(file)
    val stream = atomic.startWrite()
    runCatching {
      stream.write(bytes)
      atomic.finishWrite(stream)
    }.getOrElse { failure ->
      atomic.failWrite(stream)
      throw failure
    }
  }
) {
  data class Installed(val directory: File, val manifest: RuleBundleManifest) {
    val database: File get() = File(directory, "rules.db")
  }

  fun installed(manifest: RuleBundleManifest): Installed? {
    val directory = File(root, manifest.androidArtifact().sha256)
    return Installed(directory, manifest).takeIf { it.database.isFile && File(directory, "archive.zip").isFile }
  }

  private fun referencedDirectories(): List<File> = listOf("current", "previous").mapNotNull { pointer ->
    runCatching {
      val digest = readPointer(File(root, pointer)).decodeToString().trim()
      require(RuleBundleManifest.SHA256.matches(digest))
      File(root, digest)
    }.getOrNull()
  }.distinct()

  private fun readCandidate(directory: File): Installed? = runCatching {
    val manifest = parseManifest(File(directory, "manifest.json").readText())
    require(manifest.androidArtifact().sha256 == directory.name)
    Installed(directory, manifest)
  }.getOrNull()

  @Synchronized
  fun candidates(): List<Installed> = referencedDirectories().mapNotNull(::readCandidate)

  @Synchronized
  fun install(manifest: RuleBundleManifest, archive: File, activate: Boolean = true, repairExisting: Boolean = false): Installed {
    val artifact = manifest.androidArtifact()
    require(archive.length() == artifact.size && archive.sha256() == artifact.sha256) { "Rule archive checksum/size mismatch" }
    check(root.mkdirs() || root.isDirectory)
    val staging = File(root, "staging")
    staging.deleteRecursively()
    check(staging.mkdir())
    try {
      extract(archive, staging)
      val metadata = JsonUtil.json.decodeFromString<RuleBundleMetadata>(File(staging, "metadata.json").readText())
      require(metadata == manifest.metadata) { "Rule metadata does not match manifest" }
      validateDatabase(File(staging, "rules.db"))
      archive.inputStream().use { input ->
        FileOutputStream(File(staging, "archive.zip")).use { output ->
          input.copyTo(output)
          output.fd.sync()
        }
      }
      File(staging, "manifest.json").writeSynced(JsonUtil.json.encodeToString(manifest).toByteArray())
      val target = File(root, artifact.sha256)
      if (target.exists()) {
        val intact = staging.walkTopDown().filter(File::isFile).all { file ->
          val existing = File(target, file.relativeTo(staging).path)
          existing.isFile && existing.sha256() == file.sha256()
        } && !File(target, "invalid").exists()
        if (!intact) {
          check(repairExisting) { "Installed rule bundle was modified" }
          val quarantine = File(root, "damaged-${artifact.sha256}")
          quarantine.deleteRecursively()
          check(target.renameTo(quarantine)) { "Cannot isolate damaged rules" }
          if (!staging.renameTo(target)) {
            check(quarantine.renameTo(target))
            error("Cannot restore verified rules")
          }
          quarantine.deleteRecursively()
        }
      } else {
        check(staging.renameTo(target)) { "Cannot publish rule bundle" }
      }
      return Installed(target, manifest).also { if (activate) publishInstalled(it) }
    } finally {
      staging.deleteRecursively()
    }
  }

  @Synchronized
  internal fun publishInstalled(installed: Installed) {
    val digest = installed.directory.name
    val candidates = candidates()
    val latest = candidates.maxByOrNull { it.manifest.dataVersion }
    require(latest == null || installed.manifest.dataVersion > latest.manifest.dataVersion || digest == latest.directory.name) {
      "Rule rollback requires a forward dataVersion"
    }
    val previous = candidates.firstOrNull { runCatching { validateInstalled(it) }.isSuccess }
      ?.directory?.name?.takeIf { it != digest }
    val originals = linkedMapOf<File, ByteArray?>()
    fun publish(name: String, value: String) {
      val file = File(root, name)
      originals[file] = try {
        readPointer(file)
      } catch (missing: FileNotFoundException) {
        if (file.exists()) throw missing
        null
      }
      writeVerifiedPointer(file, value.toByteArray())
    }
    try {
      if (previous != null) publish("previous", previous)
      publish("current", digest)
    } catch (failure: Exception) {
      for ((file, original) in originals.entries.reversed()) {
        try {
          if (original == null) {
            check(!file.exists() || file.delete()) { "Cannot remove failed rule pointer ${file.name}" }
          } else {
            writeVerifiedPointer(file, original)
          }
        } catch (rollback: Exception) {
          failure.addSuppressed(rollback)
        }
      }
      throw failure
    }
  }

  fun validateInstalled(installed: Installed) {
    require(!File(installed.directory, "invalid").exists())
    val artifact = installed.manifest.androidArtifact()
    val archive = File(installed.directory, "archive.zip")
    require(archive.length() == artifact.size && archive.sha256() == artifact.sha256)
    ZipFile(archive).use { zip ->
      require(zip.size() == 2 && zip.entries().asSequence().map { it.name }.toSet() == REQUIRED_FILES)
      zip.entries().asSequence().forEach { entry ->
        require(allowedPath(entry.name))
        val file = File(installed.directory, entry.name)
        require(file.isFile && file.length() == entry.size)
        val sink = HashingSink.sha256(blackholeSink())
        zip.getInputStream(entry).source().buffer().use { it.readAll(sink) }
        require(file.sha256() == sink.hash.hex()) { "Installed rule file changed" }
      }
    }
    val metadata = JsonUtil.json.decodeFromString<RuleBundleMetadata>(File(installed.directory, "metadata.json").readText())
    require(metadata == installed.manifest.metadata)
    validateDatabase(installed.database)
  }

  private fun extract(archive: File, directory: File) {
    ZipFile(archive).use { zip ->
      val entries = zip.entries().asSequence().toList()
      require(entries.size == 2 && entries.map { it.name }.toSet() == REQUIRED_FILES)
      require(entries.map { it.name }.toSet().size == entries.size) { "Duplicate archive entries" }
      var total = 0L
      for (entry in entries) {
        require(!entry.isDirectory && allowedPath(entry.name)) { "Unexpected rule archive path" }
        val maximum = when {
          entry.name == "rules.db" -> 32L * 1024 * 1024
          else -> 64L * 1024
        }
        val destination = File(directory, entry.name)
        check(destination.parentFile!!.mkdirs() || destination.parentFile!!.isDirectory)
        zip.getInputStream(entry).use { input ->
          FileOutputStream(destination).use { output ->
            val copyLimit = minOf(maximum, MAX_EXPANDED_BYTES - total)
            require(copyLimit >= 0) { "Rule archive exceeds extraction limits" }
            total += input.source().copyToLimited(output.sink(), copyLimit) {
              throw IllegalArgumentException("Rule archive exceeds extraction limits")
            }
            output.fd.sync()
          }
        }
      }
      require(REQUIRED_FILES.all { File(directory, it).isFile })
    }
  }

  /** Call only while the repository holds the reader lock and no readers are using this download store. */
  @Synchronized
  fun pruneUnreferenced(retained: Set<File>, baselineVersion: Int = 0) {
    // A newer manifest may be unreadable after a downgrade. Keep the pointed
    // archive for recovery without letting it bypass validation for activation.
    val referenced = referencedDirectories().filter { directory ->
      val candidate = readCandidate(directory)
      if (candidate == null) {
        val archive = File(directory, "archive.zip")
        archive.isFile && archive.length() in 1..MAX_ARCHIVE_BYTES && archive.sha256() == directory.name
      } else {
        candidate.manifest.dataVersion > baselineVersion && runCatching { validateInstalled(candidate) }.isSuccess
      }
    }
    val keep = (retained + referenced).map { it.canonicalFile }.toSet()
    root.listFiles()?.filter { RuleBundleManifest.SHA256.matches(it.name) && it.canonicalFile !in keep }
      ?.forEach { directory -> check(directory.deleteRecursively()) { "Cannot remove unused rule dataset" } }
  }

  private fun writeVerifiedPointer(file: File, bytes: ByteArray) {
    writePointer(file, bytes)
    // AtomicFile.finishWrite can log a failed rename and still return normally.
    check(readPointer(file).contentEquals(bytes)) { "Cannot publish rule pointer ${file.name}" }
  }

  companion object {
    const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 64L * 1024 * 1024
    private val REQUIRED_FILES = setOf("rules.db", "metadata.json")

    internal fun allowedPath(path: String): Boolean = path in REQUIRED_FILES

    fun parseManifest(text: String): RuleBundleManifest = JsonUtil.json.decodeFromString<RuleBundleManifest>(text).also { it.androidArtifact() }

    internal fun File.sha256(): String {
      val sink = HashingSink.sha256(blackholeSink())
      source().buffer().use { it.readAll(sink) }
      return sink.hash.hex()
    }

    private fun File.writeSynced(bytes: ByteArray) = FileOutputStream(this).use {
      it.write(bytes)
      it.fd.sync()
    }
  }
}
