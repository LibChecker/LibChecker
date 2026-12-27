package com.absinthe.libchecker.domain.statistics.chart.model

internal fun builtInDefinition(
  id: String = "builtin.abi",
  titleResource: StatisticTitleResource = StatisticTitleResource.ABI
) = StatisticDefinition(
  id = id,
  revision = 1,
  source = StatisticSource.BUILTIN,
  title = StatisticTitleSpec(resource = titleResource),
  icon = StatisticIconSpec(drawable = StatisticDrawableIcon.ABI),
  calculation = StatisticCalculationSpec(
    kind = StatisticCalculationKind.NATIVE,
    nativeOperator = StatisticNativeOperator.ABI
  )
)

internal fun targetSdkDefinition(
  matched: String = "Target SDK 35 or newer",
  unmatched: String = "Target SDK 34 or older"
) = StatisticDefinition(
  id = "official.target-sdk-35-plus",
  revision = 1,
  source = StatisticSource.OFFICIAL,
  title = StatisticTitleSpec(translations = mapOf("en" to "Target SDK 35+")),
  icon = StatisticIconSpec(asset = "icons/android-15.svg"),
  calculation = StatisticCalculationSpec(
    kind = StatisticCalculationKind.PREDICATE,
    predicate = StatisticPredicateSpec(
      evidence = StatisticEvidence.TARGET_SDK,
      operator = StatisticComparisonOperator.GREATER_THAN_OR_EQUAL,
      value = StatisticPredicateValue(integer = 35),
      matchedTitle = StatisticTitleSpec(translations = mapOf("en" to matched)),
      unmatchedTitle = StatisticTitleSpec(translations = mapOf("en" to unmatched))
    )
  )
)
