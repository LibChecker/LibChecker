package com.absinthe.libchecker.domain.app.detail.ui

import android.view.LayoutInflater
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.databinding.FragmentLibComponentBinding
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailFragmentManagerInstrumentedTest {

  @Test
  fun searchSkipsTabUnregisteredWhileFiltering() = runBlocking {
    val deliveries = mutableListOf<Pair<String, String?>>()
    withTimeout(10_000) {
      withContext(Dispatchers.Main) {
        val manager = DetailFragmentManager()
        val firstStarted = CompletableDeferred<Unit>()
        val resumeFilter = CompletableDeferred<Unit>()
        manager.register(
          0,
          FilterTab { query ->
            deliveries.add("first" to query)
            firstStarted.complete(Unit)
            resumeFilter.await()
          }
        )
        manager.register(1, FilterTab { deliveries.add("removed" to it) })
        manager.register(2, FilterTab { deliveries.add("last" to it) })

        manager.deliverFilterItems("provider", null, this)
        firstStarted.await()
        manager.unregister(1)
        resumeFilter.complete(Unit)
      }
    }
    assertEquals(listOf("first" to "provider", "last" to "provider"), deliveries)
  }

  private class FilterTab(
    private val onFilter: suspend (String?) -> Unit
  ) : BaseDetailFragment<FragmentLibComponentBinding>() {
    override val needShowLibDetailDialog = false
    override fun inflateBinding(inflater: LayoutInflater) = FragmentLibComponentBinding.inflate(inflater)
    override fun getRecyclerView() = binding.list
    override fun init() = Unit
    override suspend fun getItems(): List<LibStringItemChip> = emptyList()
    override fun onItemsAvailable(items: List<LibStringItemChip>) = Unit

    override suspend fun getFilterList(searchWords: String?, process: String?): List<LibStringItemChip>? {
      onFilter(searchWords)
      return null
    }
  }
}
