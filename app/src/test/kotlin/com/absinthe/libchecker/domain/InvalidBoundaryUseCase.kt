package com.absinthe.libchecker.domain

import android.view.View
import com.absinthe.libchecker.data.InstallMarkerStore
import com.absinthe.libchecker.domain.home.ui.MainActivity

internal class InvalidBoundaryUseCase(val store: InstallMarkerStore, val activity: MainActivity)

internal fun invalidViewDependency(view: View) = view.id
