package com.absinthe.libchecker.domain.statistics.reference.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.databinding.ActivityLibReferenceBinding
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.recent.RecentVisit
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.ruleChanges
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel.Query
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel.State
import com.absinthe.libchecker.ui.adapter.AppAdapter
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.navigation.launchDetailPage
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import com.absinthe.libchecker.view.app.installAppbarBlur
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import me.zhanghai.android.fastscroll.FastScrollerBuilder
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import rikka.widget.borderview.BorderView

const val EXTRA_REF_NAME = "REF_NAME"
const val EXTRA_REF_LABEL = "REF_LABEL"
const val EXTRA_REF_TYPE = "REF_TYPE"
const val EXTRA_REF_LIST = "REF_LIST"

class LibReferenceActivity : BaseActivity<ActivityLibReferenceBinding>() {

  override fun inflateBinding(inflater: LayoutInflater) = ActivityLibReferenceBinding.inflate(inflater)

  private var blurContainer: BlurCoordinatorLayout? = null
  private val adapter = AppAdapter()
  private val viewModel: LibReferenceAppsViewModel by viewModel()
  private val ruleSettings: RuleSettingsRepository by inject()
  private val recentVisitsViewModel: RecentVisitsViewModel by viewModel()
  private var recordVisit = true
  private var replacementExtras: Bundle? = null
  private var displayed: State.Ready? = null
  internal val displayedAppCount get() = displayed?.apps?.items?.size
  private var actionBarIconJob: Job? = null
  private var isUnmarkedNativeLibrary = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    recordVisit = savedInstanceState?.getBoolean(RECORD_VISIT) ?: true
    replacementExtras = savedInstanceState?.getBundle(REPLACEMENT_EXTRAS)
    replacementExtras?.let { setIntent(Intent(intent).replaceExtras(it)) }
    initView()
    // Rows contain localized ABI descriptions. Rebuild them after a language change.
    val retained = viewModel.uiState.value?.query?.takeIf {
      savedInstanceState?.getString(ROW_LOCALES) == resources.configuration.locales.toLanguageTags()
    }
    val query = retained ?: openReference() ?: return
    updateActionBar(query)
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.uiState.collect { state ->
          when (state) {
            null -> Unit

            is State.Loading -> showLoading()

            is State.Ready -> display(state)

            is State.Failed -> {
              showToast(R.string.package_list_load_failed)
              finish()
            }
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    recordVisit = true
    setIntent(intent)
    replacementExtras = intent.extras
    // The sheets describe the library this intent replaces.
    (supportFragmentManager.findFragmentByTag(COMPANIONS_TAG) as? DialogFragment)?.dismissAllowingStateLoss()
    showLoading()
    openReference()?.let(::updateActionBar)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(ROW_LOCALES, resources.configuration.locales.toLanguageTags())
    outState.putBoolean(RECORD_VISIT, recordVisit)
    outState.putBundle(REPLACEMENT_EXTRAS, replacementExtras)
  }

  override fun onBlurDesignChanged(enabled: Boolean) {
    blurContainer?.setBlurEnabled(enabled)
  }

  override fun onCreateOptionsMenu(menu: Menu): Boolean {
    menuInflater.inflate(R.menu.lib_reference_apps_menu, menu)
    return super.onCreateOptionsMenu(menu)
  }

  override fun onPrepareOptionsMenu(menu: Menu): Boolean {
    menu.findItem(R.id.related_components)?.isVisible = isUnmarkedNativeLibrary && displayed?.native?.membership?.canInspect == true
    return super.onPrepareOptionsMenu(menu)
  }

  override fun onOptionsItemSelected(item: MenuItem): Boolean {
    if (item.itemId == android.R.id.home) {
      finish()
    } else if (item.itemId == R.id.related_components) {
      showCompanions()
      return true
    }
    return super.onOptionsItemSelected(item)
  }

  private fun openReference(): Query? {
    val name = intent.getStringExtra(EXTRA_REF_NAME)
    if (name == null) {
      finish()
      return null
    }
    return Query(
      name,
      intent.getIntExtra(EXTRA_REF_TYPE, NATIVE),
      intent.getStringExtra(EXTRA_REF_LABEL),
      intent.getStringArrayExtra(EXTRA_REF_LIST)?.toList()
    ).also(viewModel::open)
  }

  private fun updateActionBar(query: Query) {
    supportActionBar?.apply {
      title = query.label ?: getString(R.string.tab_lib_reference_statistics)
      subtitle = query.name
    }
    actionBarIconJob?.cancel()
    supportActionBar?.setIcon(null)
    isUnmarkedNativeLibrary = false
    invalidateOptionsMenu()
    actionBarIconJob = lifecycleScope.launch {
      ruleSettings.ruleChanges.collectLatest {
        val header = viewModel.header(query)
        val icon = AppCompatResources.getDrawable(this@LibReferenceActivity, header.icon)
        supportActionBar?.setIcon(icon?.boundedReferenceIcon(24.dp))
        isUnmarkedNativeLibrary = header.unmarked
        if (!header.unmarked) {
          (supportFragmentManager.findFragmentByTag(COMPANIONS_TAG) as? DialogFragment)?.dismissAllowingStateLoss()
        }
        invalidateOptionsMenu()
      }
    }
  }

  private fun initView() {
    setSupportActionBar(binding.toolbar)
    binding.apply {
      supportActionBar?.setDisplayHomeAsUpEnabled(true)
      blurContainer = binding.container.installAppbarBlur(R.id.vf_container, appearanceSettings.isBlurDesign)
      appbar.setLiftOnScrollTargetView(list)
      (appbar.parent as ViewGroup).bringChildToFront(appbar)

      list.apply {
        adapter = this@LibReferenceActivity.adapter
        applySystemBarsPadding(top = true, bottom = true)
        borderVisibilityChangedListener =
          BorderView.OnBorderVisibilityChangedListener { top: Boolean, _: Boolean, _: Boolean, _: Boolean ->
            blurContainer?.setAppbarContentUnderlap(!top)
            if (blurContainer?.blurEnabled != true) {
              binding.appbar.isLifted = !top
            }
          }
        setHasFixedSize(true)
        FastScrollerBuilder(this).useMd2Style().build()
      }
      vfContainer.apply {
        setInAnimation(
          this@LibReferenceActivity,
          R.anim.anim_fade_in
        )
        setOutAnimation(
          this@LibReferenceActivity,
          R.anim.anim_fade_out
        )
        displayedChild = LOADING_VIEW_INDEX
        (appbar.parent as ViewGroup).bringChildToFront(appbar)
      }
      loading.loadingView.setRuleIconHighlightProvider()
    }

    adapter.setOnItemClickListener { _, view, position ->
      if (AntiShakeUtils.isInvalidClick(view)) {
        return@setOnItemClickListener
      }
      val state = displayed ?: return@setOnItemClickListener
      val item = adapter.getItem(position)
      val (name, type) = state.target(item.packageName)
      launchDetailPage(item = item, refName = name, refType = type)
    }
  }

  private fun display(state: State.Ready) {
    if (displayed === state) return
    displayed = state
    adapter.bind(state.rows, refreshItems = true)
    adapter.setList(state.apps.items)
    binding.vfContainer.displayedChild = LIST_VIEW_INDEX
    invalidateOptionsMenu()
    if (recordVisit) {
      val query = state.query
      recentVisitsViewModel.record(RecentVisit(query.name, query.type, query.label, query.packages))
      recordVisit = false
    }
  }

  private fun showCompanions() {
    val state = displayed ?: return
    if (supportFragmentManager.isStateSaved || supportFragmentManager.findFragmentByTag(COMPANIONS_TAG) != null) return
    NativeLibraryCompanionsBSDFragment.newInstance(state.query.name)
      .showNow(supportFragmentManager, COMPANIONS_TAG)
  }

  private fun showLoading() {
    displayed = null
    invalidateOptionsMenu()
    binding.vfContainer.displayedChild = LOADING_VIEW_INDEX
  }

  private companion object {
    const val ROW_LOCALES = "rowLocales"
    const val RECORD_VISIT = "recordVisit"
    const val REPLACEMENT_EXTRAS = "replacementExtras"
    const val COMPANIONS_TAG = "companions"
    const val LOADING_VIEW_INDEX = 0
    const val LIST_VIEW_INDEX = 1
  }
}
