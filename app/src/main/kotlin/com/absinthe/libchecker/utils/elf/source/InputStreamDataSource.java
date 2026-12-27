package com.absinthe.libchecker.utils.elf.source;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Inflate only as far as requested, retaining earlier bytes for random access. */
public final class InputStreamDataSource extends DataSource {
  static final int MAX_IN_MEMORY_BYTES = 1024 * 1024;
  private static final int BLOCK_SIZE = 4096;

  private final InputStream input;
  private final Runnable checkCancellation;
  private ByteBuffer buffer;
  private int validLength;
  private boolean exhausted;
  private File overflowFile;
  private RandomAccessFile overflow;
  private FileChannelDataSource overflowReader;
  private ByteBuffer transfer;

  public InputStreamDataSource(InputStream input) throws IOException {
    this(input, () -> {});
  }

  public InputStreamDataSource(InputStream input, Runnable checkCancellation) throws IOException {
    this.input = input;
    this.checkCancellation = checkCancellation;
    buffer = ElfStreamFiles.readInitialBuffer(input, BLOCK_SIZE, checkCancellation);
    validLength = buffer.position();
    exhausted = validLength < BLOCK_SIZE;
    buffer.clear();
  }

  int bufferedInMemoryBytes() {
    return buffer == null ? 0 : buffer.capacity();
  }

  @Override
  public ByteBuffer read(long offset, int length) throws IOException {
    checkCancellation.run();
    if (offset < 0 || length < 0 || offset > Integer.MAX_VALUE - length) {
      throw new IOException("Requested stream range is invalid.");
    }
    int end = (int) offset + length;
    while (validLength < end && !exhausted) {
      checkCancellation.run();
      if (buffer != null && validLength == buffer.capacity()) {
        if (validLength == MAX_IN_MEMORY_BYTES) {
          spill();
        } else {
          buffer = ByteBuffer.wrap(Arrays.copyOf(buffer.array(), validLength * 2));
        }
      }
      if (buffer == null) {
        appendToFile();
      } else {
        int lengthToRead = Math.min(8192, Math.min(end, buffer.capacity()) - validLength);
        validLength += readChunk(buffer.array(), validLength, lengthToRead);
      }
    }
    if (validLength < end) throw new IOException("Attempt to read past end of stream.");
    if (buffer == null) {
      overflowReader.setOrder(order);
      return overflowReader.read(offset, length);
    }
    buffer.position((int) offset);
    return buffer.order(order);
  }

  private int readChunk(byte[] target, int start, int length) throws IOException {
    int count = input.read(target, start, length);
    if (count > 0) return count;
    if (count == 0) {
      int value = input.read();
      if (value != -1) {
        target[start] = (byte) value;
        return 1;
      }
    }
    exhausted = true;
    return 0;
  }

  private void spill() throws IOException {
    transfer = ByteBuffer.allocate(BLOCK_SIZE);
    overflowFile = File.createTempFile("libchecker-elf-", ".bin");
    overflow = ElfStreamFiles.spill(overflowFile, buffer, validLength, checkCancellation);
    overflowReader = new FileChannelDataSource(overflow.getChannel());
    buffer = null;
  }

  private void appendToFile() throws IOException {
    transfer.clear();
    transfer.limit(readChunk(transfer.array(), 0, Math.min(BLOCK_SIZE, Integer.MAX_VALUE - validLength)));
    while (transfer.hasRemaining()) {
      int written = overflow.getChannel().write(transfer, validLength);
      if (written <= 0) throw new IOException("Failed to extend ELF backing file");
      validLength += written;
    }
  }

  @Override
  public void close() throws IOException {
    ElfStreamFiles.closeFiles(input, overflow, overflowFile);
  }
}
