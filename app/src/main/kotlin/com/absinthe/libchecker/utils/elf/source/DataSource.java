package com.absinthe.libchecker.utils.elf.source;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** A single parser owns the source. A returned buffer is valid only until the next read. */
public abstract class DataSource implements Closeable {
  protected ByteOrder order = ByteOrder.LITTLE_ENDIAN;

  public final void setOrder(ByteOrder order) {
    this.order = order;
  }

  // The caller reads relative to position(), and must stay within the requested record.
  public abstract ByteBuffer read(long offset, int length) throws IOException;

  public final int readInt(long offset) throws IOException {
    return read(offset, 4).getInt();
  }

  public final long readLong(long offset) throws IOException {
    return read(offset, 8).getLong();
  }

  public final short readByte(long offset) throws IOException {
    return (short) (read(offset, 1).get() & 0xff);
  }

  public final String readString(long offset) throws IOException {
    StringBuilder result = new StringBuilder();
    int c;
    while ((c = readByte(offset++)) != 0) result.append((char) c);
    return result.toString();
  }
}
