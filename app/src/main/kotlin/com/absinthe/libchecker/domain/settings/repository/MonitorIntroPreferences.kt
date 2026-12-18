package com.absinthe.libchecker.domain.settings.repository

import com.absinthe.libchecker.utils.SPDelegates

class MonitorIntroPreferences {
  var confirmed by SPDelegates("componentMonitorIntroConfirmed", false)
}
