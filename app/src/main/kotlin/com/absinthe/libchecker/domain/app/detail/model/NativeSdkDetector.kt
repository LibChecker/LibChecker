package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.domain.rules.RuleInfo

// The graph is local to one ABI. Only original catalog hits vote; inferred rows never become anchors.
internal class NativeSdkDetector(
  rows: List<LibStringItemChip>,
  private val labels: Map<RuleInfo, String>,
  private val needed: Map<String, Set<String>>
) {
  // A missing ELF must never remove a competing catalog match from the graph.
  private val missingAnchors = rows.filter { it.rule != null && it.item.name !in needed }.mapTo(mutableSetOf()) { it.item.name }
  private val anchors = rows.mapNotNull { row ->
    row.rule?.takeIf { row.item.name in needed }?.let { row.item.name to it }
  }.toMap()
  private val consumers = mutableMapOf<String, MutableSet<String>>()
  private val infrastructure: Set<String>
  private val families = mutableMapOf<String, Set<String>>()
  private val siblings = anchors.keys.groupBy { owner(it) }.values.filter { it.size >= 2 }
  private val basenames = needed.keys.associateWith { it.removePrefix("lib").removeSuffix(".so").lowercase() }
  private val stems = basenames.mapValues { (_, name) ->
    name.takeWhile { it.isLetterOrDigit() }.takeIf { it.length >= 5 && it.any(Char::isLetter) }
  }

  init {
    for ((name, deps) in needed) {
      for (dep in deps) if (dep in needed) consumers.getOrPut(dep) { mutableSetOf() }.add(name)
    }
    // Libraries needed by multiple independently identified SDKs are shared infrastructure.
    // They cannot supply ownership evidence in either direction.
    infrastructure = consumers.filterValues { clients ->
      clients.filter { it in anchors }.map(::owner).distinct().size >= 2
    }.keys
    // Learn product tokens from both rule languages. A token must already identify at least
    // two different marked files, with no other SDK using that filename prefix in this ABI.
    for (group in siblings) {
      val key = owner(group.first())
      for (label in setOf(key.first, key.second)) {
        val token = label.lowercase()
        if (token.length !in 3..40 || !token.all(Char::isLetterOrDigit)) continue
        val matches = anchors.keys.filter { it !in infrastructure && basenames.getValue(it).startsWith(token) }
        if (matches.size >= 2 && group.containsAll(matches) &&
          (token.length > 3 || matches.all { basenames.getValue(it).startsWith("${token}_") })
        ) {
          families[token] = matches.toSet()
        }
      }
    }
  }

  private fun owner(name: String) = anchors.getValue(name).sdkKey(labels)

  private fun references(name: String): Set<String> = (consumers[name].orEmpty() + needed[name].orEmpty()).filterTo(mutableSetOf()) { it in anchors && it !in infrastructure }

  private fun shared(name: String): Boolean {
    val clients = consumers[name].orEmpty()
    return clients.size > 1 && clients.any { it !in anchors }
  }

  private fun sharesProductDependency(name: String, token: String, members: Set<String>) = needed.getValue(name).any { dep ->
    dep != name && dep !in infrastructure && basenames[dep]?.startsWith(token) == true &&
      consumers[dep].orEmpty().count { it in members } >= 2
  }

  private fun wrapperCore(name: String): String? {
    val body = name.removePrefix("lib").removeSuffix(".so")
    if (!body.endsWith("jni", ignoreCase = true)) return null
    val stem = body.dropLast(3).trimEnd('_', '-')
    val version = stem.indexOfLast { !it.isDigit() }
    val core = if (version in 3 until stem.lastIndex && stem[version].lowercaseChar() == 'v') stem.take(version) else stem
    return if (core.length >= 3) "lib$core.so" else null
  }

  private fun wrappers(name: String, linked: Set<String>): String? {
    val core = wrapperCore(name)
    return linked.singleOrNull { other ->
      (other == core && other in needed.getValue(name)) ||
        (wrapperCore(other) == name && name in needed.getValue(other))
    }
  }

  private fun productKey(name: String): Set<String> {
    val sdk = owner(name)
    return (sdk.first + " " + sdk.second).lowercase().split(' ').filterTo(mutableSetOf()) {
      it.length >= 5 && it.all(Char::isLetterOrDigit)
    }
  }

  // A package and its descendant must share a product word from the catalog.
  // Ignore vendor-only matches and compare complete segments, never textual prefixes.
  private fun namespaceMatch(
    name: String,
    paths: List<String>,
    anchor: String,
    exports: List<String>,
    product: String
  ): Boolean {
    fun aligned(file: String, other: String, symbols: List<String>): Boolean {
      val parts = file.removePrefix("lib").removeSuffix(".so").lowercase().split('.')
      return parts.size >= 3 && parts[1] == product && parts[0].length >= 4 &&
        product in other.removePrefix("lib").lowercase().split('.', '-', '_') &&
        symbols.any { it.startsWith("jni:" + parts[0] + "_" + product + "_", true) }
    }
    if (aligned(name, anchor, exports) || aligned(anchor, name, paths)) return true
    for (path in paths) {
      for (prefix in exports) {
        if (path != prefix && !path.startsWith("${prefix}_") && !prefix.startsWith("${path}_")) continue
        val shorter = if (prefix.length < path.length) prefix else path
        val parts = shorter.removePrefix("jni:").split('_')
        val skip = if (parts.first().length >= 4) 1 else 2
        if (parts.size >= 3 && parts.drop(skip).any { it.equals(product, true) }) return true
      }
    }
    return false
  }

  private fun familyEvidence(
    name: String,
    token: String,
    members: Set<String>,
    keys: Set<String>,
    signatures: Map<String, Set<String>>
  ): SdkEvidence? {
    if (token.length == 3) {
      // Abbreviations require a delimiter and the same C++ root on both sides.
      val prefix = "cpp:${token}_"
      if (!shared(name) && basenames.getValue(name).startsWith("${token}_") && keys.any { it.startsWith(prefix, true) } &&
        members.any { signatures[it].orEmpty().any { key -> key.startsWith(prefix, true) } }
      ) {
        return SdkEvidence.ELF_PRODUCT
      }
      return null
    }
    if (!basenames.getValue(name).startsWith(token)) {
      val api = "api:$token"
      return SdkEvidence.ELF_PRODUCT.takeIf {
        token.length >= 7 && !shared(name) && basenames.getValue(name).endsWith(token) &&
          keys.any { it.equals(api, true) } && members.any { signatures[it].orEmpty().any { key -> key.equals(api, true) } }
      }
    }
    if (consumers[name].orEmpty().count { it in members } >= 2) return SdkEvidence.ELF_CONSUMERS
    if (shared(name)) return null
    if (sharesProductDependency(name, token, members)) return SdkEvidence.ELF_PEERS
    if (keys.any { it.startsWith("jni:") && token in it.lowercase().split('_').drop(2) }) return SdkEvidence.ELF_JNI
    return null
  }

  fun detect(
    rows: List<LibStringItemChip>,
    excluded: Set<String>,
    readExports: (Set<String>) -> Map<String, Set<String>>,
    checkCancelled: () -> Unit = {}
  ): List<LibStringItemChip> {
    if (anchors.isEmpty()) return rows
    val unknown = (needed.keys - anchors.keys - excluded - infrastructure)
      .filterNot { name -> needed.getValue(name).any { it in missingAnchors } }
      .associateWith(::references)
      .filterValues { it.map(::owner).distinct().size <= 1 }
    if (unknown.isEmpty()) return rows
    val products = (anchors.keys - infrastructure).associateWith(::productKey)
    val jniTokens = products.filterKeys { basenames.getValue(it).endsWith("jni") }.values.flatten().toSet()
    val qualified = products.mapNotNull { (anchor, words) ->
      val parts = basenames.getValue(anchor).split('.')
      parts.getOrNull(1)?.takeIf { parts.size >= 3 && it in words }
    }.toSet()
    val searchTokens = mutableSetOf<String>()
    val stemGroups = anchors.keys.groupBy { stems[it] }
    val selected = mutableSetOf<String>()
    val keep = mutableSetOf<String>()
    val jniProbes = mutableSetOf<String>()
    for ((name, linked) in unknown) {
      checkCancelled()
      val base = basenames.getValue(name)
      if (families.keys.any { base.startsWith(it) || (it.length >= 7 && base.endsWith(it)) }) keep.add(name)
      if (shared(name)) continue
      if (base.endsWith("jni") && jniTokens.isNotEmpty()) {
        searchTokens.addAll(jniTokens)
        jniProbes.add(name)
      }
      if ('.' in base || qualified.any { it in base }) {
        val parts = base.split('.', '_', '-')
        if ('.' in base && parts.size >= 3) {
          searchTokens.add(parts[1])
          jniProbes.add(name)
        } else if (parts.any { it in qualified }) {
          searchTokens.addAll(parts.filter { it in qualified })
          keep.add(name)
        }
      }
      val related = stems[name]?.let { stemGroups[it] }.orEmpty()
      if (linked.isEmpty() && related.isEmpty()) continue
      selected.addAll(linked)
      selected.addAll(related)
      if (related.isNotEmpty() || wrappers(name, linked) != null) keep.add(name)
    }
    siblings.forEach { selected.addAll(it) }
    // Include competing owners for selected product words even if their filenames differ.
    selected.addAll(products.filterValues { words -> words.any { it in searchTokens } }.keys)
    val signatures = readExports(selected - infrastructure)
    val bySignature = mutableMapOf<String, MutableSet<String>>()
    for ((name, keys) in signatures) {
      for (key in keys) bySignature.getOrPut(key) { mutableSetOf() }.add(name)
    }
    // Only pay for the rest of the catalog when a repeated JNI path could
    // independently identify a plugin. Extra hits may veto, never create, a match.
    val repeated = bySignature.filter { (key, hits) ->
      key.startsWith("jni:") && hits.size >= 2 && hits.map(::owner).distinct().size == 1
    }.keys
    val competitors = anchors.keys - signatures.keys
    val verified = if (missingAnchors.isNotEmpty()) {
      emptySet()
    } else if (repeated.isNotEmpty() && competitors.isNotEmpty()) {
      val extra = readExports(competitors)
      if (!extra.keys.containsAll(competitors)) {
        emptySet()
      } else {
        repeated.filterTo(mutableSetOf()) { key ->
          extra.none { (name, keys) -> key in keys && owner(name) != owner(bySignature.getValue(key).first()) }
        }
      }
    } else {
      repeated
    }
    // Multiple independent JNI exports from the same SDK can identify a differently named plugin.
    val unique = bySignature.filter { (key, hits) -> (key !in repeated || key in verified) && hits.map(::owner).distinct().size == 1 }
    val disputed = bySignature.keys - unique.keys
    val repeatedJni = verified.isNotEmpty()
    val informative = unique.filter { (key, hits) ->
      if (!key.startsWith("jni:")) return@filter false
      val sdk = owner(hits.first())
      hits.size > 1 || key.split('_').drop(2).any { it.equals(sdk.first, true) || it.equals(sdk.second, true) }
    }.values.flatten().toSet()
    val jniPaths = signatures.mapValues { (_, keys) -> keys.filter { it.startsWith("jni:") && it !in disputed } }
    // A direct link to a library with no comparable exports cannot pass the symbol test.
    for ((name, linked) in unknown) {
      if (name in keep || shared(name)) continue
      val base = basenames.getValue(name)
      if (repeatedJni || linked.any { anchor ->
          anchor in informative || signatures[anchor].orEmpty().any { key ->
            !key.startsWith("jni:") && base.startsWith(key.substringAfter(':').lowercase())
          }
        }
      ) {
        keep.add(name)
      }
    }
    // A JNI-only candidate has no usable counterpart if none of the anchor paths
    // contains a catalog product segment. Do not open those binaries a second time.
    val namespaces = mutableMapOf<String, MutableList<String>>()
    var hasProductPath = false
    for ((anchor, tokens) in products) {
      if (anchor !in selected) continue
      val paths = jniPaths[anchor].orEmpty()
      for (token in tokens) {
        val supported = paths.any { path ->
          val parts = path.removePrefix("jni:").lowercase().split('_')
          token in parts.drop(if (parts.first().length >= 4) 1 else 2)
        }
        if (supported) hasProductPath = true
        if (supported || token in qualified) namespaces.getOrPut(token) { mutableListOf() }.add(anchor)
      }
    }
    if (hasProductPath) keep.addAll(jniProbes)
    if (keep.isEmpty()) return rows
    val exports = readExports(keep)
    return rows.map { row ->
      checkCancelled()
      val name = row.item.name
      if (row.rule != null || name !in keep) return@map row
      val keys = exports[name].orEmpty() - disputed
      val linked = unknown.getValue(name)
      val owners = linked.mapTo(mutableSetOf(), ::owner)
      var match: SdkSuggestion? = null
      for ((token, members) in families) {
        val evidence = familyEvidence(name, token, members, keys, signatures) ?: continue
        owners.add(owner(members.first()))
        match = SdkSuggestion(anchors.getValue(members.first()), token, evidence)
      }
      if (!shared(name)) {
        wrappers(name, linked)?.let { anchor ->
          match = SdkSuggestion(anchors.getValue(anchor), anchor, SdkEvidence.ELF_WRAPPER)
        }
        val stem = stems[name]
        for (anchor in stem?.let { stemGroups[it] }.orEmpty()) {
          if (anchor in infrastructure || stem !in products.getValue(anchor)) continue
          if (!anchor.equals("lib$stem.so", true) && !name.equals("lib$stem.so", true)) continue
          val symbols = keys + signatures[anchor].orEmpty()
          if (symbols.none { it.substringAfter(':').equals(stem, true) }) continue
          owners.add(owner(anchor))
          match = SdkSuggestion(anchors.getValue(anchor), requireNotNull(stem), SdkEvidence.ELF_PRODUCT)
        }
        val paths = keys.filter { it.startsWith("jni:") && it !in disputed }
        if (namespaces.isNotEmpty() && (paths.isNotEmpty() || name.count { it == '.' } > 1)) {
          val words = paths.flatMapTo(mutableSetOf()) { it.removePrefix("jni:").lowercase().split('_') }
          if (name.count { it == '.' } > 1) words.addAll(name.lowercase().split('.'))
          for (word in words) {
            val candidates = namespaces[word] ?: continue
            for (anchor in candidates) {
              if (!namespaceMatch(name, paths, anchor, jniPaths[anchor].orEmpty(), word)) continue
              owners.add(owner(anchor))
              match = SdkSuggestion(anchors.getValue(anchor), word, SdkEvidence.ELF_NAMESPACE)
            }
          }
        }
        for (key in keys) {
          val hits = unique[key] ?: continue
          val sameFamily = stem != null && hits.any { stems[it] == stem }
          // Common C/C++ exports are easy to inherit from a static dependency. Require a name
          // connection too; a shared JNI package is already scoped to the Java namespace.
          val jni = key.startsWith("jni:")
          val token = key.substringAfter(':').lowercase()
          val sdk = owner(hits.first())
          if (!jni && (
              !name.removePrefix("lib").startsWith(token, true) ||
                hits.none { it.removePrefix("lib").startsWith(token, true) }
              )
          ) {
            continue
          }
          val scopedPair = sameFamily && jni && token.count { it == '_' } >= 4 && requireNotNull(stem).length >= 8
          if (hits.size == 1 && !scopedPair) {
            // A wrapper can re-export the wrapped library's namespace. Require the
            // signature to independently identify the catalog owner, not just the file.
            val identifiers = if (jni) token.split('_').drop(2) else listOf(token)
            if (identifiers.none { id -> id.length >= 4 && (id.equals(sdk.first, true) || id.equals(sdk.second, true)) }) continue
          }
          owners.add(sdk)
          val evidence = when {
            hits.any { it in linked } -> SdkEvidence.ELF_LINK
            sameFamily -> SdkEvidence.ELF_FAMILY
            key in verified -> SdkEvidence.ELF_MULTIPLE
            else -> continue
          }
          match = SdkSuggestion(anchors.getValue(hits.first()), key, evidence)
        }
      }
      if (owners.size == 1 && match != null) row.copy(suggestion = match) else row
    }
  }
}
