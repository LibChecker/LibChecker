/**
 * Copyright 2015 - 2016 KeepSafe Software, Inc.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.absinthe.libchecker.utils.elf;

import static com.absinthe.libchecker.annotation.ElfTypeKt.ET_NOT_ELF;
import static com.absinthe.libchecker.utils.elf.Elf.half;
import static com.absinthe.libchecker.utils.elf.Elf.unsignedInt;

import com.absinthe.libchecker.utils.elf.source.DataSource;
import com.absinthe.libchecker.utils.elf.source.FileChannelDataSource;
import com.absinthe.libchecker.utils.elf.source.InputStreamDataSource;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import timber.log.Timber;

public final class ElfParser implements Closeable {
  private final DataSource source;
  private final Runnable checkCancellation;
  private Elf.Header header;

  public ElfParser(File file) throws IOException {
    this(file, () -> {});
  }

  public ElfParser(File file, Runnable checkCancellation) throws IOException {
    this.checkCancellation = checkCancellation;
    checkCancellation.run();
    if (file == null || !file.exists()) throw new IllegalArgumentException("File is null or does not exist");
    source = new FileChannelDataSource(new FileInputStream(file).getChannel());
  }

  public ElfParser(InputStream input) throws IOException {
    this(input, () -> {});
  }

  public ElfParser(InputStream input, Runnable checkCancellation) throws IOException {
    this.checkCancellation = checkCancellation;
    source = new InputStreamDataSource(input, checkCancellation);
  }

  // Borrow the same entry bytes as kapk. No second inflation or stream buffer.
  ElfParser(byte[] bytes, Runnable checkCancellation) {
    this.checkCancellation = checkCancellation;
    source = new DataSource() {
      final ByteBuffer data = ByteBuffer.wrap(bytes);

      @Override
      public ByteBuffer read(long offset, int length) throws IOException {
        checkCancellation.run();
        if (offset < 0 || length < 0 || offset > bytes.length - length) throw new EOFException();
        data.position((int) offset);
        return data.order(order);
      }

      @Override public void close() {}
    };
  }

  public Elf.Header parseHeader() throws IOException {
    if (header != null) return header;
    checkCancellation.run();
    source.setOrder(ByteOrder.LITTLE_ENDIAN);
    if (source.readInt(0) != 0x464c457f) throw new IOException("Invalid ELF magic");
    int elfClass = source.readByte(4);
    int encoding = source.readByte(5);
    checkCancellation.run();
    if (elfClass != Elf.Header.ELFCLASS32 && elfClass != Elf.Header.ELFCLASS64) {
      throw new IOException("Invalid ELF class: " + elfClass);
    }
    source.setOrder(encoding == Elf.Header.ELFDATA2MSB ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
    boolean wide = elfClass == Elf.Header.ELFCLASS64;
    header = new Elf.Header(source.read(0, wide ? 64 : 52), wide);
    return header;
  }

  public int getEType() {
    try {
      return parseHeader().type;
    } catch (IOException e) {
      Timber.d("IOException: %s", e.getMessage());
      return ET_NOT_ELF;
    }
  }

  // A record is borrowed until the next source read. Consume fields before following offsets.
  private ByteBuffer program(long index) throws IOException {
    return source.read(header.phoff + index * header.phentsize, header.wide ? 56 : 32);
  }

  private ByteBuffer section(long index) throws IOException {
    return source.read(header.shoff + index * header.shentsize, header.wide ? 64 : 40);
  }

  public int getMinPageSize() {
    try {
      parseHeader();
    } catch (IOException e) {
      return 0;
    }
    long minimum = Long.MAX_VALUE;
    for (int i = 0; i < header.phnum; i++) {
      checkCancellation.run();
      try {
        ByteBuffer entry = program(i);
        if (unsignedInt(entry, 0) == Elf.ProgramHeader.PT_LOAD) {
          minimum = Math.min(minimum, header.word(entry, header.wide ? 48 : 28));
        }
      } catch (IOException ignored) {
        // A damaged entry does not invalidate alignment evidence from other segments.
      }
    }
    return minimum == Long.MAX_VALUE ? -1 : (int) minimum;
  }

  public List<String> parseNeededDependencies() throws IOException {
    checkCancellation.run();
    parseHeader();
    // PN_XNUM stores the extended program count in section zero's sh_info.
    long count = header.phnum == 0xffff ? unsignedInt(section(0), header.wide ? 44 : 28) : header.phnum;
    long dynamic = 0;
    for (long i = 0; i < count; i++) {
      checkCancellation.run();
      ByteBuffer entry = program(i);
      if (unsignedInt(entry, 0) == Elf.ProgramHeader.PT_DYNAMIC) {
        dynamic = header.word(entry, header.wide ? 8 : 4);
        break;
      }
    }
    if (dynamic == 0) return Collections.emptyList();

    int stride = header.wide ? 16 : 8;
    long stringAddress = 0;
    boolean hasStrings = false;
    List<Long> needed = new ArrayList<>();
    for (long pos = dynamic; ; pos += stride) {
      checkCancellation.run();
      ByteBuffer entry = source.read(pos, stride);
      long tag = header.word(entry, 0);
      if (tag == Elf.DynamicStructure.DT_NULL) break;
      if (tag == Elf.DynamicStructure.DT_NEEDED) {
        needed.add(header.word(entry, stride / 2));
      } else if (tag == Elf.DynamicStructure.DT_STRTAB) {
        stringAddress = header.word(entry, stride / 2);
        hasStrings = true;
      }
    }
    if (needed.isEmpty()) return Collections.emptyList();
    if (!hasStrings) {
      Timber.w("String table offset not found while parsing ELF dependencies");
      return Collections.emptyList();
    }

    // DT_STRTAB is a virtual address. Keep the inclusive memsz range used by the old reader.
    for (long i = 0; i < count; i++) {
      checkCancellation.run();
      ByteBuffer entry = program(i);
      if (unsignedInt(entry, 0) != Elf.ProgramHeader.PT_LOAD) continue;
      long address = header.word(entry, header.wide ? 16 : 8);
      long size = header.word(entry, header.wide ? 40 : 20);
      if (stringAddress >= address && stringAddress <= address + size) {
        long base = header.word(entry, header.wide ? 8 : 4) + (stringAddress - address);
        List<String> names = new ArrayList<>(needed.size());
        for (long offset : needed) {
          checkCancellation.run();
          names.add(source.readString(base + offset));
        }
        return names;
      }
    }
    Timber.w("Could not map ELF string table to file offset");
    return Collections.emptyList();
  }

  public List<String> parseEntryPoints() throws IOException {
    parseHeader();
    for (int i = 0; i < header.shnum; i++) {
      checkCancellation.run();
      ByteBuffer entry = section(i);
      long type = unsignedInt(entry, 4);
      if (type != Elf.SectionHeader.SHT_SYMTAB && type != Elf.SectionHeader.SHT_DYNSYM) continue;

      int offsetField = header.wide ? 24 : 16;
      long symbols = header.word(entry, offsetField);
      long size = header.word(entry, header.wide ? 32 : 20);
      long stride = header.word(entry, header.wide ? 56 : 36);
      // Preserve Section32Header's historical half-word interpretation of sh_link.
      long link = header.wide ? unsignedInt(entry, 40) : half(entry, 24);
      long strings = header.word(section(link), offsetField);
      if (symbols == 0) return Collections.emptyList();
      return readExports(symbols, size / stride, stride, strings);
    }
    return Collections.emptyList();
  }

  private List<String> readExports(long base, long count, long stride, long strings) throws IOException {
    List<String> exports = new ArrayList<>();
    int info = header.wide ? 4 : 12;
    int recordSize = header.wide ? 24 : 16;
    for (long i = 0; i < count; i++) {
      checkCancellation.run();
      ByteBuffer symbol = source.read(base + i * stride, recordSize);
      if (symbol.get(symbol.position() + info) != (Elf.Symbol.STB_GLOBAL << 4 | Elf.Symbol.STT_FUNC)
          || half(symbol, info + 2) == Elf.SectionHeader.SHN_UNDEF) continue;
      long name = unsignedInt(symbol, 0);
      if (name == 0) continue;
      String text = source.readString(strings + name);
      if (text.startsWith("JNI_") || text.startsWith("Java_")) exports.add(text);
    }
    return exports;
  }

  public boolean isSymbolTableStripped() throws IOException {
    parseHeader();
    for (int i = 0; i < header.shnum; i++) {
      checkCancellation.run();
      if (unsignedInt(section(i), 4) == Elf.SectionHeader.SHT_SYMTAB) return false;
    }
    return true;
  }

  @Override
  public void close() throws IOException {
    source.close();
  }
}
