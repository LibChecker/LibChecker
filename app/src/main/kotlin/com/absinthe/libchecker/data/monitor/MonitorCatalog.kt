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
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.RuleMatcher
import com.absinthe.libchecker.domain.rules.isChineseRuleLanguage
import com.absinthe.rulesbundle.IconResMap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The shell cannot open the private rule database. Transfer only the display fields,
// in the same priority order as the active Rules reader. No writable shared files.
internal suspend fun monitorSnapshot(context: Context, language: String): SharedMemory = withContext(Dispatchers.IO) {
  val bytes = ByteArrayOutputStream()
  val zh = isChineseRuleLanguage(language)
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
  private val matcher = RuleMatcher()

  init {
    repeat(input.readInt()) {
      val type = input.readInt()
      val name = input.readUTF()
      val label = input.readUTF()
      val icon = input.readInt()
      val rule = RuleInfo(name, type, label, AndroidRuleIcon(IconResMap.getIconRes(icon), IconResMap.isSingleColorIcon(icon)))
      matcher.add(rule, input.readBoolean())
    }
  }

  override suspend fun getRule(name: String, @LibType type: Int, regex: Boolean): RuleInfo? = matcher.match(name, type, regex)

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
  }
}
