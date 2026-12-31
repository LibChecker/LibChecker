package com.absinthe.libchecker.utils.extensions

import android.graphics.Typeface
import android.os.Parcel
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.core.os.BundleCompat
import androidx.fragment.app.Fragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.database.entity.LCItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FragmentArgumentsInstrumentedTest {
  @Test
  fun detailAndSnapshotArgumentsSurviveParcelRoundTrip() {
    val item = LCItem("overlay.pkg", "Overlay", "1", 1, 0, 0, false, 0, 0, 34, 0)
    val xml = SpannableString("<app/>").apply {
      setSpan(StyleSpan(Typeface.BOLD), 1, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val time = 1_800_000_000_000L
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      val fragment = Fragment().putArguments(
        "item" to item,
        "xml" to xml,
        "payload" to "snapshot-id",
        "name" to null,
        "type" to 12,
        "manage" to true,
        "time" to time
      )
      val parcel = Parcel.obtain()
      try {
        parcel.writeBundle(fragment.requireArguments())
        parcel.setDataPosition(0)
        val args = requireNotNull(parcel.readBundle(LCItem::class.java.classLoader))
        assertEquals(item, BundleCompat.getParcelable(args, "item", LCItem::class.java))
        val restored = args.getCharSequence("xml") as Spanned
        assertEquals(xml.toString(), restored.toString())
        assertEquals(Typeface.BOLD, restored.getSpans(0, restored.length, StyleSpan::class.java).single().style)
        assertEquals("snapshot-id", args.getString("payload"))
        assertTrue(args.containsKey("name"))
        assertNull(args.getString("name"))
        assertEquals(12, args.getInt("type"))
        assertTrue(args.getBoolean("manage"))
        assertEquals(time, args.getLong("time"))
      } finally {
        parcel.recycle()
      }
    }
  }
}
