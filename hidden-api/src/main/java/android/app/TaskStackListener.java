package android.app;

import android.os.RemoteException;

public abstract class TaskStackListener extends ITaskStackListener.Stub {
  public void onTaskStackChanged() throws RemoteException {}
  public void onTaskMovedToFront(ActivityManager.RunningTaskInfo taskInfo) throws RemoteException {}
  public void onTaskDescriptionChanged(ActivityManager.RunningTaskInfo taskInfo) throws RemoteException {}
  public void onTaskRemoved(int taskId) throws RemoteException {}
  public void onTaskFocusChanged(int taskId, boolean focused) {}
}
