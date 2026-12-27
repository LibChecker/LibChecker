package com.absinthe.libchecker.utils.elf.source;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

public final class FileChannelDataSource extends DataSource {
  private final FileChannel channel;
  private final ByteBuffer window = ByteBuffer.allocate(4096);
  private long start = -1;

  public FileChannelDataSource(FileChannel channel) {
    this.channel = channel;
  }

  @Override
  public ByteBuffer read(long offset, int length) throws IOException {
    if (offset < 0 || length < 0 || length > window.capacity() || offset > Long.MAX_VALUE - length) {
      throw new EOFException();
    }
    if (start < 0 || offset < start || offset - start > window.limit() - length) {
      // Invalidate before I/O: a failed read must not make stale bytes visible on retry.
      start = -1;
      window.clear();
      while (window.position() < length) {
        if (channel.read(window, offset + window.position()) <= 0) throw new EOFException();
      }
      window.flip();
      start = offset;
    }
    window.position((int) (offset - start));
    return window.order(order);
  }

  @Override
  public void close() throws IOException {
    channel.close();
  }
}
