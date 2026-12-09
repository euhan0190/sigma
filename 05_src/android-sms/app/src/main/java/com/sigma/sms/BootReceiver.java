package com.sigma.sms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 휴대폰을 다시 켜거나 앱을 업데이트하면, 문자 발송을 켜 두었던 경우 다시 시작한다 */
public class BootReceiver extends BroadcastReceiver {

  @Override
  public void onReceive(Context context, Intent intent) {
    String action = intent.getAction();
    if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
        && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
      return;
    }
    Prefs prefs = new Prefs(context);
    if (prefs.paired() && prefs.running()) {
      SmsGatewayService.start(context);
    }
  }
}
