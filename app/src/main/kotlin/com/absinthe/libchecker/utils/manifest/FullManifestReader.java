package com.absinthe.libchecker.utils.manifest;

import androidx.collection.ArrayMap;


import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import pxb.android.Res_value;
import pxb.android.axml.NodeVisitor;


public class FullManifestReader {
  private static final String ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android";
  private final String[] demands;
  public final ArrayMap<String, Object> properties = new ArrayMap<>();
  public final ArrayList<String> permissionList = new ArrayList<>();
  public final ArrayList<Component> declaredServices = new ArrayList<>();
  public final ArrayList<Component> declaredActivities = new ArrayList<>();
  public final ArrayList<Component> declaredReceivers = new ArrayList<>();
  public final ArrayList<Component> declaredProviders = new ArrayList<>();
  public final ArrayMap<String, MetadataValue> metadata = new ArrayMap<>();

  public record MetadataValue(Res_value value, boolean resourceId) {}

  // Without a resource table the remote preview can display literals and identify resource IDs.
  public Map<String, Object> getPreviewMetadata() {
    Map<String, Object> result = new ArrayMap<>();
    for (Map.Entry<String, MetadataValue> entry : metadata.entrySet()) {
      Res_value value = entry.getValue().value();
      if (entry.getValue().resourceId()) {
        result.put(entry.getKey(), (long) value.data);
      } else if (value.type == Res_value.TYPE_REFERENCE) {
        result.put(entry.getKey(), value.data);
      } else {
        result.put(entry.getKey(), value.toString());
      }
    }
    return result;
  }

  public static class Component {
    public String name;
    public String process;
    public String targetActivity;
    public String authorities;
    public int icon;
    public Res_value enabled;
    public Res_value exported;
    public boolean hasIntentFilter;
    public ArrayMap<String, MetadataValue> metadata;
  }

  public List<String> getServices() { return names(declaredServices); }
  public List<String> getActivities() { return names(declaredActivities); }
  public List<String> getReceivers() { return names(declaredReceivers); }
  public List<String> getProviders() { return names(declaredProviders); }

  private static List<String> names(List<Component> components) {
    List<String> names = new ArrayList<>(components.size());
    for (Component component : components) names.add(component.name);
    return names;
  }

  private FullManifestReader() {
    this.demands = null;
  }

  public static FullManifestReader readChecked(File apk) throws IOException {
    FullManifestReader reader = new FullManifestReader();
    XmlInputKt.visitCheckedManifest(apk, reader.new ManifestTagVisitor(null));
    return reader;
  }

  public FullManifestReader(File apk, String[] demands) {
    this.demands = demands;
    ManifestReader.acceptManifest(apk, () -> new ManifestTagVisitor(null));
  }

  public FullManifestReader(byte[] bytes, String[] demands) {
    this.demands = demands;
    ManifestReader.acceptManifest(bytes, () -> new ManifestTagVisitor(null));
  }

  public static Map<String, Object> getManifestProperties(byte[] bytes, String[] demands) throws IOException {
    return new FullManifestReader(bytes, demands).properties;
  }

  public static Map<String, Object> getManifestProperties(File apk, String[] demands) throws IOException {
    return new FullManifestReader(apk, demands).properties;
  }

  private boolean contains(String name) {
    return true;
  }

  private class ManifestTagVisitor extends NodeVisitor {
    public String name = null;
    public Object value = null;

    public ManifestTagVisitor(NodeVisitor child) {
      super(child);
    }

    @Override
    public NodeVisitor child(String ns, String name) {
      NodeVisitor child = super.child(ns, name);
      return switch (name) {
        case "application" -> new ApplicationTagVisitor(child);
        case "uses-sdk" -> new UsesSdkTagVisitor(child);
        case "uses-permission" -> new PermissionVisitor(child);
        case "overlay" -> {
          properties.put("overlay", true);
          yield new OverlayTagVisitor(child);
        }
        default -> child;
      };
    }

