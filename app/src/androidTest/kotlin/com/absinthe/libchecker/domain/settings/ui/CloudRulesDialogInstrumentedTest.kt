package com.absinthe.libchecker.domain.settings.ui

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ViewFlipper
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.preference.ListPreference
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.rules.CloudRulesUpdatePlan
import com.absinthe.libchecker.domain.rules.RuleBundleManifest
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.ui.preference.view.PreferenceItemView
import com.absinthe.libchecker.view.app.RuleLoadingView
import com.google.android.material.button.MaterialButton
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class CloudRulesDialogInstrumentedTest {
  @Test
  fun rulesRowShowsUpdateUntilTheNewCatalogIsActive() = withRepository { repository ->
    val koin = GlobalContext.get()
    val original = koin.get<RuleSettingsRepository>()
    val active = MutableStateFlow<Int?>(48)
    koin.declare<RuleSettingsRepository>(object : RuleSettingsRepository by original {
      override val activeRuleVersion = active
      override fun selectRemoteRepository(repository: String) = Unit
    })
    try {
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_APPLICATION_PREFERENCES)
      val title = context.getString(R.string.cloud_rules)
      val update = context.getString(R.string.settings_update_available)
      fun MainActivity.hasBadge(): Boolean? {
        return findViewById<ViewGroup>(android.R.id.content).descendants
          .filterIsInstance<PreferenceItemView>()
          .firstOrNull { it.isShown && it.contentDescription?.startsWith(title) == true }
          ?.contentDescription?.contains(update)
      }
      fun MainActivity.settings(): SettingsFragment {
        val container = supportFragmentManager.fragments.filterIsInstance<SettingsContainerFragment>().single()
        return container.childFragmentManager.findFragmentById(R.id.settings_content) as SettingsFragment
      }
      ActivityScenario.launch<MainActivity>(intent).use { scenario ->
        val background = repository.nextRequest()
        val dialog = CloudRulesDialogFragment()
        scenario.onActivity { activity ->
          dialog.showNow(activity.settings().childFragmentManager, "rules")
        }
        scenario.await { dialog.isLoadingShown() }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { dialog.dismissNow() }
        val reopened = CloudRulesDialogFragment()
        scenario.onActivity { activity ->
          reopened.showNow(activity.settings().childFragmentManager, "rules")
        }
        scenario.await { reopened.isLoadingShown() }
        background.complete(repository.plan)
        scenario.await { reopened.updateButton()?.isEnabled == true }
        scenario.onActivity { activity ->
          reopened.dismissNow()
          activity.settings().scrollToPreference(Constants.PREF_CLOUD_RULES)
        }
        scenario.await { it.hasBadge() == true }
        assertEquals(1, repository.calls.get())
        assertEquals(0, repository.cancellations.get())
        active.value = 49
        scenario.await { it.hasBadge() == false }
        active.value = 48
        scenario.await { it.hasBadge() == true }
        scenario.onActivity { activity ->
          requireNotNull(activity.settings().findPreference<ListPreference>(Constants.PREF_RULES_REPO))
            .callChangeListener(Constants.REPO_GITHUB)
        }
        val obsolete = repository.nextRequest()
        scenario.await { it.hasBadge() == false }
        scenario.onActivity { activity ->
          requireNotNull(activity.settings().findPreference<ListPreference>(Constants.PREF_RULES_REPO))
            .callChangeListener(Constants.REPO_GITLAB)
        }
        repository.nextRequest().completeExceptionally(IOException("Offline"))
        scenario.await { repository.cancellations.get() == 1 }
        obsolete.complete(repository.plan)
        scenario.await { it.hasBadge() == false }
      }
    } finally {
      koin.declare<RuleSettingsRepository>(original)
    }
  }

  @Test
  fun retryUsesOnlyOneFadeAnimation() = withRepository { repository ->
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      val dialog = scenario.showCloudRules()
      repository.nextRequest().complete(null)
      scenario.await { dialog.hasRetryActionButton() && !dialog.isLoadingShown() }
      lateinit var outgoing: View
      scenario.onActivity {
        outgoing = dialog.retryActionButton().parent as View
        val flipper = outgoing.parent as ViewFlipper
        assertNull("The built-in fade must not overlap an XML exit animation", flipper.outAnimation)
        assertNull("The built-in fade must not overlap an XML entry animation", flipper.inAnimation)
        dialog.retryActionButton().performClick()
      }
      repository.nextRequest()
      scenario.await { dialog.isLoadingShown() }
      scenario.onActivity {
        assertTrue(dialog.isLoadingShown())
        assertNull("The built-in property fade must not overlap a legacy alpha animation", outgoing.animation)
      }
      scenario.await { !dialog.hasRetryActionButton() }
      scenario.onActivity { dialog.dismissNow() }
    }
  }

  @Test
  fun failedAndEmptyResponsesCanRetryAndRecover() = withRepository { repository ->
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      val dialog = scenario.showCloudRules()
      repository.nextRequest().completeExceptionally(IOException("Offline"))
      scenario.await { dialog.hasRetryActionButton() && !dialog.isLoadingShown() }
      scenario.onActivity {
        assertFalse(dialog.root.descendants.filterIsInstance<RuleLoadingView>().single().isShown)
        assertTrue(
          dialog.root.descendants.filterIsInstance<TextView>().any { text ->
            text.isShown && text.text.toString() == it.getString(R.string.toast_cloud_rules_update_error)
          }
        )
        val visibleText = dialog.root.descendants.filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
        assertTrue(visibleText.containsAll(listOf("48", "?")))
        dialog.retryActionButton().performClick()
      }

      val retry = repository.nextRequest()
      scenario.await { dialog.isLoadingShown() && !dialog.hasRetryActionButton() }
      retry.complete(null)
      scenario.await { dialog.hasRetryActionButton() && !dialog.isLoadingShown() }
      scenario.onActivity { dialog.retryActionButton().performClick() }
      repository.nextRequest().complete(repository.plan)
      scenario.await {
        !dialog.hasRetryActionButton() && !dialog.isLoadingShown() && dialog.root.descendants.filterIsInstance<MaterialButton>().any { button ->
          button.isShown && (button.parent as View).alpha == 1f && button.isEnabled && button.text.toString() == it.getString(R.string.rules_btn_update)
        }
      }
      scenario.onActivity {
        assertFalse(dialog.hasRetryActionButton())
        assertFalse(dialog.root.descendants.filterIsInstance<RuleLoadingView>().single().isShown)
        val visibleText = dialog.root.descendants.filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
        assertTrue(visibleText.containsAll(listOf("48", "49")))
        dialog.dismissNow()
      }
      assertEquals(3, repository.calls.get())
    }
  }

  @Test
  fun dismissCancelsPendingVersionRequest() = withRepository { repository ->
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      val dialog = scenario.showCloudRules()
      repository.nextRequest()
      scenario.onActivity { dialog.dismissNow() }
      scenario.await { repository.cancellations.get() == 1 }
      assertEquals(1, repository.calls.get())
    }
  }

  @Test
  fun reopenedDialogWaitsForUpdateAndQueriesCurrentSource() = withRepository { repository ->
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      val dialog = scenario.showCloudRules()
      repository.nextRequest().complete(repository.plan)
      scenario.await { dialog.updateButton()?.isEnabled == true }
      scenario.onActivity {
        dialog.updateButton()!!.performClick()
        dialog.dismissNow()
      }
      val reopened = CloudRulesDialogFragment()
      scenario.onActivity { activity ->
        val parent = activity.supportFragmentManager.findFragmentByTag("cloud-rules-test")!!
        reopened.showNow(parent.childFragmentManager, "cloud-rules")
      }
      repository.updated.complete(49)
      repository.nextRequest().complete(
        repository.plan.copy(
          localVersion = 49,
          url = "https://other.invalid/archive",
          manifest = repository.plan.manifest.copy(dataVersion = 50)
        )
      )
      scenario.await {
        reopened.updateButton()?.isEnabled == true && !reopened.isLoadingShown() &&
          reopened.root.descendants.filterIsInstance<TextView>().filter { it.isShown }
            .map { it.text.toString() }.toList().containsAll(listOf("49", "50"))
      }
      assertEquals(2, repository.calls.get())
    }
  }

  private fun CloudRulesDialogFragment.updateButton(): MaterialButton? = root.descendants.filterIsInstance<MaterialButton>().singleOrNull {
    it.isShown && it.text.toString() == getString(R.string.rules_btn_update)
  }

  private fun ActivityScenario<TrackActivity>.showCloudRules(): CloudRulesDialogFragment {
    val dialog = CloudRulesDialogFragment()
    onActivity { activity ->
      val parent = Fragment()
      activity.supportFragmentManager.beginTransaction().add(parent, "cloud-rules-test").commitNow()
      dialog.showNow(parent.childFragmentManager, "cloud-rules")
    }
    return dialog
  }

  private fun CloudRulesDialogFragment.retryActionButton(): MaterialButton = root.descendants.filterIsInstance<MaterialButton>().single {
    it.text.toString() == getString(R.string.toast_cloud_rules_update_error)
  }

  private fun CloudRulesDialogFragment.hasRetryActionButton(): Boolean = root.descendants.filterIsInstance<MaterialButton>().any {
    it.isShown && it.text.toString() == getString(R.string.toast_cloud_rules_update_error)
  }

  private fun CloudRulesDialogFragment.isLoadingShown(): Boolean = root.descendants.filterIsInstance<RuleLoadingView>().single().isShown

  private fun <T : Activity> ActivityScenario<T>.await(condition: (T) -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (System.nanoTime() < deadline) {
      var matched = false
      // ActivityScenario waits for idle from the test thread. The animated loading
      // indicator may keep the queue busy until this test completes the request.
      InstrumentationRegistry.getInstrumentation().runOnMainSync {
        onActivity { matched = condition(it) }
      }
      if (matched) return
      Thread.sleep(25)
    }
    throw AssertionError("Cloud rules UI did not reach the expected state")
  }

  private fun withRepository(block: (PendingCloudRulesRepository) -> Unit) {
    val koin = GlobalContext.get()
    val original = koin.get<CloudRulesRepository>()
    val repository = PendingCloudRulesRepository(original)
    koin.declare<CloudRulesRepository>(repository)
    try {
      block(repository)
    } finally {
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      koin.declare<CloudRulesRepository>(original)
    }
  }

  private class PendingCloudRulesRepository(original: CloudRulesRepository) : CloudRulesRepository by original {
    val plan = CloudRulesUpdatePlan(48, "https://example.invalid/archive", RuleBundleManifest(5, 49, "", "", "", 1, emptyMap(), emptyMap()))
    val updated = CompletableDeferred<Int>()

    override suspend fun update(plan: CloudRulesUpdatePlan): Int {
      assertEquals(this.plan, plan)
      return updated.await()
    }

    val calls = AtomicInteger()
    val cancellations = AtomicInteger()
    private val requests = Channel<CompletableDeferred<CloudRulesUpdatePlan?>>(Channel.UNLIMITED)

    override suspend fun getLocalVersion(): Int = 48

    override suspend fun getVersionInfo(): CloudRulesUpdatePlan? {
      calls.incrementAndGet()
      val result = CompletableDeferred<CloudRulesUpdatePlan?>()
      requests.send(result)
      return runCatching {
        result.await()
      }.getOrElse { e ->
        if (e !is CancellationException) throw e
        cancellations.incrementAndGet()
        throw e
      }
    }

    fun nextRequest(): CompletableDeferred<CloudRulesUpdatePlan?> = runBlocking {
      withTimeout(5_000) { requests.receive() }
    }
  }
}
