package com.absinthe.libchecker.domain.statistics.chart.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.ViewGroup
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.databinding.ActivityChartBinding
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartViewModel
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.view.app.createCompatibleSwitch
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel

class ChartActivity :
  BaseActivity<ActivityChartBinding>(),
  MenuProvider {

  override fun inflateBinding(inflater: LayoutInflater) = ActivityChartBinding.inflate(inflater)
  private val viewModel: ChartViewModel by viewModel()
  private var detailItem: MenuItem? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    addMenuProvider(this, this, Lifecycle.State.CREATED)
    setSupportActionBar(binding.toolbar)
    (binding.root as ViewGroup).bringChildToFront(binding.appbar)
    supportActionBar?.setDisplayHomeAsUpEnabled(true)
    binding.toolbar.title = getString(R.string.tab_chart)
    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.detailAbiSwitchVisibility.collect {
          detailItem?.isVisible = it
        }
      }
    }
    lifecycleScope.launch {
      lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.detailAbiSwitch.collect(::syncDetailedAbiSwitch)
      }
    }

    if (savedInstanceState == null) {
      supportFragmentManager.beginTransaction()
        .replace(R.id.fragment_container, ChartFragment())
        .commit()
    }
  }

  override fun onOptionsItemSelected(item: MenuItem): Boolean {
    if (item.itemId == android.R.id.home) {
      onBackPressedDispatcher.onBackPressed()
    }
    return super.onOptionsItemSelected(item)
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.abi_chart_menu, menu)
    val item = menu.findItem(R.id.action_switch) ?: return
    val switch = createCompatibleSwitch(binding.toolbar.context).apply {
      id = R.id.switch_abi_chart
      setPaddingRelative(0, paddingTop, resources.getDimensionPixelSize(R.dimen.normal_padding), paddingBottom)
    }
    // Toolbar can reset the action view's visibility when rebuilding the menu.
    item.isVisible = viewModel.detailAbiSwitchVisibility.value
    item.actionView = switch
    detailItem = item

    switch.setOnCheckedChangeListener { button, isChecked ->
      viewModel.setDetailAbiSwitch(isChecked)
      button.text =
        if (isChecked) getString(R.string.chart_abi_detailed) else getString(R.string.chart_abi_concise)
    }
    syncDetailedAbiSwitch(viewModel.isDetailedAbiChart)
  }

  override fun onMenuItemSelected(menuItem: MenuItem) = false

  private fun syncDetailedAbiSwitch(isDetailedAbiChart: Boolean) {
    (detailItem?.actionView as? SwitchCompat)?.let {
      if (it.isChecked != isDetailedAbiChart) {
        it.isChecked = isDetailedAbiChart
      }
      it.text =
        if (isDetailedAbiChart) getString(R.string.chart_abi_detailed) else getString(R.string.chart_abi_concise)
    }
  }
}
