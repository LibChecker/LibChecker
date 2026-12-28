package com.absinthe.libchecker

import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

internal object LoopbackOnly : ProxySelector() {
  override fun select(uri: URI): List<Proxy> {
    if (uri.host !in setOf("127.0.0.1", "localhost", "[::1]")) {
      throw AssertionError("Unexpected network request to ${uri.scheme}://${uri.host}")
    }
    return listOf(Proxy.NO_PROXY)
  }

  override fun connectFailed(uri: URI, address: SocketAddress, failure: IOException) = Unit
}
