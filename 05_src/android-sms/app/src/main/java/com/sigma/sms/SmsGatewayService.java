package com.sigma.sms;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.SmsManager;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 문자 발송 서비스. 상단 알림을 띄운 채 계속 실행되며 몇 초마다 학원 서버와 동기화한다: 지난번에 보낸 결과를 전달하고, 보낼 문자를 받아 이 휴대폰으로
 * 한 건씩 보낸다(휴대폰 요금제 사용). 학원 설정에서 이 휴대폰의 연결을 해제하면 서버가 401을 돌려주고 서비스가 멈춘다.
 */
public class SmsGatewayService extends Service {

  static final String ACTION_STOP = "com.sigma.sms.STOP";
  private static final String ACTION_SENT = "com.sigma.sms.SENT";
  private static final String CHANNEL = "sms_gateway";
  private static final int NOTIFICATION_ID = 1;
  /** 통신사 스팸 차단을 피하려고 문자 사이에 두는 간격 */
  private static final long GAP_MS = 1500;
  private static final long RETRY_MS = 20_000;

  /**
   * 모뎀·통신망의 일시적인 오류(예: 코드 113 RIL 내부 오류)면 잠시 뒤 다시 보낸다. 같은 번호·문구가 몇 초 뒤에는 정상 발송되는 경우가 많다.
   * 결과를 받지 못한 경우(60초 초과)는 이미 나갔을 수 있어 다시 보내지 않는다(중복 방지).
   */
  private static final long[] RESEND_DELAYS_MS = {5_000, 15_000};

  /** 한 번 동기화에서 재시도에 쓰는 시간 상한. 넘으면 남은 문자는 재시도 없이 보낸다 (서버는 10분 지난 문자를 다시 나눠 준다) */
  private static final long RESEND_BUDGET_MS = 4 * 60_000;

  private static volatile boolean alive;

  private final Map<String, Part> parts = new ConcurrentHashMap<>();
  private final AtomicInteger requestCode = new AtomicInteger(1);
  private HandlerThread thread;
  private Handler handler;
  private PowerManager.WakeLock wakeLock;
  private Prefs prefs;

  /** 여러 조각으로 나뉜 문자 한 건의 발송 결과 대기 */
  private static final class Part {
    final CountDownLatch latch;
    volatile int failCode;

    Part(CountDownLatch latch) {
      this.latch = latch;
    }
  }

  static boolean isAlive() {
    return alive;
  }

  static void start(Context context) {
    new Prefs(context).setRunning(true);
    context.startForegroundService(new Intent(context, SmsGatewayService.class));
  }

  static void stop(Context context) {
    new Prefs(context).setRunning(false);
    context.startService(new Intent(context, SmsGatewayService.class).setAction(ACTION_STOP));
  }

