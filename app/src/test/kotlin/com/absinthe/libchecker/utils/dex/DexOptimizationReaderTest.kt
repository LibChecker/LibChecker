package com.absinthe.libchecker.utils.dex

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.utils.dex.DexOptimizationReader.DexFileOptimizationInfo
import com.absinthe.libchecker.utils.dex.DexOptimizationReader.readOptimizationInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DexOptimizationReaderTest {
  private val target = PackageInfo().apply {
    packageName = "test.target"
    applicationInfo = ApplicationInfo().apply { sourceDir = "/data/app/test/base.apk" }
  }

  @Test
  fun oreoSkipsAllDexQueriesEvenWhenADumpWouldBeAvailable() {
    for (sdk in listOf(26, 27)) {
      val calls = mutableListOf<String>()
      val result = target.readOptimizationInfo(
        sdk = sdk,
        primaryAbi = { "armeabi-v7a".also { calls.add("target") } },
        deviceAbi = { "arm64-v8a".also { calls.add("device") } },
        systemProperty = { key -> "".also { calls.add(key) } },
        packageDump = { dump.also { calls.add("Shizuku") } },
        dexFile = { _, _ -> error("DexFile queried on API $sdk") }
      )
      assertNull(result)
      assertEquals(emptyList<String>(), calls, message = "Unexpected queries on API $sdk")
    }
  }

  @Test
  fun pieDexFileUsesTargetAbiEvenWhenDeviceIs64Bit() {
    val result = read(dumpText = null)
    assertEquals(DexFileOptimizationInfo("speed-profile", "bg-dexopt", "arm"), result)
  }

  @Test
  fun unmarkedDumpKeepsTheTargets32BitEntryAndIgnoresOtherPaths() {
    assertEquals(DexFileOptimizationInfo("speed", "install", "arm"), read(dump))
    assertEquals(DexFileOptimizationInfo("verify", "install", "arm64"), read(dump, primary = null))
  }

  @Test
  fun explicitPrimaryMarkerWinsOverTheInferredIsa() {
    val marked = dump.replace("[status=verify] [reason=install]", "[status=verify] [reason=install] [primary-abi]")
    assertEquals(DexFileOptimizationInfo("verify", "install", "arm64"), read(marked))
  }

  @Test
  fun nativeBridgeAppliesToDumpAndFallbackWithoutUsingAnUnrelatedEntry() {
    val translated = { key: String -> if (key == "ro.dalvik.vm.isa.arm") "x86" else "" }
    assertEquals(DexFileOptimizationInfo("speed", "install", "x86"), read(dump.replace("arm:", "x86:"), property = translated))
    assertEquals(DexFileOptimizationInfo("speed-profile", "bg-dexopt", "x86"), read(dump, property = translated))
    assertEquals(DexFileOptimizationInfo("speed", "install", "arm"), read(dump, property = { throw NoSuchMethodError() }))
    assertNull(read(dump, primary = "unsupported"))
  }

  private fun read(
    dumpText: String?,
    primary: String? = "armeabi-v7a",
    property: (String) -> String? = { "" }
  ) = target.readOptimizationInfo(
    sdk = if (dumpText == null) 28 else 29,
    primaryAbi = { primary },
    deviceAbi = { "arm64-v8a" },
    systemProperty = property,
    packageDump = { dumpText },
    dexFile = { path, isa ->
      assertEquals("/data/app/test/base.apk", path)
      DexFileOptimizationInfo("speed-profile", "bg-dexopt", isa)
    }
  )

  private val dump = """
    Dexopt state:
      [test.target]
        path: /data/app/test/feature.apk
          arm: [status=quicken] [reason=split] [primary-abi]
        path: /data/app/test/base.apk
          arm64: [status=verify] [reason=install]
          arm: [status=speed] [reason=install]
  """.trimIndent()
}
