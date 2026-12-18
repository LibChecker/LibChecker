package android.view;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(SurfaceControlViewHost.SurfacePackage.class)
public class SurfacePackageHidden {
  public SurfaceControl getSurfaceControl() {
    throw new UnsupportedOperationException();
  }
}