  private final BroadcastReceiver sentReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          String key = intent.getStringExtra("key");
          Part part = key == null ? null : parts.get(key);
          if (part == null) return;
          if (getResultCode() != Activity.RESULT_OK) part.failCode = getResultCode();
          part.latch.countDown();
        }
      };

  @Override
  public void onCreate() {
    super.onCreate();
    prefs = new Prefs(this);
    NotificationManager nm = getSystemService(NotificationManager.class);
    nm.createNotificationChannel(
        new NotificationChannel(CHANNEL, "문자 발송", NotificationManager.IMPORTANCE_LOW));
    IntentFilter filter = new IntentFilter(ACTION_SENT);
    if (Build.VERSION.SDK_INT >= 33) {
      registerReceiver(sentReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
    } else {
      registerReceiver(sentReceiver, filter);
    }
    thread = new HandlerThread("sms-gateway");
    thread.start();
    handler = new Handler(thread.getLooper());
    // 화면이 꺼져도 동기화가 멈추지 않게 (충전기에 꽂아 두고 쓰는 것을 권장)
    wakeLock =
        getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sigma:sms-gateway");
    wakeLock.setReferenceCounted(false);
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent != null && ACTION_STOP.equals(intent.getAction())) {
      stopSelf();
      return START_NOT_STICKY;
    }
    Notification n = notification("서버와 연결하는 중…");
    if (Build.VERSION.SDK_INT >= 34) {
      startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
    } else {
      startForeground(NOTIFICATION_ID, n);
    }
    if (!prefs.paired()) {
      stopSelf();
      return START_NOT_STICKY;
    }
    if (!alive) {
      alive = true;
      wakeLock.acquire();
      handler.removeCallbacksAndMessages(null);
      handler.post(this::loop);
    }
    return START_STICKY;
  }

  @Override
  public void onDestroy() {
    alive = false;
    handler.removeCallbacksAndMessages(null);
    thread.quitSafely();
    unregisterReceiver(sentReceiver);
    if (wakeLock.isHeld()) wakeLock.release();
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  // ---------------------------------------------------------------- 동기화

  private void loop() {
    if (!alive) return;
    long next;
    try {
      next = syncOnce();
    } catch (Api.ApiException e) {
      if (e.revoked()) {
        prefs.clearPairing();
        prefs.setLastError(e.getMessage());
        notifyRevoked(e.getMessage());
        stopSelf();
        return;
      }
      prefs.setLastError(e.getMessage());
      update("오류: " + e.getMessage());
      next = RETRY_MS;
    } catch (Exception e) {
      prefs.setLastError("서버에 연결하지 못했습니다 (" + e.getClass().getSimpleName() + ")");
      update("서버 연결 대기 중 — 인터넷 연결을 확인하세요");
      next = RETRY_MS;
    }
    if (alive) handler.postDelayed(this::loop, next);
  }

  /** @return 다음 동기화까지 기다릴 시간(ms) */
  private long syncOnce() throws Exception {
    JSONArray results = prefs.pending();
    JSONObject body = new JSONObject();
    Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    if (battery != null) {
      int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
      int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
      if (level >= 0) body.put("battery", level * 100 / Math.max(scale, 1));
      body.put("charging", battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
    }
    body.put("appVersion", BuildInfo.versionName(this));
    if (!hasSmsPermission()) body.put("error", "문자 보내기 권한이 없습니다");
    body.put("results", results);

    JSONObject r = Api.post(prefs.server(), "/api/v1/sms-device/sync", prefs.token(), body);
    prefs.removePending(results);
    prefs.setSynced(
        r.optString("academyName"),
        r.optString("deviceName"),
        r.optString("route"),
        r.optInt("sentToday"),
        r.optInt("dailyLimit"));

    JSONArray jobs = r.optJSONArray("jobs");
    int count = jobs == null ? 0 : jobs.length();
    long batchStart = SystemClock.elapsedRealtime();
    for (int i = 0; i < count && alive; i++) {
      JSONObject job = jobs.getJSONObject(i);
      String id = job.getString("id");
      if (prefs.doneResult(id) != null) {
        // 이미 보낸 문자 (결과 전달 전에 앱이 꺼졌던 경우): 다시 보내지 않고 결과만 다시 전달
        JSONObject done = prefs.doneResult(id);
        prefs.recordResult(id, done.optBoolean("ok"), done.optString("error", null));
        continue;
      }
      update("문자 보내는 중 " + (i + 1) + "/" + count);
      String phone = job.getString("phone");
      String text = job.optString("text", "");
      Result result = send(phone, text);
      // 일시적인 오류면 잠시 뒤 다시 보낸다 (최대 2번)
      for (int attempt = 0;
          result.retryable
              && attempt < RESEND_DELAYS_MS.length
              && alive
              && SystemClock.elapsedRealtime() - batchStart < RESEND_BUDGET_MS;
          attempt++) {
        update("문자 다시 보내는 중 " + (i + 1) + "/" + count + " (" + (attempt + 2) + "번째 시도)");
        Thread.sleep(RESEND_DELAYS_MS[attempt]);
        result = send(phone, text);
        if (result.error == null) {
          result = new Result(null, false, attempt + 2);
        } else {
          result = new Result(result.error + " · " + (attempt + 2) + "번 시도", result.retryable, attempt + 2);
        }
      }
      prefs.recordResult(id, result.error == null, result.error);
      if (i < count - 1) Thread.sleep(GAP_MS);
    }
    update(statusText());
    // 방금 보낸 결과가 있으면 바로 전달하고 다음 문자를 받는다
    return count > 0 ? 500 : r.optInt("pollSeconds", 15) * 1000L;
  }

  /** 한 번 보낸 결과. error가 null이면 성공, retryable이면 잠시 뒤 다시 보내 볼 만한 오류 */
  private static final class Result {
    final String error;
    final boolean retryable;
    final int attempts;

    Result(String error, boolean retryable, int attempts) {
      this.error = error;
      this.retryable = retryable;
      this.attempts = attempts;
    }

    static Result ok() {
      return new Result(null, false, 1);
    }

    static Result fail(String error) {
      return new Result(error, false, 1);
    }
  }

  /** 모뎀·통신망이 잠깐 불안정해서 생기는 오류 (다시 보내면 대개 성공) */
  static boolean transientCode(int code) {
    switch (code) {
      case SmsManager.RESULT_ERROR_GENERIC_FAILURE:
      case SmsManager.RESULT_ERROR_NO_SERVICE:
      case SmsManager.RESULT_SMS_SEND_RETRY_FAILED:
      case SmsManager.RESULT_RIL_RADIO_NOT_AVAILABLE:
      case SmsManager.RESULT_RIL_SMS_SEND_FAIL_RETRY:
      case SmsManager.RESULT_RIL_INVALID_STATE:
      case SmsManager.RESULT_RIL_NO_MEMORY:
      case SmsManager.RESULT_RIL_REQUEST_RATE_LIMITED:
      case SmsManager.RESULT_RIL_SYSTEM_ERR:
      case SmsManager.RESULT_RIL_MODEM_ERR:
      case SmsManager.RESULT_RIL_NETWORK_ERR:
      case SmsManager.RESULT_RIL_INTERNAL_ERR:
      case SmsManager.RESULT_RIL_INVALID_MODEM_STATE:
      case SmsManager.RESULT_RIL_NETWORK_NOT_READY:
      case SmsManager.RESULT_RIL_NO_RESOURCES:
        return true;
      default:
        return false;
    }
  }

  private Result send(String phone, String text) throws InterruptedException {
    if (!hasSmsPermission()) return Result.fail("문자 보내기 권한이 없습니다");
    if (!phone.matches("0\\d{8,10}")) return Result.fail("전화번호 형식이 올바르지 않습니다");
    if (text.isEmpty()) return Result.fail("보낼 내용이 없습니다");
    SmsManager sms =
        Build.VERSION.SDK_INT >= 31 ? getSystemService(SmsManager.class) : SmsManager.getDefault();
    ArrayList<String> pieces = sms.divideMessage(text);
    String key = "k" + requestCode.incrementAndGet();
    Part part = new Part(new CountDownLatch(pieces.size()));
    parts.put(key, part);
    ArrayList<PendingIntent> sent = new ArrayList<>();
    for (int i = 0; i < pieces.size(); i++) {
      Intent intent = new Intent(ACTION_SENT).setPackage(getPackageName()).putExtra("key", key);
      sent.add(
          PendingIntent.getBroadcast(
              this,
              requestCode.incrementAndGet(),
              intent,
              PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
    }
    try {
      if (pieces.size() == 1) {
        sms.sendTextMessage(phone, null, text, sent.get(0), null);
      } else {
        sms.sendMultipartTextMessage(phone, null, pieces, sent, null);
      }
      if (!part.latch.await(60, TimeUnit.SECONDS)) {
        return Result.fail("60초 안에 발송 결과를 받지 못했습니다");
      }
      if (part.failCode == 0) return Result.ok();
      return new Result(failReason(part.failCode), transientCode(part.failCode), 1);
    } catch (RuntimeException e) {
      return Result.fail("발송 오류: " + e.getClass().getSimpleName());
    } finally {
      parts.remove(key);
    }
  }

  private static String failReason(int code) {
    switch (code) {
      case SmsManager.RESULT_ERROR_NO_SERVICE:
        return "통신 서비스 지역이 아닙니다";
      case SmsManager.RESULT_ERROR_RADIO_OFF:
        return "비행기 모드이거나 통신이 꺼져 있습니다";
      case SmsManager.RESULT_ERROR_NULL_PDU:
        return "문자를 만들지 못했습니다";
      case SmsManager.RESULT_ERROR_LIMIT_EXCEEDED:
        return "휴대폰의 문자 발송 한도를 넘었습니다";
      case SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED:
      case SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED:
        return "이 번호로는 보낼 수 없습니다";
      default:
        return "통신사 발송 실패 (코드 " + code + ")";
    }
  }

  private boolean hasSmsPermission() {
    return checkSelfPermission(android.Manifest.permission.SEND_SMS)
        == PackageManager.PERMISSION_GRANTED;
  }

  // ---------------------------------------------------------------- 알림

  private String statusText() {
    String route = prefs.route();
    String base = "오늘 " + prefs.sentToday() + "건 보냄 · 하루 한도 " + prefs.dailyLimit() + "건";
    return "DEVICE".equals(route) ? "대기 중 · " + base : "학원 설정이 '문자 대행사' 방식입니다 · " + base;
  }

  private void update(String text) {
    getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(text));
  }

  private Notification notification(String text) {
    PendingIntent open =
        PendingIntent.getActivity(
            this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    String academy = prefs == null ? "" : prefs.academy();
    return new Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(academy.isEmpty() ? "Sigma 문자 발송" : academy + " · 문자 발송")
        .setContentText(text)
        .setOngoing(true)
        .setContentIntent(open)
        .build();
  }

  private void notifyRevoked(String message) {
    PendingIntent open =
        PendingIntent.getActivity(
            this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    getSystemService(NotificationManager.class)
        .notify(
            2,
            new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("문자 발송 연결이 해제되었습니다")
                .setContentText(message)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
  }
}
