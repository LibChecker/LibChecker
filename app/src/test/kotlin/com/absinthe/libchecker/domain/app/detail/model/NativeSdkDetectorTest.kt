package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.app.detail.content.NativeSdkScan
import com.absinthe.libchecker.domain.app.detail.presentation.content.SdkGroupingSource
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class NativeSdkDetectorTest {
  private val root = "libaurora_core.so"
  private val codec = "libaurora_codec.so"
  private val child = "libaurora_filters.so"
  private val foreign = "libother.so"
  private val common = "libshared.so"
  private val jni = "jni:org_example_aurora"

  private fun detect(
    dependencies: Map<String, Set<String>>,
    signatures: Map<String, Set<String>> = emptyMap(),
    excluded: Set<String> = emptySet(),
    known: Map<String, String> = mapOf(root to "Aurora", codec to "Aurora", foreign to "Other")
  ): List<LibStringItemChip> {
    val rows = dependencies.keys.map { name ->
      LibStringItemChip(LibStringItem(name), known[name]?.let { RuleInfo(name, NATIVE, it, AndroidRuleIcon(1, false)) })
    }
    return NativeSdkDetector(rows, emptyMap(), dependencies).detect(rows, excluded, { selected -> signatures.filterKeys { it in selected } })
  }

  @Test
  fun unrelatedSingleAnchorCanVetoRepeatedJni() {
    val graph = listOf(root, codec, foreign, common).associateWith { emptySet<String>() }
    val keys = graph.mapValues { setOf("jni:org_example_shared") }
    assertNull(detect(graph, keys).last().suggestion)
    assertNull(detect(graph, keys - foreign).last().suggestion)
    // A disputed JNI path must not re-enter through the product/namespace fallback.
    val named = listOf(root, codec, foreign, child).associateWith { emptySet<String>() }
    assertNull(detect(named, named.mapValues { setOf(jni) }).last().suggestion)
    assertEquals(SdkEvidence.ELF_MULTIPLE, detect(graph, keys + (foreign to emptySet())).last().suggestion?.evidence)
  }

  @Test
  fun missingMarkedDependencyStillVetoesWrapper() {
    val wrapper = "libwaveV2JNI.so"
    val core = "libwave.so"
    val rows = listOf(
      LibStringItemChip(LibStringItem(core), RuleInfo(core, NATIVE, "Wave", AndroidRuleIcon(1, false))),
      LibStringItemChip(LibStringItem(foreign), RuleInfo(foreign, NATIVE, "Other", AndroidRuleIcon(2, false))),
      LibStringItemChip(LibStringItem(wrapper), null)
    )
    val partial = mapOf(core to emptySet(), wrapper to setOf(core, foreign))
    val result = NativeSdkDetector(rows, emptyMap(), partial).detect(rows, emptySet(), { emptyMap() })
    assertNull(result.last().suggestion)
  }

  @Test
  fun singletonUsesBothCatalogLanguages() = runBlocking {
    for ((primary, alternate) in listOf("极光" to "Aurora", "Aurora" to "极光")) {
      val core = "libaurora.so"
      val rows = listOf(
        LibStringItemChip(LibStringItem(core), RuleInfo(core, NATIVE, primary, AndroidRuleIcon(1, false))),
        LibStringItemChip(LibStringItem(child), null)
      )
      var available = false
      val catalog = object : RuleCatalog by EmptyRuleCatalog {
        override suspend fun alternateLabels(rules: Set<RuleInfo>) = if (available) rules.associateWith { alternate } else emptyMap()
      }
      val source = SdkGroupingSource(
        catalog,
        mapOf(NATIVE to rows),
        nativeScan = scan@{ resolveLabels ->
          val labels = resolveLabels() ?: return@scan null
          val graph = rows.associate { it.item.name to emptySet<String>() }
          val detected = NativeSdkDetector(rows, labels, graph).detect(rows, emptySet(), { names ->
            names.associateWith { if (it == core) setOf("api:aurora") else emptySet() }
          })
          NativeSdkScan.Result(detected, emptyList())
        }
      )
      assertNull(source.resolve(NATIVE, rows))
      available = true
      val result = requireNotNull(source.resolve(NATIVE, rows))
      assertEquals(primary, result.rows.getValue(NATIVE).last().suggestion?.anchor?.label)
    }
  }

  @Test
  fun directDependencyOrNameAloneIsNotOwnership() {
    val graph = mapOf(root to setOf(common), codec to setOf(common), child to setOf(root), common to emptySet())
    assertTrue(detect(graph).all { it.suggestion == null })
    val grouped = detect(graph, mapOf(child to setOf(jni))).groupBySdk()
    assertEquals(SdkEvidence.ELF_JNI, grouped[2].suggestion?.evidence)
    assertNull(grouped[2].rule)
    assertEquals(3, grouped[2].group?.count)
    assertEquals("Aurora", grouped[2].group?.label)
    assertNull(grouped.last().group)
  }

  @Test
  fun multipleConsumersRequireVerifiedProductPrefixAndNoConflict() {
    val graph = mapOf(root to setOf(child), codec to setOf(child), child to setOf(common), common to emptySet())
    val result = detect(graph)
    assertEquals(SdkEvidence.ELF_CONSUMERS, result[2].suggestion?.evidence)
    assertNull(result.last().suggestion)
    assertTrue(detect(graph + (foreign to setOf(child))).all { it.suggestion == null })
    assertTrue(detect(graph, excluded = setOf(child)).all { it.suggestion == null })
  }

  @Test
  fun sharedRuntimeIsDetectedFromConsumersRegardlessOfItsName() {
    val graph = mapOf(root to setOf(child, common), codec to setOf(child, common), child to setOf(common), common to emptySet(), foreign to setOf(common))
    val known = mapOf(root to "Aurora", codec to "Aurora", foreign to "Other", common to "Something")
    val groups = detect(graph, known = known)
    assertEquals(SdkEvidence.ELF_CONSUMERS, groups[2].suggestion?.evidence)
    assertNull(detect(graph)[3].suggestion)
    assertNull(detect(graph + (child to setOf(foreign, common)), known = known)[2].suggestion)
  }

  @Test
  fun exportedSymbolsNeedIndependentCorroboration() {
    val graph = mapOf(root to emptySet<String>(), child to emptySet<String>())
    for (symbol in listOf("cpp:Aurora", "api:aurora", jni)) {
      val keys = mapOf(root to setOf(symbol), child to setOf(symbol))
      assertEquals(SdkEvidence.ELF_FAMILY, detect(graph, keys).last().suggestion?.evidence)
    }
    val connected = mapOf(root to setOf(common), common to emptySet())
    val shared = mapOf(root to setOf(jni), common to setOf(jni))
    assertEquals(SdkEvidence.ELF_LINK, detect(connected, shared).last().suggestion?.evidence)
    assertNull(detect(connected + (child to setOf(common)), shared)[1].suggestion)
  }

  @Test
  fun twoIndependentAnchorsCanIdentifyDifferentlyNamedPluginButCannotPropagate() {
    val graph = mapOf(root to emptySet(), codec to emptySet(), common to setOf("libnext.so"), "libnext.so" to emptySet())
    val keys = mapOf(root to setOf(jni), codec to setOf(jni), common to setOf(jni, "jni:org_other_plugin"), "libnext.so" to setOf("jni:org_other_plugin"))
    val result = detect(graph, keys)
    assertEquals(SdkEvidence.ELF_MULTIPLE, result[2].suggestion?.evidence)
    assertNull(result.last().suggestion)
  }

  @Test
  fun sharedDependencyMustIdentifyTheProductAndCannotCrossOwners() {
    val base = "libauroraBase.so"
    fun graph(dep: String) = mapOf(root to setOf(dep), codec to setOf(dep), child to setOf(dep), dep to emptySet())
    assertEquals(SdkEvidence.ELF_PEERS, detect(graph(base))[2].suggestion?.evidence)
    assertNull(detect(graph(common))[2].suggestion)
    assertNull(detect(graph(base) + (foreign to setOf(base)))[2].suggestion)
    assertNull(detect(graph(base) + (child to setOf(base, foreign)) + (foreign to emptySet<String>()))[2].suggestion)
  }

  @Test
  fun matchingGenericSymbolsWithUnrelatedOwnerCannotOverrideProvenance() {
    val graph = mapOf(root to setOf(child), child to emptySet())
    val signatures = mapOf(root to setOf("cpp:Module"), child to setOf("cpp:Module"))
    assertNull(detect(graph, signatures).last().suggestion)
    val different = mapOf(root to "Other")
    val similar = signatures.mapValues { setOf("api:aurora") }
    assertNull(detect(graph, similar, known = different).last().suggestion)
    val wrapped = signatures.mapValues { setOf("jni:org_vendor_graphics_core") }
    assertNull(detect(graph, wrapped).last().suggestion)
  }

  @Test
  fun nestedJniPackagesNeedAProductSegmentAndUniqueOwner() {
    val a = "libcapture_jni.so"
    val b = "libsurface_jni.so"
    val graph = listOf(a, b, foreign).associateWith { emptySet<String>() }
    val keys = mapOf(a to setOf("jni:org_examples_optics"), b to setOf("jni:org_examples_optics_impl"))
    val known = mapOf(a to "Suite Optics", foreign to "Another")
    assertEquals("Suite Optics", detect(graph, keys, known = known)[1].suggestion?.anchor?.label)
    assertNull(detect(graph, keys + (b to setOf("jni:org_examples_opticsplus")), known = known)[1].suggestion)
    assertNull(detect(graph, keys, known = mapOf(a to "Suite Other"))[1].suggestion)
    assertNull(detect(graph, keys + (foreign to keys.getValue(a)), known = known + (foreign to "Another Optics"))[1].suggestion)
  }

  @Test
  fun wrapperAndCoreNeedDirectLinkAndUnambiguousNames() {
    val core = "libwave.so"
    val wrapper = "libwaveV2JNI.so"
    val known = mapOf(core to "Audio tools")
    val graph = mapOf(core to emptySet(), wrapper to setOf(core))
    assertEquals("Audio tools", detect(graph, known = known)[1].suggestion?.anchor?.label)
    assertNull(detect(graph + (wrapper to emptySet<String>()), known = known)[1].suggestion)
    assertNull(detect(graph + ("libwaveLongJNI.so" to setOf(core)), known = known).last().suggestion)
  }

  @Test
  fun namedExtensionCanShareItsProductWithTheCoreButNotJustTheStem() {
    val graph = listOf("libaurora.so", child).associateWith { emptySet<String>() }
    val known = mapOf("libaurora.so" to "Aurora")
    assertNull(detect(graph, known = known)[1].suggestion)
    assertEquals("Aurora", detect(graph, mapOf("libaurora.so" to setOf("api:aurora")), known = known)[1].suggestion?.anchor?.label)
    assertNull(detect(graph, mapOf("libaurora.so" to setOf("api:common")), known = known)[1].suggestion)
  }

  @Test
  fun vendorSegmentAndLongUnrelatedFilenamesDoNotIdentifyAnSdk() {
    val a = "libvendor-jni.so"
    val b = "libunrelated_jni.so"
    val graph = listOf(a, b).associateWith { emptySet<String>() }
    val keys = graph.mapValues { setOf("jni:com_vendor_platform_feature_impl") }
    assertNull(detect(graph, keys, known = mapOf(a to "Vendor Toolkit"))[1].suggestion)
  }

  @Test
  fun shortProductAndPrefixedAdapterNeedMatchingExportsOnBothSides() {
    fun checkFamily(token: String, candidate: String, export: String, signal: String) {
      val a = "lib${token}_core.so"
      val b = "lib${token}_renderer.so"
      val known = mapOf(a to token.uppercase(), b to token.uppercase())
      val graph = listOf(a, b, candidate).associateWith { emptySet<String>() }
      val keys = mapOf(a to setOf(export), candidate to setOf(signal))
      assertNull(detect(graph, keys - candidate, known = known).last().suggestion)
      assertNull(detect(graph, keys - a, known = known).last().suggestion)
      assertEquals(SdkEvidence.ELF_PRODUCT, detect(graph, keys, known = known).last().suggestion?.evidence)
    }
    checkFamily("xyz", "libxyz_codec.so", "cpp:xyz_core", "cpp:xyz_codec")
    checkFamily("starburst", "libadapterstarburst.so", "api:starburst", "api:starburst")
  }

  @Test
  fun packageStyleFilenameAndJniRootMustAgreeOnBothSegments() {
    val a = "liboptics-core.so"
    val b = "libexample.optics.path.so"
    val graph = listOf(a, b).associateWith { emptySet<String>() }
    val keys = mapOf(a to setOf("jni:example_optics_surface"))
    for ((marked, other) in listOf(a to b, b to a)) {
      val rows = detect(graph, keys, known = mapOf(marked to "Suite Optics"))
      assertEquals("Suite Optics", rows.single { it.item.name == other }.suggestion?.anchor?.label)
      val unrelated = detect(graph, mapOf(a to setOf("jni:foreign_optics_surface")), known = mapOf(marked to "Suite Optics"))
      assertTrue(unrelated.all { it.suggestion == null })
    }
  }

  @Test
  fun deeplyScopedJniNeedsMatchingFullStemAndAUniqueOwner() {
    val a = "libprocessing_jni.so"
    val b = "libprocessing_jni_client.so"
    val graph = listOf(a, b).associateWith { emptySet<String>() }
    val known = mapOf(a to "Illustration")
    val keys = graph.mapValues { setOf("jni:org_example_demo_feature_internal") }
    assertEquals("Illustration", detect(graph, keys, known = known)[1].suggestion?.anchor?.label)
    val shallow = graph.mapValues { setOf("jni:org_example_demo") }
    assertNull(detect(graph, shallow, known = known)[1].suggestion)
  }

  @Test
  fun irrelevantAnchorAvoidsReadingUnrelatedJniSymbols() {
    val name = "libviewer_jni.so"
    val candidate = "libvoice_jni.so"
    val rows = listOf(
      LibStringItemChip(LibStringItem(name), RuleInfo(name, NATIVE, "Demo Viewer", AndroidRuleIcon(1, false))),
      LibStringItemChip(LibStringItem(candidate), null)
    )
    val graph = rows.associate { it.item.name to emptySet<String>() }
    val visited = mutableListOf<String>()
    val result = NativeSdkDetector(rows, emptyMap(), graph).detect(rows, emptySet(), { requested ->
      visited.addAll(requested)
      requested.associateWith { setOf("jni:org_vendor_platform") }
    })
    assertEquals(listOf(name), visited)
    assertEquals(rows, result)
  }

  @Test
  fun changedExtractedFileInvalidatesCachedInferenceEvenAtSameSize() = runBlocking {
    val file = File.createTempFile("sdk-revision", ".so")
    try {
      file.writeText("old")
      val rows = detect(mapOf(root to setOf(child), codec to setOf(child), child to emptySet()))
      val input = rows.map { it.copy(suggestion = null) }
      var reads = 0
      val source = SdkGroupingSource(EmptyRuleCatalog, mapOf(NATIVE to input)) { labels ->
        reads++
        val revision = ArtifactRevision.capture(1L, listOf(file))
        SdkGroupingSource.Result(mapOf(NATIVE to if (file.readText() == "old") rows else input), labels, listOf(revision))
      }
      val first = requireNotNull(source.resolve(NATIVE, input))
      assertTrue(first.rows.getValue(NATIVE).last().suggestion != null)
      assertEquals(3, first.nativeGroups.first().group?.count)
      assertTrue(first.nativeGroups === requireNotNull(source.resolve(NATIVE, input)).nativeGroups)
      val modified = file.lastModified()
      file.writeText("new")
      check(file.setLastModified(modified + 10000))
      val refreshed = requireNotNull(source.resolve(NATIVE, input))
      assertNull(refreshed.rows.getValue(NATIVE).last().suggestion)
      assertEquals(2, refreshed.nativeGroups.first().group?.count)
      assertEquals(2, reads)
    } finally {
      file.delete()
    }
  }

  @Test
  fun failedElfReadKeepsConfirmedGroupsAndRetries() = runBlocking {
    val rows = detect(mapOf(root to emptySet(), codec to emptySet(), child to emptySet()))
    val input = mapOf(NATIVE to rows)
    var attempts = 0
    val source = SdkGroupingSource(EmptyRuleCatalog, input) { if (++attempts == 1) null else SdkGroupingSource.Result(input, it) }
    val first = requireNotNull(source.resolve(NATIVE, rows))
    assertTrue(!first.complete)
    assertEquals(2, first.rows.getValue(NATIVE).groupBySdk().first().group?.count)
    repeat(2) { assertTrue(requireNotNull(source.resolve(NATIVE, rows)).complete) }
    assertEquals(2, attempts)
  }
}
