package com.absinthe.libchecker.data.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstallationIdentityTest {
  @get:Rule
  val temp = TemporaryFolder()

  @Test
  fun frozenSplitAndExtractedLibraryChangesRotateOnlyTheAffectedToken() {
    val base = temp.newFile("base.apk")
    val native = temp.newFolder("lib")
    fun info(name: String) = PackageInfo().apply {
      packageName = name
      applicationInfo = ApplicationInfo().apply {
        enabled = name != "frozen"
        flags = ApplicationInfo.FLAG_INSTALLED
        sourceDir = base.path
        if (name == "frozen") nativeLibraryDir = native.path
      }
    }
    val source = LocalAppDataSource(readPackage = { name, _ -> info(name) }) { listOf(info("frozen"), info("other")) }
    fun token(name: String) = source.installationIdentity(source.getApplicationMap().getValue(name))
    val original = token("frozen")
    val other = token("other")
    source.getApplicationList(true)
    assertSame(original, token("frozen"))
    val split = temp.newFile("split_feature.apk")
    source.getApplicationList(true)
    val added = token("frozen")
    assertNotSame(original, added)
    split.writeText("new contents")
    source.refreshPackageStates(setOf("frozen"))
    val replaced = token("frozen")
    assertNotSame(added, replaced)
    val so = native.resolve("libtest.so")
    so.writeText("sample")
    source.getApplicationList(true)
    val extracted = token("frozen")
    assertNotSame(replaced, extracted)
    native.resolve("other.txt").writeText("unrelated")
    source.getApplicationList(true)
    assertSame(extracted, token("frozen"))
    check(so.delete())
    source.getApplicationList(true)
    val removed = token("frozen")
    assertNotSame(extracted, removed)
    check(split.delete())
    source.getApplicationList(true)
    assertNotSame(removed, token("frozen"))
    assertSame(other, token("other"))
    val last = token("frozen")
    source.updateApplications(listOf(PackageChangeState.Replaced("frozen")))
    assertNotSame(last, token("frozen"))
  }
}
