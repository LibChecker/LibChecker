package com.absinthe.libchecker.utils.manifest

import android.util.TypedValue
import androidx.collection.ArrayMap
import io.github.libchecker.kapk.AndroidValue
import io.github.libchecker.kapk.XmlAttribute
import io.github.libchecker.kapk.XmlElementVisitor
import java.io.File

internal class FullManifestReader private constructor() {
  val properties = ArrayMap<String, Any?>()
  val permissionList = ArrayList<String>()
  val declaredServices = ArrayList<Component>()
  val declaredActivities = ArrayList<Component>()
  val declaredReceivers = ArrayList<Component>()
  val declaredProviders = ArrayList<Component>()
  val metadata = ArrayMap<String, MetadataValue>()

  class MetadataValue(val value: AndroidValue, val resourceId: Boolean)

  class Component {
    var parsedName: String? = null
    val name get() = checkNotNull(parsedName)
    var process: String? = null
    var targetActivity: String? = null
    var authorities: String? = null
    var icon = 0
    var enabled: AndroidValue? = null
    var exported: AndroidValue? = null
    var hasIntentFilter = false
    var metadata: ArrayMap<String, MetadataValue>? = null
  }

  val services get() = declaredServices.map { it.name }
  val activities get() = declaredActivities.map { it.name }
  val receivers get() = declaredReceivers.map { it.name }
  val providers get() = declaredProviders.map { it.name }

  // Preview has no resource table. Retain the distinction between resource IDs and value references.
  val previewMetadata: Map<String, Any?>
    get() = metadata.mapValuesTo(ArrayMap<String, Any?>()) { (_, entry) ->
      when {
        entry.resourceId -> entry.value.data.toLong()
        entry.value.type == TypedValue.TYPE_REFERENCE -> entry.value.data
        else -> entry.value.manifestText()
      }
    }

  private var permissionName: String? = null
  internal val permission = node(
    onAttr = { _, name, _, _, value ->
      if (name == "name" && value.type == TypedValue.TYPE_STRING) permissionName = value.text
    },
    onEnd = {
      permissionName?.let(permissionList::add)
      permissionName = null
    }
  )

  // These nodes are siblings, never descendants of one another. Only the result
  // objects survive each declaration; the handlers belong to this document.
  private lateinit var current: Component
  private lateinit var destination: ArrayList<Component>
  private val filter = node { ns, tag ->
    if (ns == null && tag == "action") current.hasIntentFilter = true
    null
  }
  private val component = node(
    onAttr = { ns, name, _, _, value ->
      if (name == "name" && value.type == TypedValue.TYPE_STRING && (ns == null || ns == ANDROID_NS)) {
        current.parsedName = value.manifestText()
      } else if (ns == ANDROID_NS) {
        when (name) {
          "enabled" -> current.enabled = value
          "exported" -> current.exported = value
          "icon" -> if (value.type == TypedValue.TYPE_REFERENCE) current.icon = value.data
          "process" -> if (value.type == TypedValue.TYPE_STRING) current.process = value.text
          "targetActivity" -> if (value.type == TypedValue.TYPE_STRING) current.targetActivity = value.text
          "authorities" -> if (value.type == TypedValue.TYPE_STRING) current.authorities = value.text
        }
      }
    },
    onEnd = { if (current.parsedName != null) destination.add(current) }
  ) { ns, tag ->
    when {
      ns != null -> null

      tag == "meta-data" -> metadataNode(current.metadata ?: ArrayMap<String, MetadataValue>().also { current.metadata = it })

      tag == "intent-filter" -> {
        // Only services retain actionless intent filters.
        if (destination === declaredServices) current.hasIntentFilter = true
        filter
      }

      else -> null
    }
  }

  internal fun applicationChild(ns: String?, tag: String?): XmlElementVisitor? {
    destination = when (tag) {
      "service" -> declaredServices
      "activity", "activity-alias" -> declaredActivities
      "receiver" -> declaredReceivers
      "provider" -> declaredProviders
      "meta-data" -> return if (ns == null) metadataNode(metadata) else null
      else -> return null
    }
    current = Component()
    return component
  }

  private val metadataVisitor = MetadataVisitor()

  private fun metadataNode(target: ArrayMap<String, MetadataValue>): XmlElementVisitor {
    metadataVisitor.target = target
    return metadataVisitor
  }

  private class MetadataVisitor : XmlElementVisitor {
    lateinit var target: ArrayMap<String, MetadataValue>
    private var key: String? = null
    private var literal: AndroidValue? = null
    private var resource: AndroidValue? = null

    override fun attribute(attribute: XmlAttribute) {
      val name = attribute.name.local
      val ns = attribute.name.namespace
      val value = attribute.value
      if (ns != ANDROID_NS) return
      when (name) {
        "name" -> if (value.type == TypedValue.TYPE_STRING) key = value.text
        "resource" -> if (value.type == TypedValue.TYPE_REFERENCE && value.data != 0) resource = value
        "value" -> literal = value
      }
    }

    override fun end() {
      val name = key
      val value = resource ?: literal
      if (name != null && value != null) target[name] = MetadataValue(value, resource != null)
      key = null
      resource = null
      literal = null
    }
  }

  constructor(bytes: ByteArray?) : this() {
    bytes.visitManifest { manifestNode(properties, null, this) }
  }

  constructor(apk: File) : this(readArchiveManifest(apk))

  companion object {
    fun readChecked(apk: File) = FullManifestReader().apply {
      apk.visitCheckedManifest(manifestNode(properties, null, this))
    }
  }
}
