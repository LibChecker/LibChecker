package com.absinthe.libchecker.domain.app.detail.presentation

import android.os.Bundle
import android.os.Debug
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.constant.Constants.ARMV8
import com.absinthe.libchecker.constant.Constants.ARMV8_STRING
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.sdkKey
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.presentation.content.SdkGroupingSource
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import java.io.File
import kotlin.system.measureNanoTime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class NativeSdkProbe {
  // Keep the original File probes here for interleaved comparison on the same paths and CPU.
  private data class FileStamp(
    val file: File,
    val size: Long = file.length(),
    val modified: Long = file.lastModified(),
    val readable: Boolean = file.isFile && file.canRead()
  )

  private fun report(line: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("probe", line) })
  }

  @Test fun measure() = runBlocking(Dispatchers.Default) {
    val args = InstrumentationRegistry.getArguments()
    assumeTrue("Pass -e samples with installed package names", args.containsKey("samples"))
    val repeats = args.getString("rounds", "5").toInt().coerceIn(1, 30)
    for (pkg in requireNotNull(args.getString("samples")).split(",")) {
      val koin = GlobalContext.get()
      val info = koin.get<InstalledAppRepository>().getPackageInfo(pkg) ?: error(pkg)
      val source = AnalysisSource.Installed(info)
      val resolver = koin.get<DetailContentResolver>()
      val loader = DetailContentLoader(resolver, koin.get())
      val filter = koin.get<DetailFilterController>()
      val state = DetailFilterState(MODE_SORT_BY_SDK, false)
      val tab = ARMV8_STRING
      val start = System.nanoTime()
      val libs = resolver.getNativeLibraries(source, null, ARMV8)
      if (!libs.complete) {
        report("INCOMPLETE $pkg libraries")
        continue
      }
      val originals = libs.itemsByAbi[tab].orEmpty()
      if (originals.isEmpty()) {
        report("EMPTY $pkg")
        continue
      }
      var complete = libs.complete
      val items = resolver.buildChipList(source, null, tab, originals, false) { complete = false }
      if (!complete || items.isEmpty()) {
        report("INCOMPLETE $pkg rules")
        continue
      }
      report("APP $pkg ${info.versionName} total=${items.size} marked=${items.count{it.rule != null}} complete=$complete loadMs=${(System.nanoTime() - start) / 1000000}")
      fun baseline() = SdkGroupingSource(resolver.ruleCatalog, mapOf(NATIVE to items))
      fun scan() = loader.nativeGrouping(source, tab, items, complete, libs.revision)
      suspend fun project(input: SdkGroupingSource): List<LibStringItemChip> {
        val result = requireNotNull(input.resolve(NATIVE, items))
        check(result.complete)
        return result.nativeGroups
      }
      val coldProcess = args.getString("coldProcess") == "true"
      if (!coldProcess) project(baseline())
      val base = mutableListOf<Long>()
      val cold = mutableListOf<Long>()
      val warm = mutableListOf<Long>()
      val originalCounts = items.groupingBy { it }.eachCount()
      var expected = emptyList<LibStringItemChip>()
      repeat(repeats) { index ->
        base.add(if (coldProcess) 0L else measureNanoTime { project(baseline()) } / 1000)
        val group = scan()
        val t = System.nanoTime()
        val projected = project(group)
        cold.add((System.nanoTime() - t) / 1000)
        val hits = projected.filter { it.suggestion != null }
        if (index == 0) {
          expected = projected
          hits.forEach { report("HIT ${it.item.name} -> ${it.group?.label} ${it.suggestion?.namespace} ${it.suggestion?.evidence}") }
        }
        check(expected == projected) { "Inconsistent cold grouping for $pkg" }
        check(hits.all { it.rule == null && it.group?.rule != null })
        check(originalCounts == projected.groupingBy { it.copy(group = null, suggestion = null) }.eachCount())
        val warmStart = System.nanoTime()
        val cached = project(group)
        warm.add((System.nanoTime() - warmStart) / 1000)
        check(cached == projected) { "Inconsistent cached grouping for $pkg" }
      }
      report("TIME $pkg us base=$base elf=$cold cached=$warm")
      if (args.getString("cacheProbe") == "true") {
        val group = scan()
        val result = requireNotNull(group.resolve(NATIVE, items))
        check(result.complete && result.nativeGroups == expected)
        val projected = result.nativeGroups
        val checks = mutableListOf<Long>()
        val reuse = mutableListOf<Long>()
        val dispatch = mutableListOf<Long>()
        val page = mutableListOf<Long>()
        val direct = mutableListOf<Long>()
        repeat(15) {
          checks.add(measureNanoTime { check(result.revisions.all { it.isCurrent() }) } / 1000)
          reuse.add(measureNanoTime { check(result.nativeGroups === projected) } / 1000)
          dispatch.add(measureNanoTime { withContext(Dispatchers.IO) { check(result.complete) } } / 1000)
          direct.add(measureNanoTime { check(project(group) === projected) } / 1000)
          withContext(Dispatchers.Main) {
            page.add(
              measureNanoTime {
                withContext(group.projectionDispatcher) { check(project(group) === projected) }
              } / 1000
            )
          }
        }
        report("CACHE $pkg files=${result.revisions.sumOf { it.sourcePaths.size }} checks=$checks reuse=$reuse dispatch=$dispatch direct=$direct page=$page")
      }
      if (args.getString("compareDispatch") == "true") {
        val group = scan()
        val result = requireNotNull(group.resolve(NATIVE, items))
        check(result.complete && result.nativeGroups == expected)
        if (result.revisions.isNotEmpty()) {
          val legacy = mutableListOf<Long>()
          val current = mutableListOf<Long>()
          withContext(Dispatchers.Main) {
            suspend fun timed(dispatcher: CoroutineDispatcher) = measureNanoTime {
              withContext(dispatcher) { check(project(group) === result.nativeGroups) }
            } / 1000
            repeat(20) { index ->
              if (index % 2 == 0) legacy.add(timed(Dispatchers.Default))
              current.add(timed(group.projectionDispatcher))
              if (index % 2 != 0) legacy.add(timed(Dispatchers.Default))
            }
          }
          report("ROUTE $pkg legacy=$legacy current=$current")
        }
      }
      if (args.getString("compareMetadata") == "true") {
        val revisions = requireNotNull(scan().resolve(NATIVE, items)).revisions
        val originalsBySource = revisions.map { revision -> revision.sourcePaths.map { FileStamp(File(it)) } }
        val legacy = mutableListOf<Long>()
        val current = mutableListOf<Long>()
        fun measureFiles() {
          legacy.add(measureNanoTime { check(originalsBySource.all { files -> files.all { it.readable && it == FileStamp(it.file) } }) } / 1000)
        }
        fun measureRevisions() {
          current.add(measureNanoTime { check(revisions.all { it.isCurrent() }) } / 1000)
        }
        repeat(20) { i ->
          if (i % 2 == 0) measureFiles()
          measureRevisions()
          if (i % 2 != 0) measureFiles()
        }
        report("PAIRED $pkg files=${originalsBySource.sumOf { it.size }} legacy=$legacy current=$current")
      }
      if (args.getString("memory") == "true") {
        val revisions = requireNotNull(scan().resolve(NATIVE, items)).revisions
        val validation = List(15) {
          measureNanoTime { check(revisions.all { it.isCurrent() }) } / 1000
        }
        report("VALIDATE $pkg files=${revisions.sumOf { it.sourcePaths.size }} us=$validation")
        for (kind in listOf("base", "elf")) {
          Runtime.getRuntime().gc()
          Thread.sleep(200)
          val before = Debug.getPss()
          val allocated = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
          val group = if (kind == "base") baseline() else scan()
          project(group)
          val bytes = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong() - allocated
          val after = Debug.getPss()
          Runtime.getRuntime().gc()
          Thread.sleep(200)
          report("MEM $pkg $kind PSSKiB before=$before after=$after gc=${Debug.getPss()} allocatedKiB=${bytes / 1024}")
          project(group)
        }
      }
      if (args.getString("holdout") == "true") {
        val anchors = items.filter { it.rule != null }
        val labels = resolver.ruleCatalog.alternateLabels(anchors.mapNotNull { it.rule }.toSet())
        check(anchors.all { it.rule in labels }) { "Missing control translation for $pkg" }
        var eligible = 0
        var recovered = 0
        var wrong = 0
        for (held in anchors) {
          val rule = requireNotNull(held.rule)
          if (anchors.any { it !== held && it.rule?.sdkKey(labels) == rule.sdkKey(labels) }) eligible++
          val masked = items.map { if (it === held) it.copy(rule = null) else it }
          val result = requireNotNull(loader.nativeGrouping(source, tab, masked, complete, libs.revision).resolve(NATIVE, masked))
          check(result.complete)
          val displayed = result.nativeGroups
          check(displayed == filter.filterAndSort(result.rows.getValue(NATIVE), NATIVE, state, result.otherLabels))
          val target = displayed.single { it.item === held.item }
          val suggestion = target.suggestion ?: continue
          val predicted = requireNotNull(target.group?.rule)
          check(predicted.sdkKey(labels) == requireNotNull(suggestion.anchor).sdkKey(labels))
          if (predicted.sdkKey(labels) == rule.sdkKey(labels)) recovered++ else wrong++
          report("MASK ${held.item.name} expected=${rule.label} predicted=${predicted.label} signal=${suggestion.namespace} ${suggestion.evidence}")
        }
        report("HOLDOUT $pkg tested=${anchors.size} eligible=$eligible correct=$recovered wrong=$wrong")
      }
    }
  }
}
