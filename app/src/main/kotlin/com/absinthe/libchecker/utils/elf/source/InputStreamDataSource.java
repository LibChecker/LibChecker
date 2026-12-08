package com.absinthe.libchecker.utils.elf.source;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Arrays;

public class InputStreamDataSource implements DataSource {
    private final InputStream inputStream;
    private final Runnable checkCancellation;
    private ByteBuffer buffer;
    private final ByteBuffer primitiveBuffer = ByteBuffer.allocate(8);
    private File overflowFile;
    private RandomAccessFile overflowAccessFile;
    private FileChannel overflowChannel;
    private byte[] transferBuffer;
    private ByteOrder order = ByteOrder.LITTLE_ENDIAN;
    private boolean allDataRead = false;
    private int validLength = 0;
    private static final int INITIAL_BUFFER_SIZE = 4096;
    static final int MAX_IN_MEMORY_BYTES = 1024 * 1024;

    int bufferedInMemoryBytes() {
        return buffer != null ? buffer.capacity() : 0;
    }

    public InputStreamDataSource(InputStream inputStream) throws IOException {
        this(inputStream, () -> {});
    }

    public InputStreamDataSource(InputStream inputStream, Runnable checkCancellation) throws IOException {
        this.checkCancellation = checkCancellation;
        this.inputStream = inputStream;
        this.buffer = ElfStreamFiles.readInitialBuffer(inputStream, INITIAL_BUFFER_SIZE, checkCancellation);
        validLength = buffer.position();
        allDataRead = validLength < INITIAL_BUFFER_SIZE;
        buffer.clear();
        buffer.order(order);
    }

    private void ensureAvailable(long offset, int length) throws IOException {
        checkCancellation.run();
        if (offset < 0 || length < 0 || offset > Integer.MAX_VALUE - length) {
            throw new IOException("Requested stream range is invalid.");
        }

        int requiredLength = (int) offset + length;
        if (requiredLength <= validLength) {
            return;
        }
        if (allDataRead) {
            throw new IOException("Attempt to read past end of stream.");
        }

        while (requiredLength > validLength && !allDataRead) {
            checkCancellation.run();
            if (overflowChannel != null) {
                readNextChunkToOverflow();
                continue;
            }
            if (validLength == buffer.capacity()) {
                if (validLength >= MAX_IN_MEMORY_BYTES) {
                    spillToOverflowFile();
                    readNextChunkToOverflow();
                    continue;
                }
                int nextCapacity;
                if (buffer.capacity() > Integer.MAX_VALUE / 2) {
                    nextCapacity = Math.min(MAX_IN_MEMORY_BYTES, requiredLength);
                } else {
                    nextCapacity = Math.min(MAX_IN_MEMORY_BYTES, Math.min(requiredLength, buffer.capacity() * 2));
                }
                byte[] expanded = Arrays.copyOf(buffer.array(), nextCapacity);
                this.buffer = ByteBuffer.wrap(expanded);
                this.buffer.order(order);
            }

            int bytesRead = inputStream.read(
                    buffer.array(),
                    validLength,
                    Math.min(8192, buffer.capacity() - validLength)
            );
            if (bytesRead == -1) {
                allDataRead = true;
                continue;
            }
            if (bytesRead > 0) {
                validLength += bytesRead;
                continue;
            }

            int value = inputStream.read();
            if (value == -1) {
                allDataRead = true;
            } else {
                buffer.array()[validLength++] = (byte) value;
            }
        }

        if (requiredLength > validLength) {
            throw new IOException("Attempt to read past end of stream.");
        }
    }

    private void spillToOverflowFile() throws IOException {
        byte[] transfer = new byte[INITIAL_BUFFER_SIZE];
        File tempFile = File.createTempFile("libchecker-elf-", ".bin");
        RandomAccessFile file = ElfStreamFiles.spill(tempFile, buffer, validLength, checkCancellation);
        overflowFile = tempFile;
        overflowAccessFile = file;
        overflowChannel = file.getChannel();
        transferBuffer = transfer;
        buffer = null;
    }

