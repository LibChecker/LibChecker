package android.view;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(SurfaceControlViewHost.class)
public class SurfaceControlViewHostHidden {
  public void setView(View view, WindowManager.LayoutParams attrs) {
    throw new UnsupportedOperationException();
  }
}
