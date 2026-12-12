package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import android.content.pm.ApplicationInfoHidden
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveCodec
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import dev.rikka.tools.refine.Refine
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import okio.ByteString
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import timber.log.Timber

// Only stable resource-selection inputs belong in a cross-process key. A parcel of the
// entire Configuration also contains window state and a process-local sequence number.
internal fun snapshotResourceConfiguration(configuration: Configuration): ByteArray {
  val digest = HashingSink.sha256(blackholeSink())
  DataOutputStream(digest.buffer().outputStream()).use { output ->
    output.writeUTF(LocaleList.getDefault().toLanguageTags())
    for (config in listOf(Resources.getSystem().configuration, configuration)) {
      output.writeUTF(config.locales.toLanguageTags())
      output.writeInt(config.mcc)
      output.writeInt(config.mnc)
      output.writeInt(config.screenLayout)
      output.writeInt(config.uiMode)
      output.writeInt(config.colorMode)
      output.writeInt(config.orientation)
      output.writeInt(config.densityDpi)
      output.writeInt(config.smallestScreenWidthDp)
      output.writeInt(config.screenWidthDp)
      output.writeInt(config.screenHeightDp)
      output.writeInt(config.touchscreen)
      output.writeInt(config.keyboard)
      output.writeInt(config.keyboardHidden)
      output.writeInt(config.hardKeyboardHidden)
      output.writeInt(config.navigation)
      output.writeInt(config.navigationHidden)
      output.writeFloat(config.fontScale)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) output.writeInt(config.fontWeightAdjustment)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) output.writeInt(config.grammaticalGender)
    }
  }
  return digest.hash.toByteArray()
}

// Resource overlays and shared APKs often belong to many packages. Fingerprint each
// ordered combination once per scan, then recheck the files before accepting its results.
internal class SnapshotResourceRevisions {
  private data class Stamp(val files: ArtifactRevision?, val digest: ByteString?)

  private val stamps = ConcurrentHashMap<List<List<String>?>, Stamp>()

  fun fingerprint(info: PackageInfo): ByteString? {
    val app = info.applicationInfo ?: return null
    val paths = try {
      val hidden = Refine.unsafeCast<ApplicationInfoHidden>(app)
      listOf(
        if (app.publicSourceDir == app.sourceDir) null else listOfNotNull(app.publicSourceDir),
        if (app.splitPublicSourceDirs.contentEquals(app.splitSourceDirs)) null else app.splitPublicSourceDirs.orEmpty().toList(),
        hidden.resourceDirs.orEmpty().toList(),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) hidden.overlayPaths.orEmpty().toList() else emptyList(),
        // ResourcesManager ignores code-only JARs and native sonames.
        app.sharedLibraryFiles.orEmpty().filter { it.endsWith(".apk") }
      )
    } catch (_: LinkageError) {
      return null
    }
    return stamps.computeIfAbsent(paths) { groups ->
      val files = groups.flatMap { it.orEmpty() }.distinct().map(::File)
      val revision = if (files.isEmpty()) null else ArtifactRevision.capture(0L, files)
      if (revision != null && !revision.isReadable) return@computeIfAbsent Stamp(revision, null)
      val digest = HashingSink.sha256(blackholeSink())
      DataOutputStream(digest.buffer().outputStream()).use { output ->
        for (group in groups) {
          output.writeInt(group?.size ?: -1)
          group?.forEach(output::writeUTF)
        }
        revision?.writeTo(output)
      }
      Stamp(revision, digest.hash)
    }.digest
  }

  fun isCurrent(): Boolean = try {
    stamps.values.all { it.digest == null || it.files?.isCurrent() != false }
  } catch (_: SecurityException) {
    false
  }
}

internal fun PackageInfo.snapshotArtifactRevision(): ArtifactRevision? {
  val app = applicationInfo ?: return null
  val base = app.sourceDir ?: return null
  return try {
    val files = buildList {
      add(File(base))
      PackageUtils.getSplitsSourceDir(this@snapshotArtifactRevision)?.forEach { add(File(it)) }
      app.nativeLibraryDir?.let(::File)?.takeIf { it.isDirectory }?.let { dir ->
        val libs = dir.listFiles { file -> file.isFile && file.name.endsWith(".so") } ?: return null
        addAll(libs.sortedBy { it.name })
      }
    }
    ArtifactRevision.capture(lastUpdateTime, files).takeIf { it.isReadable }
  } catch (failure: SecurityException) {
    Timber.w(failure, "Snapshot APK files inaccessible")
    null
  }
}

// Hash the selected row itself: imports and restores can replace a baseline at the same timestamp.
internal fun liveSnapshotCacheKey(
  timestamp: Long,
  previous: SnapshotItem?,
  installed: PackageInfo,
  tracked: Boolean,
  revision: ArtifactRevision,
  resources: ByteString,
  codec: SnapshotArchiveCodec,
  configuration: ByteArray
): String {
  val digest = HashingSink.sha256(blackholeSink())
  DataOutputStream(digest.buffer().outputStream()).use { output ->
    output.writeInt(BuildConfig.VERSION_CODE)
    output.writeInt(2) // Diff semantics: unavailable lists are unknown, never additions or removals.
    output.writeInt(configuration.size)
    output.write(configuration)
    output.writeUTF(Build.FINGERPRINT)
    output.writeLong(timestamp)
    output.writeUTF(installed.packageName)
    output.writeBoolean(tracked)
    output.writeBoolean(installed.isArchivedPackage())
    output.writeLong(installed.getVersionCode())
    output.writeLong(installed.firstInstallTime)
    output.writeLong(installed.lastUpdateTime)
    output.writeInt(installed.applicationInfo?.flags ?: 0)
    output.writeBoolean(installed.applicationInfo?.let(FreezeUtils::isAppFrozen) == true)
    resources.write(output)
    revision.writeTo(output)
    previous?.let { codec.write(it, output) }
  }
  return digest.hash.hex()
}
