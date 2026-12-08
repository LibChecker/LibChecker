package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageInfo
import android.content.pm.Signature
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.apk.ApkSignatureSchemeDetector
import com.absinthe.libchecker.utils.extensions.md5
import com.absinthe.libchecker.utils.extensions.sha1
import com.absinthe.libchecker.utils.extensions.sha256
import com.absinthe.libchecker.utils.extensions.toHexString
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.DSAPublicKey
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal fun buildSignatures(packageInfo: PackageInfo, issues: ExportIssues): SignaturesExport {
  val schemes = packageInfo.readSignatureSchemes(issues)
  val signatures = packageInfo.readSignatures()
  val certificates = signatures
    .distinctBy { it.toByteArray().sha256() }
    .mapNotNull { signature ->
      issues.read("certificate") { signature.toCertificateExport(schemes) }
    }

  return SignaturesExport(schemes, certificates)
}

private fun PackageInfo.readSignatureSchemes(issues: ExportIssues): List<String> {
  val apk = File(applicationInfo?.sourceDir ?: return emptyList())
  return issues.read("signature schemes") { ApkSignatureSchemeDetector.detect(apk) }.orEmpty()
}

@Suppress("DEPRECATION")
private fun PackageInfo.readSignatures(): List<Signature> {
  return if (OsUtils.atLeastP() && signingInfo != null) {
    if (signingInfo!!.hasMultipleSigners()) {
      signingInfo!!.apkContentsSigners
    } else {
      signingInfo!!.signingCertificateHistory
    }
  } else {
    signatures
  }.orEmpty().toList()
}

private fun Signature.toCertificateExport(schemes: List<String>): CertificateExport {
  val bytes = toByteArray()
  val certificate = CertificateFactory.getInstance("X.509")
    .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
  val publicKey = certificate.publicKey
  return CertificateExport(
    schemes = schemes,
    sourceEntries = emptyList(),
    derLength = bytes.size.toLong(),
    version = certificate.version,
    serialNumber = IntegerValueExport(
      decimal = certificate.serialNumber.toString(10),
      hex = "0x${certificate.serialNumber.toPositiveByteArray().toHexString("").lowercase(Locale.US)}"
    ),
    issuer = certificate.issuerX500Principal.name,
    subject = certificate.subjectX500Principal.name,
    validity = ValidityExport(
      notBefore = certificate.notBefore.toIsoString(),
      notAfter = certificate.notAfter.toIsoString()
    ),
    publicKey = PublicKeyExport(
      format = publicKey.format,
      algorithm = publicKey.algorithm,
      algorithmOid = null,
      exponent = (publicKey as? RSAPublicKey)?.publicExponent?.toIntegerValue(),
      modulusSizeBits = (publicKey as? RSAPublicKey)?.modulus?.bitLength(),
      modulusHex = (publicKey as? RSAPublicKey)?.modulus?.toPositiveByteArray()?.toHexString(":"),
      y = (publicKey as? DSAPublicKey)?.y?.toString(),
      type = publicKey.takeUnless { it is RSAPublicKey || it is DSAPublicKey }?.javaClass?.simpleName
    ),
    signatureAlgorithm = SignatureAlgorithmExport(
      name = certificate.sigAlgName,
      oid = certificate.sigAlgOID
    ),
    fingerprints = FingerprintsExport(
      md5 = bytes.md5(":"),
      sha1 = bytes.sha1(":"),
      sha256 = bytes.sha256(":")
    ),
    charString = bytes.toHexString("").lowercase(Locale.US)
  )
}

private fun BigInteger.toIntegerValue(): IntegerValueExport {
  return IntegerValueExport(
    decimal = toString(10),
    hex = "0x${toPositiveByteArray().toHexString("").lowercase(Locale.US)}"
  )
}

private fun BigInteger.toPositiveByteArray(): ByteArray {
  val bytes = toByteArray()
  return if (bytes.size > 1 && bytes[0] == 0.toByte()) {
    bytes.copyOfRange(1, bytes.size)
  } else {
    bytes
  }
}

private val isoDateFormat = object : ThreadLocal<SimpleDateFormat>() {
  override fun initialValue(): SimpleDateFormat {
    return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
    }
  }
}
internal fun Date.toIsoString(): String {
  return isoDateFormat.get()!!.format(this)
}
