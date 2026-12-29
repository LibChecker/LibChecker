package com.absinthe.libchecker.fixtures

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The input and exact D8 regeneration command are in test/resources/dex/Calls.java. */
internal fun callsDex() = checkNotNull(TestClass::class.java.getResourceAsStream("/dex/calls.dex.fixture")).use { it.readBytes() }

internal fun ByteArray.littleEndian(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)

internal fun ByteArray.stringOffset(index: Int): Int = littleEndian().run { getInt(getInt(60) + index * 4) }
