package com.absinthe.libchecker.domain.rules

import kotlin.test.Test
import kotlin.test.assertEquals

class NativeRuleValidationTest {

  @Test
  fun acceptsNativeLibsThatDoNotRequireValidationWithoutResolvingPackage() {
    val result = NativeRuleValidation.validateNativeLibraries(
      nativeLibs = listOf("libexample.so", "libanother.so"),
      findClasses = { error("Source should not be resolved") }
    )

    assertEquals(
      mapOf("libexample.so" to true, "libanother.so" to true),
      result
    )
  }

  @Test
  fun preservesValidationFailureWhenPackageCannotBeResolved() {
    val result = NativeRuleValidation.validateNativeLibraries(
      nativeLibs = listOf("libexample.so", "libjiagu.so"),
      findClasses = { emptySet() }
    )

    assertEquals(
      mapOf("libexample.so" to true, "libjiagu.so" to false),
      result
    )
  }

  @Test
  fun acceptsCompanionValidatedNativeLibWithoutResolvingSource() {
    val result = NativeRuleValidation.validateNativeLibraries(
      nativeLibs = listOf("libapp.so", "libflutter.so"),
      otherNativeLibNames = listOf("libapp.so", "libflutter.so"),
      findClasses = { error("Source should not be resolved") }
    )

    assertEquals(
      mapOf("libapp.so" to true, "libflutter.so" to true),
      result
    )
  }

  @Test
  fun preservesCompanionValidationWhenAnotherNativeLibNeedsMissingSource() {
    val result = NativeRuleValidation.validateNativeLibraries(
      nativeLibs = listOf("libapp.so", "libflutter.so", "libjiagu.so"),
      otherNativeLibNames = listOf("libapp.so", "libflutter.so", "libjiagu.so"),
      findClasses = { emptySet() }
    )

    assertEquals(
      mapOf("libapp.so" to true, "libflutter.so" to true, "libjiagu.so" to false),
      result
    )
  }

  @Test
  fun rejectsUnityMarkerWithoutCompanionWithoutResolvingSource() {
    val result = NativeRuleValidation.validateNativeLibraries(
      nativeLibs = listOf("libmain.so"),
      findClasses = { error("Source should not be resolved") }
    )

    assertEquals(mapOf("libmain.so" to false), result)
  }
}
