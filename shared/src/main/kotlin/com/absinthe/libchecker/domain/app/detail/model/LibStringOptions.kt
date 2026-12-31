package com.absinthe.libchecker.domain.app.detail.model

const val DISABLED = "DISABLED"
const val EXPORTED = "EXPORTED"

fun Int.isOptionEnabled(option: Int): Boolean {
  return (this and option) > 0
}
