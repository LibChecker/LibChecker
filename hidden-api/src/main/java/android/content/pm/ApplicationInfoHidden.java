package android.content.pm;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(ApplicationInfo.class)
public class ApplicationInfoHidden {

  public static final int PRIVATE_FLAG_HIDDEN = 1;

  public String primaryCpuAbi;
  public int privateFlags;
  public String[] resourceDirs;
  // Added in Android 12 for overlays including fabricated resources.
  public String[] overlayPaths;
}
