package com.absinthe.libchecker.utils.manifest

import android.content.res.XmlResourceParser
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Xml
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ResourceParserInstrumentedTest {
  @Test
  fun keepsNestedTagsNamespacesTextAndHighlightBoundaries() {
    val input = """<r xmlns:a="http://schemas.android.com/apk/res/android" xmlns:t="http://schemas.android.com/tools" """ +
      """xmlns:p="http://schemas.android.com/apk/res-auto" xmlns:x="urn:test" a:id="1" t:id="2" p:id="3" x:id="4">""" +
      """<r k="值">中文🌐</r><!--note--><s/><s></s></r>"""
    val result = Xml.newPullParser().apply { setInput(input.reader()) }.renderXml()
    assertEquals(
      """
      <r
          android:id="1"
          tools:id="2"
          app:id="3"
          id="4">
          <r k="值">
              中文🌐
          </r>
          <!-- note -->
          <s/>
          <s />
      </r>
      """.trimIndent(),
      result.toString()
    )
    val spans = result.getSpans(0, result.length, ForegroundColorSpan::class.java).sortedBy(result::getSpanStart)
    assertTrue(spans.all { result.getSpanFlags(it) == Spanned.SPAN_EXCLUSIVE_INCLUSIVE })
    assertEquals(
      listOf(
        "<r", "android:", "id=", "\"1\"", "tools:", "id=", "\"2\"", "app:", "id=", "\"3\"", "id=", "\"4\"", ">",
        "<r", "k=", "\"值\"", ">", "</r>", "<!-- note -->", "<s", "/>", "<s", "/>", "</r>"
      ),
      spans.map { result.toString().substring(result.getSpanStart(it), result.getSpanEnd(it)) }
    )
  }

  @Test
  fun showsResolvedCharactersWithoutEscapingOrSplittingTheTag() {
    val input = """<r a="&gt;&amp;&quot;">A &amp; B 🌐</r>"""
    val result = Xml.newPullParser().apply { setInput(input.reader()) }.renderXml()
    assertEquals("<r a=\">&\"\">\n    A & B 🌐\n</r>", result.toString())
  }

  @Test
  fun closesCompiledXmlOnSuccessFailureAndCancellation() {
    val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
    fun read(failure: Exception? = null): CharSequence? {
      val xml = resources.getXml(R.xml.filepaths)
      var closes = 0
      val parser = object : XmlResourceParser by xml {
        override fun nextToken(): Int = if (failure == null) xml.nextToken() else throw failure

        override fun close() {
          closes++
          xml.close()
        }
      }
      return try {
        parser.renderResourceOrNull()
      } finally {
        assertEquals(1, closes)
      }
    }
    assertTrue(requireNotNull(read()).contains("<external-cache-path"))
    assertNull(read(IOException()))
    assertThrows(CancellationException::class.java) { read(CancellationException()) }
  }
}
