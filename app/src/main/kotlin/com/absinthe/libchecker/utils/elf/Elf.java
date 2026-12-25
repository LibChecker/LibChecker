/**
 * Copyright 2015 - 2016 KeepSafe Software, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.absinthe.libchecker.utils.elf;

import java.nio.ByteBuffer;

/** Layout of the fields consumed by LibChecker. Offsets are relative to the current record. */
public final class Elf {
  private Elf() {}

  public static final class Header {
    public static final int ELFCLASS32 = 1;
    public static final int ELFCLASS64 = 2;
    public static final int ELFDATA2MSB = 2;

    final boolean wide;
    final int type;
    final long phoff;
    final long shoff;
    final int phentsize;
    final int phnum;
    final int shentsize;
    final int shnum;

    Header(ByteBuffer bytes, boolean wide) {
      this.wide = wide;
      type = half(bytes, 16);
      phoff = word(bytes, wide ? 32 : 28);
      shoff = word(bytes, wide ? 40 : 32);
      int sizes = wide ? 54 : 42;
      phentsize = half(bytes, sizes);
      phnum = half(bytes, sizes + 2);
      shentsize = half(bytes, sizes + 4);
      shnum = half(bytes, sizes + 6);
    }

    long word(ByteBuffer record, int offset) {
      return wide ? record.getLong(record.position() + offset) : unsignedInt(record, offset);
    }
  }

  static int half(ByteBuffer record, int offset) {
    return record.getShort(record.position() + offset) & 0xffff;
  }

  static long unsignedInt(ByteBuffer record, int offset) {
    return record.getInt(record.position() + offset) & 0xffffffffL;
  }

  static final class ProgramHeader {
    static final int PT_LOAD = 1;
    static final int PT_DYNAMIC = 2;
  }

  static final class SectionHeader {
    static final int SHT_SYMTAB = 2;
    static final int SHT_DYNSYM = 11;
    static final int SHN_UNDEF = 0;
  }

  static final class DynamicStructure {
    static final int DT_NULL = 0;
    static final int DT_NEEDED = 1;
    static final int DT_STRTAB = 5;
  }

  static final class Symbol {
    static final int STB_GLOBAL = 1;
    static final int STT_FUNC = 2;
  }
}
