package com.absinthe.libchecker.data.monitor;

import android.os.SharedMemory;

oneway interface IMonitorRules {
  void publish(in SharedMemory snapshot);
}
