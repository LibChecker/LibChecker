package com.absinthe.libchecker.domain.statistics.reference.usecase

import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/** Only the reference activity owns these proofs. An intent's package list is never a proof. */
internal class NativeReferenceEvidence {
  private class Proof(val name: String, val installation: WeakReference<Any>, val revision: ArtifactRevision, val present: Boolean)
  private val proofs = ConcurrentHashMap<String, Proof>()

  fun read(info: PackageInfo, name: String, rules: RuleCatalog, installation: Any, cancel: () -> Unit): Boolean? {
    cancel()
    val source = AnalysisSource.Installed(info)
    val directory = info.applicationInfo?.nativeLibraryDir?.let(::File)
    // Extracted directories can change independently of the APK. Do not cache
    // their answers, recovered split sets or catalog-dependent validations.
    val revision = if (source.trustedInstallation() && directory?.exists() != true && !rules.requiresNativeLibValidation(name)) {
      source.resolveApks(cancel).revision
    } else {
      null
    }
    val key = info.packageName
    if (revision?.isReadable == true) {
      proofs[key]?.takeIf { it.name == name && it.installation.get() === installation && it.revision == revision }?.let { return it.present }
    }
    proofs.remove(key)
    var complete = revision?.isReadable != false
    val present = rules.nativeReferences(info, cancel, name) { complete = false }.isNotEmpty()
    if (revision != null && (!revision.isCurrent(requireReadable = false) || directory?.exists() == true)) return null
    if (!complete) return true.takeIf { present }
    if (revision != null) proofs[key] = Proof(name, WeakReference(installation), revision, present)
    return present
  }
}
