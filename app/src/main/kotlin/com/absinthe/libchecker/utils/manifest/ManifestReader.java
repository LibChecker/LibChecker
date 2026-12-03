package com.absinthe.libchecker.utils.manifest;

import androidx.collection.ArrayMap;

import com.absinthe.libchecker.compat.IZipFile;
import com.absinthe.libchecker.compat.ZipFileCompat;

import org.apache.commons.io.IOUtils;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;

import pxb.android.Res_value;
import pxb.android.axml.AxmlReader;
import pxb.android.axml.AxmlVisitor;
import pxb.android.axml.NodeVisitor;
import timber.log.Timber;


public class ManifestReader {
  static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;
  private final ArrayMap<String, Object> properties = new ArrayMap<>();
  private final String[] demands;

  private ManifestReader(File apk, String[] demands) {
    this.demands = demands;
    acceptManifest(apk, () -> new ManifestTagVisitor(null));
  }

  private ManifestReader(byte[] bytes, String[] demands) {
    this.demands = demands;
    acceptManifest(bytes, () -> new ManifestTagVisitor(null));
  }

  public static Map<String, Object> getManifestProperties(byte[] bytes, String[] demands) throws IOException {
    return new ManifestReader(bytes, demands).properties;
  }

  public static Map<String, Object> getManifestProperties(File apk, String[] demands) throws IOException {
    return new ManifestReader(apk, demands).properties;
  }

  public static Map<String, String> getApkIdentity(byte[] bytes) throws IOException {
    if (bytes == null || bytes.length > MAX_MANIFEST_BYTES) {
      throw new IOException("Invalid manifest size");
    }
    BinaryXmlBoundsKt.validateBinaryXml(bytes);
    Map<String, String> identity = new ArrayMap<>();
    new AxmlReader(bytes).accept(new AxmlVisitor() {
      private boolean visitedRoot;

      @Override
      public NodeVisitor child(String ns, String name) {
        if (visitedRoot || ns != null || !"manifest".equals(name)) {
          throw new IllegalArgumentException("Invalid manifest root");
        }
        visitedRoot = true;
        return new NodeVisitor() {
          @Override
          public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
            boolean text = "package".equals(name) || "split".equals(name);
            boolean version = "versionCode".equals(name) || "versionCodeMajor".equals(name);
            if (!text && !version) return;
            if (text ? ns != null : !"http://schemas.android.com/apk/res/android".equals(ns)) return;
            if (text ? value.type != Res_value.TYPE_STRING
                : value.type != Res_value.TYPE_INT_DEC && value.type != Res_value.TYPE_INT_HEX) {
              throw new IllegalArgumentException("Invalid APK identity attribute");
            }
            if (identity.put(name, value.toString()) != null) {
              throw new IllegalArgumentException("Duplicate APK identity attribute");
            }
          }
        };
      }
    });
    return identity;
  }

  public static byte[] getBytesFromInputStream(InputStream inputStream) {
    return getBytesFromInputStream(inputStream, -1);
  }

  public static byte[] getBytesFromInputStream(InputStream inputStream, long entrySize) {
    if (entrySize > MAX_MANIFEST_BYTES) return null;
    try {
      if (entrySize >= 0) {
        byte[] bytes = new byte[(int) entrySize];
        new DataInputStream(inputStream).readFully(bytes);
        return inputStream.read() == -1 ? bytes : null;
      }
      ByteArrayOutputStream bos = new ByteArrayOutputStream();
      if (IOUtils.copyLarge(inputStream, bos, 0, MAX_MANIFEST_BYTES) == MAX_MANIFEST_BYTES
          && inputStream.read() != -1) {
        throw new IOException("Manifest exceeds size limit");
      }
      return bos.toByteArray();
    } catch (Exception e) {
      Timber.w(e);
    }
    return null;
  }

  public static byte[] readManifest(File apk) {
    try (IZipFile zip = new ZipFileCompat(apk)) {
      ZipEntry entry = zip.getEntry("AndroidManifest.xml");
      if (entry == null || entry.getSize() > MAX_MANIFEST_BYTES) return null;
      try (InputStream input = zip.getInputStream(entry)) {
        return getBytesFromInputStream(input, entry.getSize());
      }
    } catch (Exception e) {
      Timber.w(e);
      return null;
    }
  }

  static void acceptManifest(File apk, Supplier<NodeVisitor> visitor) {
    acceptManifest(readManifest(apk), visitor);
  }

  static void acceptManifest(byte[] bytes, Supplier<NodeVisitor> visitor) {
    if (bytes == null || bytes.length > MAX_MANIFEST_BYTES) return;
    try {
      new AxmlReader(bytes).accept(new AxmlVisitor() {
        @Override
        public NodeVisitor child(String ns, String name) {
          return visitor.get();
        }
      });
    } catch (Exception e) {
      Timber.w(e);
    }
  }

  private boolean contains(String name) {
    for (String demand : demands) {
      if (demand.equals(name)) return true;
    }
    return false;
  }

  private class ManifestTagVisitor extends AttributeTagVisitor {
    public ManifestTagVisitor(NodeVisitor child) {
      super(child, true);
    }

    @Override
    public NodeVisitor child(String ns, String name) {
      NodeVisitor child = super.child(ns, name);
      return switch (name) {
        case "application" -> new AttributeTagVisitor(child, true);
        case "uses-sdk" -> new AttributeTagVisitor(child, false);
        case "overlay" -> {
          properties.put("overlay", true);
          yield new AttributeTagVisitor(child, false);
        }
        default -> child;
      };
    }
  }

  private class AttributeTagVisitor extends NodeVisitor {
    private final boolean writeOnAttribute;
    private String name;
    private Object value;

    public AttributeTagVisitor(NodeVisitor child, boolean writeOnAttribute) {
      super(child);
      this.writeOnAttribute = writeOnAttribute;
    }

    @Override
    public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
      if (contains(name)) {
        this.name = name;
        this.value = value.type == Res_value.TYPE_REFERENCE ? value.data : value.toString();
        if (writeOnAttribute && name != null && value.type != Res_value.TYPE_NULL) {
          properties.put(name, this.value);
        }
      }
      super.attr(ns, name, resourceId, raw, value);
    }

    @Override
    public void end() {
      if (name != null && value != null) {
        properties.put(name, value);
      }
      super.end();
    }
  }
}
