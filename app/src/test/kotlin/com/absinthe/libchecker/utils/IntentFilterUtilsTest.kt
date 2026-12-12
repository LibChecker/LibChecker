package com.absinthe.libchecker.utils

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.utils.extensions.declaredApkPaths
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class IntentFilterUtilsTest {
  @Test fun successfulFallbackKeepsActionsButCannotRuleOutProviderActions() {
    fun component(type: Int, action: String) = ParsedComponent(type, "shared", listOf(ParsedIntentFilter(listOf(action), emptyList(), emptyList())))
    val receiver = component(RECEIVER, "broadcast")
    val provider = component(PROVIDER, "provider")
    var broken = true
    var incomplete = 0
    fun scan(requireProviders: Boolean) = IntentFilterUtils.readComponents(
      listOf("base"),
      onIncomplete = { incomplete++ },
      requireProviders = requireProviders,
      readFallback = { listOf(receiver) }
    ) {
      if (broken) error("Malformed manifest")
      listOf(receiver, provider)
    }.actionsByComponent()

    assertEquals(setOf("broadcast"), scan(requireProviders = false)[RECEIVER to "shared"])
    assertEquals(0, incomplete)
    assertEquals(setOf("broadcast"), scan(requireProviders = true)[RECEIVER to "shared"])
    assertEquals(1, incomplete)
    broken = false
    assertEquals(setOf("provider"), scan(requireProviders = true)[PROVIDER to "shared"])
    assertEquals(1, incomplete)
  }

  @Test fun actionLookupStopsAtFirstHitAndFullIndexVisitsEachDeclaredPathOnce() {
    val info = PackageInfo().apply {
      applicationInfo = ApplicationInfo().apply {
        sourceDir = "base"
        splitSourceDirs = arrayOf("base", "z", "a", "z")
      }
    }
    val reads = mutableListOf<String>()
    val components = IntentFilterUtils.readComponents(info.declaredApkPaths()) { path ->
      reads.add(path)
      val type = if (path == "a") RECEIVER else ACTIVITY
      listOf(ParsedComponent(type, "shared", listOf(ParsedIntentFilter(listOf(path, "repeat"), emptyList(), emptyList()))))
    }
    assertEquals(ACTIVITY, components.first { "repeat" in it.actions }.type)
    assertEquals(listOf("base"), reads)
    reads.clear()
    val index = components.actionsByComponent()
    assertEquals(listOf("base", "z", "a"), reads)
    assertEquals(listOf("base", "repeat", "z"), index.getValue(ACTIVITY to "shared").toList())
    assertEquals(listOf("a", "repeat"), index.getValue(RECEIVER to "shared").toList())
  }

  @Test fun cancellationBeforeSplitStopsFurtherReads() {
    val reads = mutableListOf<String>()
    assertThrows(CancellationException::class.java) {
      IntentFilterUtils.readComponents(
        listOf("base", "split"),
        checkCancellation = { if (reads.isNotEmpty()) throw CancellationException() }
      ) {
        reads.add(it)
        emptyList()
      }.actionsByComponent()
    }
    assertEquals(listOf("base"), reads)
  }

  @Test fun unavailablePackageParserOnlyDropsTheAffectedSplit() {
    var missing = 0
    val components = IntentFilterUtils.readComponents(
      listOf("base", "broken", "split"),
      onIncomplete = { missing++ },
      readFallback = { throw NoSuchMethodError("PackageParser") }
    ) { path ->
      if (path == "broken") error("Malformed manifest")
      listOf(ParsedComponent(RECEIVER, path, emptyList()))
    }

    assertEquals(listOf("base", "split"), components.map { it.className }.toList())
    assertEquals(1, missing)
  }

  @Test fun cancellationAndUnrelatedErrorsEscapeTheArchiveBoundary() {
    for (failure in listOf(CancellationException(), AssertionError())) {
      val thrown = assertThrows(failure.javaClass) {
        IntentFilterUtils.readComponents(listOf("base")) { throw failure }.toList()
      }
      assertSame(failure, thrown)
    }
  }
}
