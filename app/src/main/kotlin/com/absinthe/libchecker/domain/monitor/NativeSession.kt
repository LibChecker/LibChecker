package com.absinthe.libchecker.domain.monitor

import com.absinthe.libchecker.domain.rules.RuleInfo

internal data class NativeProcess(val uid: Int, val pid: Int, val started: Long)

internal data class NativeGroup(
  val pkg: String,
  val uid: Int,
  val rules: List<RuleInfo>,
  val opened: Long,
  val expires: Long
)

// Mutated only by the service's main dispatcher. Different processes may load
// the same SDK, but the user sees one entry per SDK in the current card.
internal class NativeSession {
  private val seen = LinkedHashMap<NativeProcess, MutableSet<String>>()
  private var group: NativeGroup? = null
  private var muted: Pair<Int, String>? = null
  private var mutedUntil = 0L

  fun accept(process: NativeProcess, pkg: String, rule: RuleInfo, now: Long): NativeGroup? {
    val labels = seen.getOrPut(process) { mutableSetOf() }
    if (seen.size > 128) seen.remove(seen.keys.first())
    if (!labels.add(rule.label)) return null
    if (muted == (process.uid to pkg) && now < mutedUntil) return null
    val current = group?.takeIf { it.uid == process.uid && it.pkg == pkg && now < it.expires }
    if (current?.rules?.any { it.label == rule.label } == true) return null
    val opened = current?.opened ?: now
    val rules = listOf(rule) + current?.rules.orEmpty()
    return NativeGroup(pkg, process.uid, rules, opened, minOf(opened + 7000, now + 3000)).also { group = it }
  }

  fun dismiss(pkg: String, rule: RuleInfo, now: Long): Boolean {
    val current = group ?: return false
    if (current.pkg != pkg || rule !in current.rules) return false
    muted = current.uid to current.pkg
    mutedUntil = now + 3000
    group = null
    return true
  }

  fun clear(rulesChanged: Boolean = false) {
    // A screen-off pause does not restart processes or unload their libraries.
    if (rulesChanged) seen.clear()
    group = null
    muted = null
  }
}
