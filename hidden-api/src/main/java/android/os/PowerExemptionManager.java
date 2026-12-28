package android.os;

public class PowerExemptionManager {
  public static final int REASON_OTHER = 1;

  public void addToTemporaryAllowList(String packageName, int reasonCode, String reason, long durationMs) {
    throw new UnsupportedOperationException();
  }
}
