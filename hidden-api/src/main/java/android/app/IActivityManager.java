package android.app;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;
import java.util.List;

public interface IActivityManager extends IInterface {
  List<ActivityManager.RunningAppProcessInfo> getRunningAppProcesses() throws RemoteException;

  List<ActivityManager.RunningServiceInfo> getServices(int maxNum, int flags) throws RemoteException;

  boolean registerForegroundServiceObserver(IForegroundServiceObserver observer) throws RemoteException;

  abstract class Stub extends Binder implements IActivityManager {
    public static IActivityManager asInterface(IBinder binder) {
      throw new UnsupportedOperationException();
    }
  }
}
