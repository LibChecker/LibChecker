package com.absinthe.libchecker.utils.manifest

import android.content.res.XmlResourceParser
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.FormattedXml
import io.github.libchecker.kapk.XmlFormatter
import io.github.libchecker.kapk.XmlName
import io.github.libchecker.kapk.XmlTokenKind
import org.xmlpull.v1.XmlPullParser
import timber.log.Timber

private object Colors {
  val tag = UiUtils.getRandomColor()
  val prefix = UiUtils.getRandomColor()
  val name = UiUtils.getRandomColor()
  val value = UiUtils.getRandomColor()
  val comment = UiUtils.getRandomColor()
}

private val prefixes = mapOf(
  ANDROID_NS to "android",
  "http://schemas.android.com/tools" to "tools",
  "http://schemas.android.com/apk/res-auto" to "app"
)

private class StartTag(val empty: Boolean, val attributes: List<Pair<XmlName, String>>)

private class Highlight(val start: Int, val end: Int, val color: Int)

internal fun XmlResourceParser.renderResourceOrNull(checkCancelled: () -> Unit = {}): CharSequence? = use {
  runCatching { renderXml(checkCancelled) }.getOrElseRecoverable {
    Timber.e(it.toString())
    null
  }
}

internal fun XmlPullParser.renderXml(checkCancelled: () -> Unit = {}): SpannableString {
  val formatter = XmlFormatter(withTokens = true, checkCancelled = checkCancelled)
  val starts = ArrayDeque<StartTag>()
  val values = ArrayDeque<String>()
  // nextToken splits character data at entity references.
  val pending = StringBuilder()
  fun flushText() {
    if (pending.isNotBlank()) {
      val value = pending.toString()
      values.addLast(value)
      formatter.text(value)
    }
    pending.clear()
  }

  var event = eventType
  while (event != XmlPullParser.END_DOCUMENT) {
    checkCancelled()
    if (event != XmlPullParser.TEXT && event != XmlPullParser.ENTITY_REF && event != XmlPullParser.CDSECT) flushText()
    when (event) {
      XmlPullParser.START_TAG -> {
        val attributes = List(attributeCount) { index ->
          val namespace = getAttributeNamespace(index)?.takeIf { it.isNotEmpty() }
          XmlName(namespace, getAttributeName(index)) to getAttributeValue(index)
        }
        starts.addLast(StartTag(isEmptyElementTag, attributes))
        formatter.start(XmlName(null, name), attributes)
      }

      XmlPullParser.END_TAG -> formatter.end(XmlName(null, name))

      XmlPullParser.TEXT, XmlPullParser.ENTITY_REF, XmlPullParser.CDSECT -> text?.let(pending::append)

      XmlPullParser.COMMENT -> formatter.comment(" $text ")
    }
    event = nextToken()
  }
  return formatter.finish().getOrThrow().preview(starts, values, checkCancelled)
}

// kapk marks names without punctuation and inserts namespace declarations. The
// resource preview shows Android's resolved values and only the familiar prefixes.
private fun FormattedXml.preview(
  starts: ArrayDeque<StartTag>,
  values: ArrayDeque<String>,
  checkCancelled: () -> Unit
): SpannableString {
  val output = StringBuilder()
  val highlights = mutableListOf<Highlight>()
  var cursor = 0
  var depth = 0

  fun write(value: String, color: Int) {
    val start = output.length
    output.append(value)
    highlights.add(Highlight(start, output.length, color))
  }

  for (token in tokens) {
    checkCancelled()
    if (token.start < cursor) continue
    val start = token.start
    val end = token.endExclusive
    when (token.kind) {
      XmlTokenKind.TAG -> {
        val closing = text[start - 1] == '/'
        val bracket = start - if (closing) 2 else 1
        output.append(text, cursor, bracket)
        if (closing) {
          depth--
          write(text.substring(bracket, end + 1), Colors.tag)
          cursor = end + 1
          continue
        }

        write(text.substring(bracket, end), Colors.tag)
        val tag = starts.removeFirst()
        for ((key, value) in tag.attributes) {
          if (tag.attributes.size == 1) {
            output.append(' ')
          } else {
            output.append('\n').append("    ".repeat(depth + 1))
          }
          prefixes[key.namespace]?.let { write("$it:", Colors.prefix) }
          write("${key.local}=", Colors.name)
          write("\"$value\"", Colors.value)
        }
        // The formatter escapes > inside attribute values.
        val close = text.indexOf('>', end)
        if (text[close - 1] == '/') {
          if (!tag.empty) output.append(' ')
          write("/>", Colors.tag)
        } else {
          write(">", Colors.tag)
          depth++
        }
        cursor = close + 1
      }

      XmlTokenKind.COMMENT -> {
        output.append(text, cursor, start)
        write(text.substring(start, end), Colors.comment)
        cursor = end
      }

      XmlTokenKind.TEXT -> {
        output.append(text, cursor, start)
        output.append('\n').append("    ".repeat(depth))
        output.append(values.removeFirst())
        output.append('\n').append("    ".repeat(depth - 1))
        cursor = end
      }

      else -> Unit
    }
  }
  return SpannableString(output).apply {
    for (span in highlights) {
      setSpan(ForegroundColorSpan(span.color), span.start, span.end, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
    }
  }
}
