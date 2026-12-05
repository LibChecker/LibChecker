package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.constant.AbilityType
import com.absinthe.libchecker.domain.app.detail.content.AppDetailSignatures
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.adapter.LibStringAdapter
import com.absinthe.libchecker.domain.app.detail.ui.impl.DetailListFragment
import com.absinthe.libchecker.domain.app.detail.ui.impl.NativeAnalysisFragment
import com.absinthe.libchecker.view.app.EmptyListView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailListInitializationInstrumentedTest {
  @Test
  fun cachedEmptyItemsKeepPageSpecificMessagesAfterInitialization() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val activity = instrumentation.startActivitySync(
      Intent(instrumentation.targetContext, AppDetailActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ) as AppDetailActivity
    try {
      instrumentation.runOnMainSync {
        val state = ViewModelProvider(activity)[DetailViewModel::class.java].contentState
        // Missing Harmony groups must resolve to empty, not stay in loading.
        state.emitAbilities(emptyMap())
        state.signatures.value = AppDetailSignatures(emptyList(), verificationUnavailable = true)
        listOf(state.nativeLibItems, state.staticLibItems, state.metaDataItems, state.permissionsItems, state.dexLibItems, state.componentsMap[ACTIVITY])
          .forEach { it.value = emptyList() }
      }
      listOf(
        DetailListFragment.newInstance("", AbilityType.PAGE, ability = true) to R.string.empty_list,
        NativeAnalysisFragment.newInstance("") to R.string.empty_list,
        DetailListFragment.newInstance("", STATIC) to R.string.empty_list,
        DetailListFragment.newInstance("", METADATA) to R.string.empty_list,
        DetailListFragment.newInstance("", PERMISSION) to R.string.empty_list,
        DetailListFragment.newInstance("", ACTIVITY) to R.string.empty_list,
        DetailListFragment.newInstance("", DEX) to R.string.uncharted_territory,
        DetailListFragment.newInstance("", SIGNATURES) to R.string.signature_verification_unavailable
      ).forEach { (fragment, message) ->
        instrumentation.runOnMainSync {
          activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
          val adapter = fragment.getRecyclerView().adapter as LibStringAdapter
          assertFalse(adapter.animationEnable)
          assertTrue(adapter.isStateViewEnable)
          assertEquals(activity.getString(message), (adapter.stateView as EmptyListView).text.text.toString())
          activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
        }
      }
    } finally {
      instrumentation.runOnMainSync { activity.finish() }
    }
  }
}
