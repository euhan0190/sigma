package com.sigma.sms;

import android.content.Context;
import android.content.pm.PackageManager;

final class BuildInfo {

  private BuildInfo() {}

  static String versionName(Context context) {
    try {
      return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
    } catch (PackageManager.NameNotFoundException e) {
      return "";
    }
  }
}
