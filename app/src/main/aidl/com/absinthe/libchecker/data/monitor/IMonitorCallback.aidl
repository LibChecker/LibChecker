package com.absinthe.libchecker.data.monitor;

oneway interface IMonitorCallback {
  void onStatus(boolean running);
  void onTouch(int width, int height, int generation);
}
