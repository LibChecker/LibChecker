package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.domain.rules.RuleInfo

data class SdkGroup(
  val rule: RuleInfo?,
  val label: String,
  val count: Int,
  val index: Int
)

enum class SdkEvidence { MULTIPLE_MATCHES, PRIVATE_PROCESS, CUSTOM_ACTION, COMMON_PACKAGE, ELF_LINK, ELF_FAMILY, ELF_MULTIPLE, ELF_CONSUMERS, ELF_PEERS, ELF_JNI, ELF_WRAPPER, ELF_NAMESPACE, ELF_PRODUCT }

data class SdkSuggestion(val anchor: RuleInfo?, val namespace: String, val evidence: SdkEvidence)

// Android v5 has no UUID column. Compare both translations, independent of display language and artwork.
internal fun RuleInfo.sdkKey(otherLabels: Map<RuleInfo, String>) = label to (otherLabels[this] ?: label)

// Work on one complete application snapshot. Only catalog matches can be anchors.
internal object ComponentSdkDetector {
  private val generic = setOf("android", "app", "apps", "core", "common", "sdk", "service", "services", "internal", "impl", "mobile", "lib", "api", "util", "utils", "client", "platform", "push")
  private val genericProcesses = setOf("push", "remote", "worker", "service", "main", "sync", "background", "daemon", "webview")

  private data class Candidate(
    val type: Int,
    val row: LibStringItemChip,
    val namespace: String,
    val process: String?,
    val actions: Set<String>
  )

  fun detect(
    rows: Map<Int, List<LibStringItemChip>>,
    host: String,
    actions: Map<Pair<Int, String>, Set<String>>,
    applicationClass: String? = null,
    otherLabels: Map<RuleInfo, String> = emptyMap()
  ): Map<Int, List<LibStringItemChip>> {
    val candidates = rows.flatMap { (type, items) ->
      items.mapNotNull { row ->
        val name = row.item.name
        val namespace = name.substringBeforeLast('.', "")
        if (name.startsWith('.') || name.startsWith("$host.") || namespace.isEmpty()) return@mapNotNull null
        val process = row.item.process?.removePrefix(host)?.takeIf {
          it.startsWith(':') && it.length >= 5 && it.drop(1).lowercase() !in genericProcesses
        }
        val custom = actions[type to name].orEmpty().filterTo(mutableSetOf()) {
          it.startsWith("$namespace.") && !it.startsWith("android.")
        }
        Candidate(type, row, namespace, process, custom)
      }
    }
    // The application ID may differ from the code namespace (product flavors, renamed apps).
    // A dominant unmarked code tree is unsafe to attribute, even if the Application is a stub.
    val total = rows.values.sumOf { it.size }
    val dominant = candidates.asSequence().filter { it.row.rule == null }
      .groupingBy { codeRoot(it.namespace) }.eachCount()
      .filterValues { it >= 8 && it * 3 >= total }.keys
    val applicationRoot = applicationClass?.substringBeforeLast('.', "")?.let(::codeRoot)
    val suggestions = mutableMapOf<Pair<Int, String>, SdkSuggestion>()
    for ((namespace, members) in candidates.groupBy { it.namespace }) {
      if (members.size < 2 || members.all { it.row.rule != null }) continue
      val root = codeRoot(namespace)
      if (root == applicationRoot || root in dominant) continue
      val parts = namespace.split('.')
      if (parts.size < 3 || parts.any { it.length < 2 }) continue
      val specific = parts.drop(2).any { it.length >= 3 && it.lowercase() !in generic }
      // Generic suffixes require independent evidence, even with multiple anchors.
      if (!specific && parts.size < 4) continue
      val anchors = members.filter { it.row.rule != null }
      val keys = anchors.map { it.row.rule?.sdkKey(otherLabels) }.distinct()
      if (keys.size > 1) continue
      val anchor = anchors.firstOrNull()?.row?.rule
      val processes = anchors.mapNotNull { it.process }.toSet()
      val sharedActions = anchors.flatMap { it.actions }.toSet()
      val matches = anchors.distinctBy { it.row.item.name }.size
      val unknownCluster = anchor == null && specific && parts.size >= 4 && !host.startsWith(namespace + ".") &&
        members.distinctBy { it.row.item.name }.size >= 3
      for (member in members) {
        if (member.row.rule != null) continue
        val evidence = when {
          specific && matches >= 2 -> SdkEvidence.MULTIPLE_MATCHES
          member.process != null && member.process in processes -> SdkEvidence.PRIVATE_PROCESS
          member.actions.any { it in sharedActions } -> SdkEvidence.CUSTOM_ACTION
          unknownCluster -> SdkEvidence.COMMON_PACKAGE
          else -> continue
        }
        suggestions[member.type to member.row.item.name] = SdkSuggestion(anchor, namespace, evidence)
      }
    }
    if (suggestions.isEmpty()) return rows
    return rows.mapValues { (type, items) ->
      items.map { row -> suggestions[type to row.item.name]?.let { row.copy(suggestion = it) } ?: row }
    }
  }

  private fun codeRoot(namespace: String): String {
    val parts = namespace.split('.', limit = 5)
    // Do not treat a platform qualifier as the product segment.
    val depth = if (parts.getOrNull(2) in generic) 4 else 3
    return parts.take(depth).joinToString(".")
  }
}

// Group only visible rows. Confirmed members lead each group and supply the detail action.
internal fun List<LibStringItemChip>.groupBySdk(otherLabels: Map<RuleInfo, String> = emptyMap()): List<LibStringItemChip> {
  val ordered = sortedWith(compareByDescending<LibStringItemChip> { it.rule != null }.thenBy { it.item.name })
  val groups = ordered.groupBy { row ->
    (row.rule ?: row.suggestion?.anchor)?.sdkKey(otherLabels) ?: row.suggestion?.namespace?.let { it to null }
  }
  val singles = mutableListOf<LibStringItemChip>()
  return buildList {
    for ((key, members) in groups) {
      if (key == null || members.size == 1) {
        singles.addAll(members)
        continue
      }
      val first = members.first()
      val rule = first.rule ?: first.suggestion?.anchor
      members.forEachIndexed { index, member ->
        add(member.copy(group = SdkGroup(rule, key.first, members.size, index)))
      }
    }
    addAll(singles.sortedWith(compareByDescending<LibStringItemChip> { it.rule != null }.thenBy { it.item.name }))
  }
}
