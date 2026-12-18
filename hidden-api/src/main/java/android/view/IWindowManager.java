package android.view;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

public interface IWindowManager extends IInterface {
  float getCurrentAnimatorScale() throws RemoteException;
  boolean isKeyguardLocked() throws RemoteException;

  abstract class Stub extends Binder implements IWindowManager {
    public static IWindowManager asInterface(IBinder binder) {
      throw new UnsupportedOperationException();
    }
  }
}
