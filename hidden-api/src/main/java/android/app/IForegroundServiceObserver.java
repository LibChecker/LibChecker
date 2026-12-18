package android.app;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

public interface IForegroundServiceObserver extends IInterface {
  void onForegroundStateChanged(IBinder serviceToken, String packageName, int userId,
      boolean isForeground) throws RemoteException;

  abstract class Stub extends Binder implements IForegroundServiceObserver {
    @Override
    public IBinder asBinder() {
      throw new UnsupportedOperationException();
    }
  }
}
