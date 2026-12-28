package com.absinthe.libchecker.data.monitor;

import android.app.PendingIntent;
import android.os.SharedMemory;
import android.os.UserHandle;
import android.view.SurfaceControl;
import com.absinthe.libchecker.data.monitor.IMonitorCallback;

interface IMonitor {
  void destroy() = 16777114;
  oneway void start(IMonitorCallback callback, IBinder host, in SharedMemory rules, in UserHandle[] profiles, in PendingIntent restart, int monitorPid) = 1;
  oneway void updateRules(in SharedMemory rules) = 2;
  oneway void configurationChanged() = 3;
  oneway void touch(in SurfaceControl layer, int generation) = 4;
  oneway void drag(int generation, float dx, float dy, float velocityX, float velocityY, boolean released) = 5;
  oneway void screenChanged() = 6;
  oneway void toggle(int generation, float bottomFraction) = 7;
  oneway void press(int generation, boolean down, boolean confirmed) = 8;
}
