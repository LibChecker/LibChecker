package com.absinthe.libchecker.utils.apk.locale

/** An XML alias can point into a different APK; a file path is meaningful only inside its owner. */
internal class LocaleConfigIndex {
  sealed interface Target
  data class File(val apkPath: String, val entryName: String) : Target
  data class Reference(val id: Int) : Target
  data object Unknown : Target

  private val variants = mutableMapOf<Int, MutableSet<Target>>()
  private var budget = 2 * 1024 * 1024
  var truncated = false
    private set

  fun add(id: Int, target: Target) {
    if (truncated) return
    if (variants.getOrPut(id) { mutableSetOf() }.add(target)) {
      budget -= 96 + if (target is File) 2 * target.entryName.length else 0
      if (budget <= 0) truncated = true
    }
  }

  fun merge(other: LocaleConfigIndex) {
    for ((id, targets) in other.variants) {
      for (target in targets) add(id, target)
    }
    truncated = truncated || other.truncated
  }

  fun resolve(id: Int, files: MutableSet<File>, checkCancelled: () -> Unit = {}): Boolean {
    val visited = mutableSetOf<Int>()
    val active = mutableSetOf<Int>()
    var complete = !truncated
    fun visit(key: Int) {
      checkCancelled()
      if (key in active || visited.size >= 64) {
        complete = false
        return
      }
      if (!visited.add(key)) return
      active.add(key)
      val targets = variants[key]
      if (targets == null) complete = false
      for (target in targets.orEmpty()) {
        when (target) {
          is File -> if (files.size < 256) files.add(target) else complete = false
          is Reference -> visit(target.id)
          Unknown -> complete = false
        }
      }
      active.remove(key)
    }
    visit(id)
    return complete
  }
}