    @Override
    public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
      if (contains(name)) {
        this.name = name;
        if (value.type == Res_value.TYPE_REFERENCE) {
          this.value = value.data;
        } else {
          this.value = value.toString();
        }

        if (name != null && value.type != Res_value.TYPE_NULL) {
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

    private class PermissionVisitor extends NodeVisitor {
      public String name = null;

      public PermissionVisitor(NodeVisitor child) {
        super(child);
      }

      @Override
      public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
        if ("name".equals(name) && value.type == Res_value.TYPE_STRING) {
          this.name = value.toString();
        }
        super.attr(ns, name, resourceId, raw, value);
      }

      @Override
      public void end() {
        if (name != null) {
          permissionList.add(name);
        }
        super.end();
      }
    }

    private class ApplicationTagVisitor extends NodeVisitor {
      public String name = null;
      public Object value = null;

      public ApplicationTagVisitor(NodeVisitor child) {
        super(child);
      }

      @Override
      public NodeVisitor child(String ns, String name) {
        NodeVisitor child = super.child(ns, name);
        return switch (name) {
          case "service" -> new ComponentTagVisitor(child, declaredServices);
          case "activity", "activity-alias" -> new ComponentTagVisitor(child, declaredActivities);
          case "receiver" -> new ComponentTagVisitor(child, declaredReceivers);
          case "provider" -> new ComponentTagVisitor(child, declaredProviders);
          case "meta-data" -> ns == null ? new MetadataTagVisitor(child, metadata) : child;
          default -> child;
        };
      }

      @Override
      public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
        if (contains(name)) {
          this.name = name;
          if (value.type == Res_value.TYPE_REFERENCE) {
            this.value = value.data;
          } else {
            this.value = value.toString();
          }

          if (name != null && value.type != Res_value.TYPE_NULL) {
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

    private class UsesSdkTagVisitor extends NodeVisitor {
      public String name = null;
      public Object value = null;

      public UsesSdkTagVisitor(NodeVisitor child) {
        super(child);
      }

      @Override
      public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
        if (contains(name)) {
          this.name = name;
          if (value.type == Res_value.TYPE_REFERENCE) {
            this.value = value.data;
          } else {
            this.value = value.toString();
          }
          if (this.name != null) {
            properties.put(this.name, this.value);
          }
        }
        super.attr(ns, name, resourceId, raw, value);
      }

      @Override
      public void end() {
//        if (name != null && value != null) {
//          properties.put(name, value);
//        }
        super.end();
      }
    }

    private class ComponentTagVisitor extends NodeVisitor {
      private final Component component = new Component();
      private final List<Component> components;

      public ComponentTagVisitor(NodeVisitor child, List<Component> components) {
        super(child);
        this.components = components;
      }

      @Override
      public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
        if ("name".equals(name) && value.type == Res_value.TYPE_STRING
            && (ns == null || ANDROID_NAMESPACE.equals(ns))) {
          component.name = value.toString();
        } else if (ANDROID_NAMESPACE.equals(ns)) {
          switch (name) {
            case "enabled" -> component.enabled = value;
            case "exported" -> component.exported = value;
            case "icon" -> { if (value.type == Res_value.TYPE_REFERENCE) component.icon = value.data; }
            case "process" -> { if (value.type == Res_value.TYPE_STRING) component.process = value.toString(); }
            case "targetActivity" -> { if (value.type == Res_value.TYPE_STRING) component.targetActivity = value.toString(); }
            case "authorities" -> { if (value.type == Res_value.TYPE_STRING) component.authorities = value.toString(); }
          }
        }
        super.attr(ns, name, resourceId, raw, value);
      }

      @Override
      public NodeVisitor child(String ns, String name) {
        NodeVisitor child = super.child(ns, name);
        if (ns != null) return child;
        if ("meta-data".equals(name)) {
          if (component.metadata == null) component.metadata = new ArrayMap<>();
          return new MetadataTagVisitor(child, component.metadata);
        }
        if (!"intent-filter".equals(name)) return child;
        // Android keeps actionless service filters but drops them on activities and receivers.
        if (components == declaredServices) component.hasIntentFilter = true;
        return new NodeVisitor(child) {
          @Override
          public NodeVisitor child(String ns, String name) {
            if (ns == null && "action".equals(name)) component.hasIntentFilter = true;
            return super.child(ns, name);
          }
        };
      }

      @Override
      public void end() {
        if (component.name != null) components.add(component);
        super.end();
      }
    }

    private class MetadataTagVisitor extends NodeVisitor {
      private final Map<String, MetadataValue> destination;
      private String name;
      private Res_value value;
      private Res_value resource;

      public MetadataTagVisitor(NodeVisitor child, Map<String, MetadataValue> destination) {
        super(child);
        this.destination = destination;
      }

      @Override
      public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
        if (ANDROID_NAMESPACE.equals(ns)) {
          switch (name) {
            case "name" -> { if (value.type == Res_value.TYPE_STRING) this.name = value.toString(); }
            case "resource" -> { if (value.type == Res_value.TYPE_REFERENCE && value.data != 0) resource = value; }
            case "value" -> this.value = value;
          }
        }
        super.attr(ns, name, resourceId, raw, value);
      }

      @Override
      public void end() {
        if (name != null) {
          if (resource != null) {
            destination.put(name, new MetadataValue(resource, true));
          } else if (value != null) {
            destination.put(name, new MetadataValue(value, false));
          }
        }
        super.end();
      }
    }

    private class OverlayTagVisitor extends NodeVisitor {
      public String name = null;
      public Object value = null;

      public OverlayTagVisitor(NodeVisitor child) {
        super(child);
      }

      @Override
      public void attr(String ns, String name, int resourceId, String raw, Res_value value) {
        if (contains(name)) {
          this.name = name;
          if (value.type == Res_value.TYPE_REFERENCE) {
            this.value = value.data;
          } else {
            this.value = value.toString();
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
}
