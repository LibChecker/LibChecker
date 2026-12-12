package com.absinthe.libchecker.appfunctions

import android.view.View
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.rules.RuleCatalog

internal class InvalidAppFunctionDependency(val detail: DetailViewModel, val snapshots: LocalSnapshotRepository, val view: View)

internal fun invalidAppFunctionRules() = RulesRepository

internal class ValidAppFunctionDependency(val catalog: RuleCatalog, val item: LCItem, val feature: VersionedFeature)
