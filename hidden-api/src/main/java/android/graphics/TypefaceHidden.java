package android.graphics;

import dev.rikka.tools.refine.RefineAs;
import java.util.Map;

@RefineAs(Typeface.class)
public class TypefaceHidden {
  public static Map<String, Typeface> getSystemFontMap() {
    throw new UnsupportedOperationException();
  }

  public static void loadPreinstalledSystemFontMap() {
    throw new UnsupportedOperationException();
  }
}
