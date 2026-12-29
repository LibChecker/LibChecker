package com.absinthe.libchecker.domain.app.buildmetadata

object KotlinRuntimeEvidence {
  val KOTLIN_DEX_PATTERNS = listOf(
    "Lkotlin/*",
    "Lkotlinx/*"
  )

  fun hasSufficientKotlinRuntimeEvidence(markers: Set<String>): Boolean {
    return KOTLIN_RUNTIME_STRING_MARKERS.count(markers::contains) >= KOTLIN_RUNTIME_STRING_THRESHOLD ||
      KOTLIN_RUNTIME_STRING_PAIRS.any { (first, second) -> first in markers && second in markers }
  }

  private const val KOTLIN_RUNTIME_STRING_THRESHOLD = 2
  const val MAX_KOTLIN_RUNTIME_SCAN_BYTES = 32 * 1024 * 1024
  private val KOTLIN_RUNTIME_STRING_MARKERS = listOf(
    "kotlin.jvm.functions.Function1",
    "kotlin.coroutines.jvm.internal.BaseContinuationImpl",
    "kotlinx.coroutines.internal.StackTraceRecoveryKt",
    "COROUTINE_SUSPENDED"
  )

  // Exact pairs from Kotlin's reflection runtime, Intrinsics/collections and
  // suspend state machines. Keep these separate from the legacy two-marker rule:
  // unrelated messages or one legacy marker plus one new message are insufficient.
  private val KOTLIN_RUNTIME_STRING_PAIRS = listOf(
    " (Kotlin reflection is not available)" to "kotlin.reflect.jvm.internal.ReflectionFactoryImpl",
    "Parameter specified as non-null is null: method " to "Operation is not supported for read-only collection",
    "call to 'resume' before 'invoke' with coroutine" to "This continuation is already complete"
  )
  val KOTLIN_RUNTIME_ALL_MARKERS = KOTLIN_RUNTIME_STRING_MARKERS +
    KOTLIN_RUNTIME_STRING_PAIRS.flatMap { (first, second) -> listOf(first, second) }
}
