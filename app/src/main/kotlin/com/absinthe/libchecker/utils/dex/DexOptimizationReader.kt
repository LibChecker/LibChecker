package com.absinthe.libchecker.utils.dex

import android.content.pm.ApplicationInfo
import android.content.pm.ApplicationInfoHidden
import android.content.pm.PackageInfo
import android.os.Build
import android.os.SystemProperties
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.ShizukuManager
import dev.rikka.tools.refine.Refine
import hidden.DexFileHidden
import timber.log.Timber

object DexOptimizationReader {
  fun PackageInfo.getDexFileOptimizationInfo(): DexFileOptimizationInfo? {
    return readOptimizationInfo(
      sdk = Build.VERSION.SDK_INT,
      primaryAbi = { Refine.unsafeCast<ApplicationInfoHidden>(it).primaryCpuAbi },
      deviceAbi = { Build.SUPPORTED_ABIS.firstOrNull() },
      systemProperty = { SystemProperties.get(it) },
      packageDump = ::readPackageDump,
      dexFile = ::readDexFile
    )
  }

  internal fun PackageInfo.readOptimizationInfo(
    sdk: Int,
    primaryAbi: (ApplicationInfo) -> String?,
    deviceAbi: () -> String?,
    systemProperty: (String) -> String?,
    packageDump: (String) -> String?,
    dexFile: (String, String) -> DexFileOptimizationInfo?
  ): DexFileOptimizationInfo? {
    if (!OsUtils.atLeastP(sdk)) return null
    val app = applicationInfo ?: return null
    val sourceDir = app.sourceDir ?: return null
    val abi = runCatching { primaryAbi(app) }.getOrNull()?.takeIf(String::isNotBlank) ?: deviceAbi()
    // Like PackageManager's InstructionSets, use the target ABI and account for native bridges.
    val instructionSet = ABI_TO_INSTRUCTION_SET_MAP[abi]?.let { isa ->
      runCatching { systemProperty("ro.dalvik.vm.isa.$isa") }.getOrNull()?.takeIf(String::isNotBlank) ?: isa
    }
    return packageDump(packageName)?.let { parseDexoptDump(it, packageName, sourceDir, instructionSet) }
      ?: instructionSet?.let { dexFile(sourceDir, it) }
  }

  data class DexFileOptimizationInfo(
    val status: String,
    val reason: String,
    val instructionSet: String? = null
  )

  private data class DexoptDumpInfo(
    val instructionSet: String,
    val status: String,
    val reason: String,
    val isPrimaryAbi: Boolean
  )

  private fun readPackageDump(packageName: String): String? {
    if (!ShizukuManager.requireAvailable()) {
      return null
    }

    return runCatching {
      ShizukuManager.dumpPackageService(arrayOf(packageName))
    }.onFailure {
      Timber.w(it, "getDexFileOptimizationInfo: package dump failed")
    }.getOrNull()
  }

  private fun readDexFile(sourceDir: String, instructionSet: String): DexFileOptimizationInfo? {
    if (!OsUtils.atLeastP()) return null
    return runCatching {
      val info = DexFileHidden.getDexFileOptimizationInfo(sourceDir, instructionSet)
      DexFileOptimizationInfo(info.status, info.reason, instructionSet)
    }.onFailure {
      Timber.w(it, "getDexFileOptimizationInfo: DexFile fallback failed")
    }.getOrNull()?.also {
      Timber.d("getDexFileOptimizationInfo: fallback status=${it.status}, reason=${it.reason}, isa=${it.instructionSet}")
    }
  }

  private fun parseDexoptDump(
    dump: String,
    packageName: String,
    sourceDir: String,
    preferredInstructionSet: String?
  ): DexFileOptimizationInfo? {
    val entries = mutableListOf<DexoptDumpInfo>()
    var inDexoptState = false
    var inTargetPackage = false
    var inTargetPath = false

    for (line in dump.lineSequence()) {
      val value = line.trim()
      when {
        value == "Dexopt state:" -> {
          inDexoptState = true
          inTargetPackage = false
          inTargetPath = false
        }

        inDexoptState && value == "[$packageName]" -> {
          inTargetPackage = true
          inTargetPath = false
        }

        inTargetPackage && value.startsWith("[") && value.endsWith("]") -> {
          if (entries.isNotEmpty()) {
            break
          }
          inTargetPackage = false
          inTargetPath = false
        }

        inTargetPackage && value.startsWith("path: ") -> {
          if (entries.isNotEmpty()) {
            break
          }
          inTargetPath = value.removePrefix("path: ").substringBefore(' ') == sourceDir
        }

        inTargetPackage && inTargetPath -> {
          val match = DEXOPT_STATUS_PATTERN.matchEntire(value) ?: continue
          entries += DexoptDumpInfo(
            instructionSet = match.groupValues[1],
            status = match.groupValues[2],
            reason = match.groupValues[3],
            isPrimaryAbi = match.groupValues[4].contains("[primary-abi]")
          )
        }
      }
    }

    val entry = entries.firstOrNull { it.isPrimaryAbi }
      ?: entries.firstOrNull { it.instructionSet == preferredInstructionSet }
    return entry?.let {
      DexFileOptimizationInfo(it.status, it.reason, it.instructionSet)
    }
  }

  private val DEXOPT_STATUS_PATTERN = Regex("""^(\S+):\s+\[status=([^\]]+)]\s+\[reason=([^\]]+)](.*)$""")

  // Keep in sync with `ABI_TO_INSTRUCTION_SET_MAP` in
  // libcore/libart/src/main/java/dalvik/system/VMRuntime.java.
  private val ABI_TO_INSTRUCTION_SET_MAP = mapOf(
    "armeabi" to "arm",
    "armeabi-v7a" to "arm",
    "x86" to "x86",
    "x86_64" to "x86_64",
    "arm64-v8a" to "arm64",
    "arm64-v8a-hwasan" to "arm64",
    "riscv64" to "riscv64"
  )
}
