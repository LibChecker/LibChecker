package com.absinthe.libchecker.data.rules

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.sqlite.SQLiteDatabase
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.api.request.NetworkFailure
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.data.rules.RuleBundleStore.Companion.sha256
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.ReferenceRuleQuery
import com.absinthe.libchecker.domain.rules.RuleBundleArtifact
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleBundleMetadata
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.iconRes
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.rulesbundle.LCRules
import com.absinthe.rulesbundle.Rule as BundleRule
import com.absinthe.rulesbundle.RuleReader
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.parcelize.parcelableCreator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledRulesBundleTest {
  @get:Rule
  val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

  @Test fun referenceParcelsKeepTheBundleRuleLayoutForHitsAndMisses() {
    assertEquals(com.absinthe.rulesbundle.ACTION, ACTION_IN_RULES)
    val rule = BundleRule("sdk.Action", ACTION_IN_RULES, "SDK", 42, "https://example.org/docs", "sdk.*", true)
    for (legacy in listOf(rule, null)) {
      val old = Parcel.obtain()
      val current = Parcel.obtain()
      try {
        old.writeString("sdk.Action")
        old.writeParcelable(legacy, 0)
        old.writeInt(1)
        old.writeString("example.app")
        old.writeInt(ACTION)
        old.writeString("Label")
        old.setDataPosition(0)
        val restored = parcelableCreator<LibReference>().createFromParcel(old)
        val expected = legacy?.let { RuleInfo("sdk.Action", ACTION_IN_RULES, "SDK", AndroidRuleIcon(42, true), "https://example.org/docs", "sdk.*") }
        assertEquals(expected, restored.rule)
        assertEquals(setOf("example.app"), restored.referredList)
        assertEquals("Label", restored.resolvedLabel)
        restored.writeToParcel(current, 0)
        org.junit.Assert.assertArrayEquals(old.marshall(), current.marshall())
      } finally {
        old.recycle()
        current.recycle()
      }
    }
  }

  @Test fun batchAndSingleLookupsPreserveActiveCatalogResults() = runBlocking {
    val queries = listOf(
      ReferenceRuleQuery("libflutter.so", NATIVE),
      ReferenceRuleQuery("com.tencent.android.tpush.service.XGVipPushService", SERVICE),
      ReferenceRuleQuery("android.intent.action.VIEW", ACTION),
      ReferenceRuleQuery("libflutter.so", METADATA),
      ReferenceRuleQuery("android.permission.INTERNET", PERMISSION),
      ReferenceRuleQuery("absent.example", NATIVE)
    )
    val results = RulesRepository.getReferenceRules(queries)
    assertEquals(queries.size, results.size)
    for ((query, result) in queries.zip(results)) {
      assertTrue(result.complete)
      assertEquals(RulesRepository.getReferenceRule(query.name, query.type), result.rule)
    }
    assertNotNull(results.first().rule)
    assertTrue(results.takeLast(3).all { it.rule == null })
  }

  @Test
  fun updatedBundleChangesLookupAndRejectedReplacementKeepsItReadable() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val assets = context.assets
    val original = assets.open("lcrules/v5/metadata.json").bufferedReader().use {
      JsonUtil.json.decodeFromString<RuleBundleMetadata>(it.readText())
    }
    val database = temporary.newFile("rules.db")
    assets.open("lcrules/v5/rules.db").use { input -> database.outputStream().use { input.copyTo(it) } }
    val store = RuleBundleStore(temporary.newFolder("store"))
    val archive = temporary.newFile("bundle.zip")
    fun install(metadata: RuleBundleMetadata): RuleBundleManifest {
      ZipOutputStream(archive.outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("rules.db"))
        database.inputStream().use { it.copyTo(zip) }
        zip.putNextEntry(ZipEntry("metadata.json"))
        zip.write(JsonUtil.json.encodeToString(metadata).toByteArray())
      }
      val artifact = RuleBundleArtifact("releases/${metadata.dataVersion}/android-v5.zip", archive.sha256(), archive.length(), 5, 5)
      val manifest = RuleBundleManifest(
        metadata.schemaVersion,
        metadata.dataVersion,
        metadata.sourceRevision,
        metadata.compilerRevision,
        metadata.contentSha256,
        metadata.ruleCount,
        metadata.minimumReader,
        mapOf("android" to artifact)
      )
      store.install(manifest, archive)
      return manifest
    }
    val apk = temporary.newFile("fixture.apk")
    ZipOutputStream(apk.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("lib/arm64-v8a/libflutter.so"))
      zip.write("fixture".toByteArray())
    }
    val info = PackageInfo().apply {
      packageName = "example.flutter"
      applicationInfo = ApplicationInfo().apply {
        packageName = "example.flutter"
        sourceDir = apk.path
      }
    }
    fun labels(): List<String?> {
      val library = NativeLibraryAnalyzer.getSourceLibs(info, parseElf = false).values.single().single()
      return store.candidates().map { candidate ->
        RuleReader.open(candidate.database).use { it.getRule(library.name, NATIVE, true)?.label }
      }
    }
    val baseline = install(original)
    assertEquals(listOf("Flutter"), labels())
    SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use {
      it.execSQL("UPDATE rules_table SET label = 'Updated Flutter', labelEn = NULL WHERE name = 'libflutter.so'")
    }
    val nextVersion = maxOf(original.dataVersion, RulesRepository.getLocalVersion(context)) + 1
    val updated = install(original.copy(dataVersion = nextVersion, contentSha256 = database.sha256()))
    assertEquals(listOf("Updated Flutter", "Flutter"), labels())
    var source = Constants.REPO_GITHUB
    val settings = object : RuleSettingsRepository by GlobalRuleSettingsRepository() {
      override val remoteRepository: String get() = source
    }
    val request = CloudRuleBundleRequest { url ->
      assertEquals("https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/rules-data/manifest.json", url)
      source = Constants.REPO_GITLAB
      updated
    }
    val plan = runBlocking { requireNotNull(AndroidCloudRulesRepository(context, request, settings).getVersionInfo()) }
    assertEquals("https://raw.githubusercontent.com/LibChecker/LibChecker-Rules/rules-data/" + updated.androidArtifact().path, plan.url)
    assertEquals(updated, plan.manifest)
    if (InstrumentationRegistry.getArguments().getString("activateFixtureRules") == "true") {
      check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
      check(RulesRepository.bundleStore(context).candidates().isEmpty())
      assertEquals(updated.dataVersion, RulesRepository.installBundle(context, updated, archive))
      assertEquals(updated.dataVersion, RulesRepository.installBundle(context, baseline, archive))
      assertEquals(updated.dataVersion, RulesRepository.activeVersion.value)
      assertEquals("Updated Flutter", runBlocking { RulesRepository.getRule("libflutter.so", NATIVE, true) }?.label)
      assertEquals(updated.dataVersion, RulesRepository.getLocalVersion(context))
    }
    archive.appendBytes(byteArrayOf(0))
    assertThrows(IllegalArgumentException::class.java) { store.install(updated, archive) }
    assertEquals(listOf("Updated Flutter", "Flutter"), labels())
  }

  @Test fun missingManifestTriesAllSourcesWithoutChangingInstalledVersion() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val version = RulesRepository.getLocalVersion(context)
    val attempts = mutableListOf<String>()
    val request = CloudRuleBundleRequest { url ->
      attempts.add(url)
      throw NetworkFailure.Http(404)
    }
    val repository = AndroidCloudRulesRepository(context, request)
    val failure = runCatching { repository.getVersionInfo() }.exceptionOrNull()
    assertEquals(404, (failure as NetworkFailure.Http).status)
    assertEquals(3, attempts.distinct().size)
    assertEquals("https://api.github.com/repos/LibChecker/LibChecker-Rules/contents/manifest.json?ref=rules-data", attempts.last())
    assertEquals(version, RulesRepository.getLocalVersion(context))
  }

  @Test fun bundledDatabaseUsesDrawableAndCloudDetails() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    if (InstrumentationRegistry.getArguments().getString("developmentPhone") != "true") {
      return@runBlocking checkBundledRules(context)
    }
    // A development install may already have newer rules. Resolve the packaged
    // database against an empty store without touching the phone's downloaded bundles.
    val emptyStore = temporary.newFolder()
    val isolated = object : ContextWrapper(context) {
      override fun getNoBackupFilesDir() = emptyStore
    }
    try {
      RulesRepository.reinitialize()
      LCRules.close()
      checkBundledRules(isolated)
    } finally {
      RulesRepository.reinitialize()
      LCRules.close()
      RulesRepository.init(context)
    }
  }

  private suspend fun checkBundledRules(context: Context) {
    RulesRepository.init(context)
    assertEquals(setOf("rules.db", "metadata.json"), context.assets.list("lcrules/v5")!!.toSet())
    assertTrue(context.assets.list("rules").isNullOrEmpty())
    val rule = requireNotNull(RulesRepository.getRule("libflutter.so", NATIVE, true))
    assertEquals("Flutter", rule.label)
    assertTrue(rule.descriptionUrl?.endsWith("native-libs/libflutter.so.json") == true)
    assertNotNull(context.getDrawable(rule.iconRes))
    val database = RulesRepository.getDatabaseFile(context)
    assertTrue(!database.canonicalPath.startsWith(File(context.noBackupFilesDir, "rules-v5").canonicalPath + "/"))
    val directory = database.parentFile!!
    assertTrue(!File(directory, "details").exists())
    assertTrue(!File(directory, "icons").exists())
    RuleReader.open(RulesRepository.getDatabaseFile(context)).use { reader ->
      assertEquals(5, reader.metadata.schemaVersion)
      assertEquals(RulesRepository.getLocalVersion(context).toLong(), reader.metadata.dataVersion)
      assertTrue(reader.metadata.ruleCount >= 2832)
    }
  }
}
