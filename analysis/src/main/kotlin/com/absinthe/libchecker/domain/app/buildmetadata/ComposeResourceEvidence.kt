package com.absinthe.libchecker.domain.app.buildmetadata

object ComposeResourceEvidence {
  const val ASSET_PREFIX = "assets/composeResources/"
  const val PROVIDER = "org.jetbrains.compose.resources.AndroidContextProvider"
  private const val CLASS_PATTERN = "Lorg/jetbrains/compose/resources/*"
  val classPatterns = listOf(CLASS_PATTERN)

  fun <E : Any> hasPayload(input: ApkBuildInput<E>, checkCancelled: () -> Unit): Boolean = input.entries().any { entry ->
    checkCancelled()
    !input.isDirectory(entry) && input.name(entry).startsWith(ASSET_PREFIX)
  }

  // An asset alone is not evidence of a Compose runtime. Validate the set
  // before consulting a provider or borrowing any additional DEX streams.
  inline fun matches(
    hasPayload: Boolean,
    matchesPackage: () -> Boolean,
    hasProvider: () -> Boolean,
    hasClasses: () -> Boolean
  ): Boolean = hasPayload && matchesPackage() && (hasProvider() || hasClasses())
}
