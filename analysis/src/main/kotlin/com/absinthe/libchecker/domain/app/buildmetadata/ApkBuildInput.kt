package com.absinthe.libchecker.domain.app.buildmetadata

import io.github.libchecker.kapk.DexStringView
import io.github.libchecker.kapk.DexView

/** A borrowed APK member. Entry handles belong to this input and never escape a read. */
interface ApkBuildInput<E : Any> {
  fun entries(): Sequence<E>
  fun find(name: String): E?
  fun name(entry: E): String
  fun isDirectory(entry: E): Boolean

  fun readText(entry: E, maxChars: Int, checkCancelled: () -> Unit): String
  fun firstLine(entry: E, maxChars: Int, checkCancelled: () -> Unit): String
  fun property(entry: E, key: String, checkCancelled: () -> Unit): String?
  fun firstValue(entry: E, prefix: String, checkCancelled: () -> Unit): String?
  fun versionHeader(entry: E, validCounts: IntRange): List<Int>?

  /** Reuse the directory walk. Null entries mean that the directory must be read again. */
  fun scanClasses(
    entries: List<E>?,
    patterns: List<String>,
    hasAny: Boolean,
    probeRuntime: Boolean,
    checkCancelled: () -> Unit,
    onFailure: (UsageFailure) -> Unit
  ): ClassEvidence

  fun scanRuntime(entries: List<E>?, checkCancelled: () -> Unit, onFailure: (UsageFailure) -> Unit): Boolean

  /** A string-only visitor may skip a full DEX read when the requested descriptor is absent. */
  fun visitDex(
    fullIfPresent: String?,
    visitStrings: (suspend (DexStringView) -> Unit)?,
    checkCancelled: () -> Unit,
    onReadFailure: () -> Unit,
    visit: suspend (DexView) -> Unit
  ): Boolean
}

class ClassEvidence(val classes: List<String>, val runtimeMarkers: Set<String>?)
