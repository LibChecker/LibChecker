package com.absinthe.libchecker.domain.rules

object NativeRuleValidation {
  private val NATIVE_SET_QIHOO = setOf("libjiagu.so", "libjiagu_a64.so", "libjiagu_x86.so", "libjiagu_x64.so")
  private val NATIVE_SET_SECNEO = setOf("libDexHelper.so", "libDexHelper-x86.so", "libdexjni.so")
  private val NATIVE_SET_FLUTTER = setOf("libapp.so")
  private val NATIVE_SET_UNITY = setOf("libmain.so")
  private val NATIVE_ALL = NATIVE_SET_QIHOO + NATIVE_SET_SECNEO + NATIVE_SET_FLUTTER + NATIVE_SET_UNITY
  private val CLASS_PATTERNS_QIHOO = setOf(
    "Lcom/qihoo/util/*",
    "Lcom/tianyu/util/*"
  )
  private val CLASS_PATTERNS_SECNEO = setOf("Lcom/secneo/apkwrapper/*")
  private val CLASS_PATTERNS_FLUTTER = setOf("Lio/flutter/FlutterInjector;")

  fun requiresNativeLibValidation(nativeLib: String): Boolean {
    return nativeLib in NATIVE_ALL
  }

  private fun hasCompanionNativeLibValidation(
    nativeLib: String,
    otherNativeLibNames: Collection<String>?
  ): Boolean {
    return when {
      nativeLib in NATIVE_SET_FLUTTER -> otherNativeLibNames?.contains("libflutter.so") == true
      nativeLib in NATIVE_SET_UNITY -> otherNativeLibNames?.contains("libunity.so") == true
      else -> false
    }
  }

  fun validateNativeLibraries(
    nativeLibs: Collection<String>,
    otherNativeLibNames: Collection<String>? = null,
    findClasses: (Set<String>) -> Set<String>
  ): Map<String, Boolean> {
    val patterns = buildSet {
      nativeLibs.forEach { nativeLib ->
        if (!hasCompanionNativeLibValidation(nativeLib, otherNativeLibNames)) {
          when {
            nativeLib in NATIVE_SET_QIHOO -> addAll(CLASS_PATTERNS_QIHOO)
            nativeLib in NATIVE_SET_SECNEO -> addAll(CLASS_PATTERNS_SECNEO)
            nativeLib in NATIVE_SET_FLUTTER -> addAll(CLASS_PATTERNS_FLUTTER)
          }
        }
      }
    }
    val foundClasses = if (patterns.isEmpty()) emptySet() else findClasses(patterns)

    return nativeLibs.associateWith { nativeLib ->
      when {
        hasCompanionNativeLibValidation(nativeLib, otherNativeLibNames) -> true
        nativeLib in NATIVE_SET_QIHOO -> foundClasses.any(CLASS_PATTERNS_QIHOO::contains)
        nativeLib in NATIVE_SET_SECNEO -> foundClasses.any(CLASS_PATTERNS_SECNEO::contains)
        nativeLib in NATIVE_SET_FLUTTER -> foundClasses.any(CLASS_PATTERNS_FLUTTER::contains)
        nativeLib in NATIVE_SET_UNITY -> false
        else -> true
      }
    }
  }
}
