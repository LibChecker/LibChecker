package com.absinthe.libchecker.domain.monitor

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.rules.RuleInfo

// Cache the catalog decision only. Ownership and companion checks still run per installation.
internal class MonitorRules(private val lookup: suspend (String, Int, Boolean) -> RuleInfo?) {
  private data class Key(val name: String, val type: Int, val regex: Boolean)

  private val entries = LinkedHashMap<Key, RuleInfo?>(64, 0.75f, true)

  suspend fun find(name: String, @LibType type: Int, regex: Boolean): RuleInfo? {
    val key = Key(name, type, regex)
    synchronized(entries) {
      if (entries.containsKey(key)) return entries[key]
    }
    val result = lookup(name, type, regex)
    synchronized(entries) {
      entries[key] = result
      if (entries.size > 512) entries.remove(entries.keys.first())
    }
    return result
  }
}
