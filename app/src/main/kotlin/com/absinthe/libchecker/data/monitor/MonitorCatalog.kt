package com.absinthe.libchecker.data.monitor

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SharedMemory
import android.system.OsConstants
import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.rulesbundle.IconResMap
import com.absinthe.rulesbundle.Rule
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.regex.Pattern
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The shell cannot open the private rule database. Transfer only the display fields,
// in the same priority order as the active Rules reader. No writable shared files.
internal suspend fun monitorSnapshot(context: Context, language: String): SharedMemory = withContext(Dispatchers.IO) {
  val bytes = ByteArrayOutputStream()
  val zh = language.substringBefore('-').substringBefore('_').equals("zh", true)
  val types = listOf(NATIVE, ACTIVITY, SERVICE, RECEIVER, PROVIDER, ACTION_IN_RULES).joinToString()
  DataOutputStream(bytes).use { out ->
    val path = RulesRepository.getDatabaseFile(context).path
    SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
      db.rawQuery("SELECT * FROM rules_table WHERE type IN ($types) ORDER BY priority, _id", null).use { rows ->
        val name = rows.getColumnIndexOrThrow("name")
        val type = rows.getColumnIndexOrThrow("type")
        val icon = rows.getColumnIndexOrThrow("iconIndex")
        val regex = rows.getColumnIndexOrThrow("isRegexRule")
        val label = rows.getColumnIndexOrThrow("label")
        val english = rows.getColumnIndex("labelEn")
        out.writeInt(rows.count)
        while (rows.moveToNext()) {
          out.writeInt(rows.getInt(type))
          out.writeUTF(rows.getString(name))
          out.writeUTF(if (!zh && english >= 0 && !rows.isNull(english)) rows.getString(english) else rows.getString(label))
          out.writeInt(rows.getInt(icon))
          out.writeBoolean(rows.getInt(regex) != 0)
        }
      }
    }
  }
  val memory = SharedMemory.create("LibChecker rules", bytes.size())
  try {
    val buffer = memory.mapReadWrite()
    try {
      buffer.put(bytes.toByteArray())
    } finally {
      SharedMemory.unmap(buffer)
    }
    check(memory.setProtect(OsConstants.PROT_READ))
    memory
  } catch (failure: Throwable) {
    memory.close()
    throw failure
  }
}

// Only the pure native companion validation is shared with RulesRepository.
internal class MonitorCatalog private constructor(input: DataInputStream) : RuleCatalog by RulesRepository {
  private val exact = mutableMapOf<Int, MutableMap<String, Rule>>()
  private val patterns = mutableMapOf<Int, MutableList<Pair<RulePattern, Rule>>>()

  init {
    repeat(input.readInt()) {
      val type = input.readInt()
      val name = input.readUTF()
      val label = input.readUTF()
      val icon = input.readInt()
      val rule = Rule(name, type, label, IconResMap.getIconRes(icon), null, null, IconResMap.isSingleColorIcon(icon))
      exact.getOrPut(type) { hashMapOf() }[name] = rule
      if (input.readBoolean()) {
        patterns.getOrPut(type) { mutableListOf() }.add(RulePattern(portablePattern(name)) to rule)
      }
    }
  }

  override suspend fun getRule(name: String, @LibType type: Int, regex: Boolean): Rule? {
    exact[type]?.get(name)?.let { return it }
    if (!regex || name.any { it in "\n\r\u0085\u2028\u2029" }) return null
    return patterns[type]?.firstOrNull { it.first.matches(name) }?.second?.copy(libName = name)
  }

  companion object {
    fun read(memory: SharedMemory): MonitorCatalog {
      val buffer = memory.mapReadOnly()
      val bytes = try {
        ByteArray(buffer.remaining()).also { buffer.get(it) }
      } finally {
        SharedMemory.unmap(buffer)
      }
      return MonitorCatalog(DataInputStream(ByteArrayInputStream(bytes)))
    }

    // Match Rules' ASCII digit semantics on Android ICU, including character classes.
    private fun portablePattern(pattern: String) = buildString {
      var inClass = false
      var i = 0
      while (i < pattern.length) {
        val c = pattern[i++]
        if (c == '\\' && i < pattern.length) {
          val escaped = pattern[i++]
          if (escaped == 'd') append(if (inClass) "0-9" else "[0-9]") else append(c).append(escaped)
        } else {
          if (c == '[') inClass = true
          if (c == ']') inClass = false
          append(c)
        }
      }
    }
  }
}

// Only reject impossible matches. Keep the original regex and priority for all candidates.
internal class RulePattern(expression: String) {
  private val pattern = Pattern.compile(expression)
  private val prefix = requiredPrefix(expression)

  fun matches(name: String): Boolean = name.startsWith(prefix) && pattern.matcher(name).matches()

  private fun requiredPrefix(expression: String): String {
    // Alternatives and inline options can bypass a literal or change case sensitivity.
    if ('|' in expression || "(?" in expression) return ""
    val literal = StringBuilder()
    var i = if (expression.startsWith('^')) 1 else 0
    while (i < expression.length) {
      val c = expression[i++]
      when {
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "_-/" -> literal.append(c)

        c == '\\' && expression.getOrNull(i) == '.' -> {
          literal.append('.')
          i++
        }

        else -> {
          if (c in "?*{" && literal.isNotEmpty()) literal.deleteCharAt(literal.lastIndex)
          break
        }
      }
    }
    return literal.toString()
  }
}
