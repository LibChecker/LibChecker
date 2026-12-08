package com.absinthe.libchecker.utils.extensions

import kotlinx.coroutines.CancellationException

internal inline fun <R, T : R> Result<T>.getOrElseRecoverable(recover: (Exception) -> R): R = getOrElse { failure ->
  if (failure is CancellationException || failure !is Exception) throw failure
  recover(failure)
}
