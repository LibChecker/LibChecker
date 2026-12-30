package android.os

/** No-op platform tracing for JVM tests that exercise reference batch loading. */
object Trace {
  @JvmStatic fun beginSection(sectionName: String) = Unit

  @JvmStatic fun endSection() = Unit

  @JvmStatic fun beginAsyncSection(sectionName: String, cookie: Int) = Unit

  @JvmStatic fun endAsyncSection(sectionName: String, cookie: Int) = Unit
}
