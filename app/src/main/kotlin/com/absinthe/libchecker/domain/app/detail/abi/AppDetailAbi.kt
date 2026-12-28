package com.absinthe.libchecker.domain.app.detail.abi

import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.ResolvedApks
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import java.io.File

data class AppDetailAbi(
  val abi: Int,
  val abiSet: Collection<Int>
)

internal fun getAppDetailAbi(
  packageInfo: PackageInfo,
  isApk: Boolean,
  members: ResolvedApks?,
  checkCancelled: () -> Unit
): AppDetailAbi? {
  val source = packageInfo.applicationInfo?.sourceDir ?: return null
  val abiSet = NativeLibraryAnalyzer.getAbiSet(
    file = File(source),
    packageInfo = packageInfo,
    isApk = isApk,
    ignoreArch = true,
    archiveSplits = members?.splits,
    selectionComplete = members?.complete != false,
    checkCancelled = checkCancelled
  )
  return buildAppDetailAbi(NativeLibraryAnalyzer.getAbi(packageInfo, isApk = isApk, abiSet = abiSet), abiSet)
}

internal fun buildAppDetailAbi(abi: Int, abiSet: Collection<Int>): AppDetailAbi {
  return AppDetailAbi(
    abi = abi,
    abiSet = abiSet.sortedByDescending { it == abi || NativeLibraryAnalyzer.isAbi64Bit(it) }
  )
}
