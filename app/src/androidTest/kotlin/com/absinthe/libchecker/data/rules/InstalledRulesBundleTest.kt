package com.absinthe.libchecker.data.rules

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.data.rules.RuleBundleStore.Companion.sha256
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.RuleBundleArtifact
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleBundleMetadata
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.rulesbundle.RuleReader
import java.io.File
import java.lang.reflect.Proxy
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import retrofit2.HttpException
import retrofit2.Response

@RunWith(AndroidJUnit4::class)
class InstalledRulesBundleTest {
  @get:Rule
  val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

  @Test
  fun updatedBundleChangesLookupAndRejectedReplacementKeepsItReadable() {
    val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
    val metadataAdapter = JsonUtil.moshi.adapter(RuleBundleMetadata::class.java)
    val original = assets.open("lcrules/v5/metadata.json").bufferedReader().use {
      requireNotNull(metadataAdapter.fromJson(it.readText()))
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
        zip.write(metadataAdapter.toJson(metadata).toByteArray())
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
    val updated = install(original.copy(dataVersion = original.dataVersion + 1, contentSha256 = database.sha256()))
    assertEquals(listOf("Updated Flutter", "Flutter"), labels())
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    var source = Constants.REPO_GITHUB
    val settings = object : RuleSettingsRepository by GlobalRuleSettingsRepository() {
      override val remoteRepository: String get() = source
    }
    val request = Proxy.newProxyInstance(
      CloudRuleBundleRequest::class.java.classLoader,
      arrayOf(CloudRuleBundleRequest::class.java)
    ) { _, method, args ->
      check(method.name == "requestV5Manifest")
      assertEquals(ApiManager.rulesV5Root(source) + "manifest.json", args!![0])
      source = Constants.REPO_GITLAB
      updated
    } as CloudRuleBundleRequest
    val plan = runBlocking { requireNotNull(AndroidCloudRulesRepository(context, request, settings).getVersionInfo()) }
    assertEquals(ApiManager.rulesV5Root(Constants.REPO_GITHUB) + updated.androidArtifact().path, plan.url)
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

  @Test fun missingManifestDoesNotFallBackOrChangeInstalledVersion() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val version = RulesRepository.getLocalVersion(context)
    val request = Proxy.newProxyInstance(
      CloudRuleBundleRequest::class.java.classLoader,
      arrayOf(CloudRuleBundleRequest::class.java)
    ) { _, method, _ ->
      check(method.name == "requestV5Manifest")
      throw HttpException(Response.error<Any>(404, "missing".toResponseBody()))
    } as CloudRuleBundleRequest
    val repository = AndroidCloudRulesRepository(context, request)
    val failure = runCatching { repository.getVersionInfo() }.exceptionOrNull()
    assertEquals(404, (failure as HttpException).code())
    assertEquals(version, RulesRepository.getLocalVersion(context))
  }

  @Test fun bundledDatabaseUsesDrawableAndCloudDetails() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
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