    private void readNextChunkToOverflow() throws IOException {
        int bytesRead = inputStream.read(transferBuffer, 0, transferBuffer.length);
        if (bytesRead == -1) {
            allDataRead = true;
            return;
        }
        if (bytesRead == 0) {
            int value = inputStream.read();
            if (value == -1) {
                allDataRead = true;
                return;
            }
            transferBuffer[0] = (byte) value;
            bytesRead = 1;
        }
        ByteBuffer chunk = ByteBuffer.wrap(transferBuffer, 0, bytesRead);
        long writeOffset = validLength;
        while (chunk.hasRemaining()) {
            writeOffset += overflowChannel.write(chunk, writeOffset);
        }
        validLength += bytesRead;
    }

    private void readFromOverflow(ByteBuffer dst, long offset) throws IOException {
        long pos = offset;
        while (dst.hasRemaining()) {
            int n = overflowChannel.read(dst, pos);
            if (n < 0) {
                throw new IOException("Attempt to read past end of stream.");
            }
            pos += n;
        }
        dst.flip();
    }

    private ByteBuffer readPrimitiveBytes(long offset, int size) throws IOException {
        ensureAvailable(offset, size);
        if (buffer != null) {
            buffer.position((int) offset);
            return buffer;
        }
        primitiveBuffer.clear();
        primitiveBuffer.limit(size);
        primitiveBuffer.order(order);
        readFromOverflow(primitiveBuffer, offset);
        return primitiveBuffer;
    }

    @Override
    public void read(ByteBuffer dst, long offset) throws IOException {
        int remaining = dst.remaining();
        ensureAvailable(offset, remaining);
        if (buffer != null) {
            buffer.position((int) offset);
            ByteBuffer slice = buffer.slice();
            slice.limit(remaining);
            dst.put(slice);
            dst.flip();
        } else {
            readFromOverflow(dst, offset);
        }
    }

    @Override
    public void read(long offset, byte[] buf, int length) throws IOException {
        ensureAvailable(offset, length);
        if (buffer != null) {
            buffer.position((int) offset);
            buffer.get(buf, 0, length);
        } else {
            readFromOverflow(ByteBuffer.wrap(buf, 0, length), offset);
        }
    }

    @Override
    public long readWord(long offset) throws IOException {
        return readPrimitiveBytes(offset, 4).getInt() & 0xFFFFFFFFL;
    }

    @Override
    public int readHalf(long offset) throws IOException {
        return readPrimitiveBytes(offset, 2).getShort() & 0xFFFF;
    }

    @Override
    public long readLong(long offset) throws IOException {
        return readPrimitiveBytes(offset, 8).getLong();
    }

    @Override
    public int readInt(long offset) throws IOException {
        return readPrimitiveBytes(offset, 4).getInt();
    }

    @Override
    public short readByte(long offset) throws IOException {
        return (short) (readPrimitiveBytes(offset, 1).get() & 0xFF);
    }

    @Override
    public String readString(long offset) throws IOException {
        StringBuilder sb = new StringBuilder();
        short c;
        long currentOffset = offset;
        while (true) {
            ensureAvailable(currentOffset, 1);
            c = readByte(currentOffset++);
            if (c == 0) {
                break;
            }
            sb.append((char) c);
        }
        return sb.toString();
    }

    @Override
    public void position(long offset) throws IOException {
        ensureAvailable(offset, 1);
        if (buffer != null) {
            buffer.position((int) offset);
        } else {
            overflowChannel.position(offset);
        }
    }

    @Override
    public ByteOrder getOrder() {
        return order;
    }

    @Override
    public void setOrder(ByteOrder order) {
        this.order = order;
        if (this.buffer != null) {
            this.buffer.order(order);
        }
    }

    @Override
    public void close() throws IOException {
        ElfStreamFiles.closeFiles(inputStream, overflowAccessFile, overflowFile);
    }
}
