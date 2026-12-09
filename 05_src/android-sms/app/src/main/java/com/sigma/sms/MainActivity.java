package com.sigma.sms;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * 첫 화면. 학원 서버와 연결(연결 키)하고, 문자 발송을 켜고 끄며, 출결 등록 화면을 연다. 문자 발송에 필요한 권한·배터리 설정도 여기서 점검한다.
 */
public class MainActivity extends Activity {

  private final Handler handler = new Handler(Looper.getMainLooper());
  private final ExecutorService io = Executors.newSingleThreadExecutor();
  private Prefs prefs;
  private LinearLayout content;
  private boolean busy;

  // 연결 전 입력값 (화면을 다시 그려도 유지)
  private String inputServer;
  private String inputKey = "";
  private String inputName = Build.MODEL;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    prefs = new Prefs(this);
    inputServer = prefs.server().isEmpty() ? getString(R.string.default_server) : prefs.server();

    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(16);
    content.setPadding(pad, dp(24), pad, dp(32));
    scroll.addView(content);
    setContentView(scroll);

    if (savedInstanceState == null
        && prefs.kioskOnStart()
        && !getIntent().getBooleanExtra("noKiosk", false)) {
      startActivity(new Intent(this, CheckinActivity.class));
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    render();
    tick();
  }

  @Override
  protected void onPause() {
    super.onPause();
    handler.removeCallbacksAndMessages(null);
  }

  @Override
  protected void onDestroy() {
    io.shutdownNow();
    super.onDestroy();
  }

  /** 상태(동기화 시각·오늘 보낸 수)가 바뀌므로 화면을 2초마다 다시 그린다 (입력 중에는 그리지 않는다) */
  private void tick() {
    handler.postDelayed(
        () -> {
          if (prefs.paired() && !busy) render();
          tick();
        },
        2000);
  }

  // ---------------------------------------------------------------- 화면

  private void render() {
    content.removeAllViews();

    TextView title = text("Sigma 문자·출결", 24, true, R.color.text);
    content.addView(title);
    TextView sub = text("v" + BuildInfo.versionName(this) + " · 학원 휴대폰·태블릿용", 13, false, R.color.muted);
    sub.setPadding(0, dp(2), 0, dp(16));
    content.addView(sub);

    content.addView(prefs.paired() ? smsCard() : pairCard());
    content.addView(checkinCard());
    content.addView(checksCard());
  }

  private View pairCard() {
    LinearLayout card = card("문자 발송 연결");
    card.addView(
        note("학원 설정 > 휴대폰 문자에서 [연결 키 발급]을 누르고, 화면에 나온 서버 주소와 연결 키를 입력하세요. 연결하면 학원 문자가 이 휴대폰의 요금제로 발송됩니다."));

    EditText server = input("서버 주소", inputServer, InputType.TYPE_TEXT_VARIATION_URI);
    server.addTextChangedListener(new Watcher(s -> inputServer = s));
    EditText key = input("연결 키 (예: K7P2-QX9D)", inputKey, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
    key.addTextChangedListener(new Watcher(s -> inputKey = s));
    EditText name = input("이 휴대폰 이름 (예: 원장실 휴대폰)", inputName, InputType.TYPE_CLASS_TEXT);
    name.addTextChangedListener(new Watcher(s -> inputName = s));
    card.addView(label("서버 주소"));
    card.addView(server);
    card.addView(label("연결 키"));
    card.addView(key);
    card.addView(label("휴대폰 이름"));
    card.addView(name);

    Button connect = button(busy ? "연결하는 중…" : "연결", true);
    connect.setEnabled(!busy);
    connect.setOnClickListener(v -> pair());
    card.addView(connect);
    if (!prefs.lastError().isEmpty()) card.addView(colored(prefs.lastError(), R.color.bad));
    return card;
  }

  private View smsCard() {
    LinearLayout card = card("문자 발송");
    boolean running = SmsGatewayService.isAlive();
    card.addView(row("학원", prefs.academy()));
    card.addView(row("휴대폰 이름", prefs.device()));
    card.addView(row("서버", prefs.server()));

    TextView state =
        colored(
            running ? "● 실행 중 — 학원 문자를 이 휴대폰으로 보냅니다" : "● 중지됨 — 문자를 보내지 않습니다",
            running ? R.color.good : R.color.bad);
    state.setTypeface(Typeface.DEFAULT_BOLD);
    state.setPadding(0, dp(10), 0, dp(4));
    card.addView(state);

    if (!prefs.route().isEmpty() && !"DEVICE".equals(prefs.route())) {
      card.addView(
          colored(
              "학원 설정의 문자 발송 방식이 '문자 대행사'로 되어 있어 새 문자는 오지 않습니다. 학원 설정 > 휴대폰 문자에서 '학원 휴대폰 앱'을 선택하세요.",
              R.color.warn));
    }
    card.addView(row("오늘 보낸 문자", prefs.sentToday() + "건 / 하루 한도 " + prefs.dailyLimit() + "건"));
    card.addView(row("마지막 동기화", ago(prefs.lastSyncAt())));
    if (!prefs.lastError().isEmpty()) card.addView(colored("최근 오류: " + prefs.lastError(), R.color.bad));

    Button toggle = button(running ? "문자 발송 중지" : "문자 발송 시작", !running);
    toggle.setOnClickListener(
        v -> {
          if (running) {
            SmsGatewayService.stop(this);
          } else {
            if (!hasPermission(Manifest.permission.SEND_SMS)) {
              requestSmsPermission();
              return;
            }
            SmsGatewayService.start(this);
          }
          handler.postDelayed(this::render, 400);
        });
    card.addView(toggle);

    Button unpair = button("연결 해제", false);
    unpair.setOnClickListener(v -> confirmUnpair());
    card.addView(unpair);
    return card;
  }

  private View checkinCard() {
    LinearLayout card = card("출결 등록");
    card.addView(
        note("학원 입구에 두고 학생이 번호를 눌러 등원·하원을 기록하는 화면입니다. 화면이 꺼지지 않고 전체 화면으로 열립니다. 처음 한 번 원장·실장 또는 키오스크 계정으로 로그인하세요."));
    Button open = button("출결 등록 화면 열기", true);
    open.setOnClickListener(
        v -> {
          if (!prefs.paired()) prefs.setServer(Api.normalizeServer(inputServer));
          startActivity(new Intent(this, CheckinActivity.class));
        });
    card.addView(open);
    CheckBox auto = new CheckBox(this);
    auto.setText("앱을 열면 바로 출결 등록 화면 열기");
    auto.setTextColor(color(R.color.text));
    auto.setChecked(prefs.kioskOnStart());
    auto.setOnCheckedChangeListener((b, checked) -> prefs.setKioskOnStart(checked));
    card.addView(auto);
    return card;
  }

  private View checksCard() {
    LinearLayout card = card("권한·설정 점검");
    boolean sms = hasPermission(Manifest.permission.SEND_SMS);
    boolean noti =
        Build.VERSION.SDK_INT < 33 || hasPermission(Manifest.permission.POST_NOTIFICATIONS);
    boolean battery =
        getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());

    card.addView(check("문자 보내기 권한", sms, "허용", v -> requestSmsPermission()));
    if (!sms && smsAsked()) {
      card.addView(
          colored(
              "권한 창이 뜨지 않거나 '제한된 설정' 안내가 나오면: [앱 설정 열기] → 오른쪽 위 ⋮ → '제한된 설정 허용' → 권한 → SMS → 허용",
              R.color.warn));
      Button settings = button("앱 설정 열기", false);
      settings.setOnClickListener(v -> openAppSettings());
      card.addView(settings);
    }
    card.addView(check("알림 표시 권한", noti, "허용", v -> requestPermissions()));
    card.addView(
        check(
            "배터리 최적화 제외 (꺼짐 방지)",
            battery,
            "설정",
            v -> {
              try {
                startActivity(
                    new Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
              } catch (RuntimeException e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
              }
            }));
    card.addView(
        note("삼성 휴대폰은 설정 > 배터리 > 백그라운드 사용 제한에서 이 앱을 '절전 예외 앱'에 추가하세요. 휴대폰은 충전기에 꽂아 두는 것을 권장합니다."));
    return card;
  }

  // ---------------------------------------------------------------- 동작

  private void pair() {
    String server = Api.normalizeServer(inputServer);
    String key = inputKey.trim();
    if (key.isEmpty()) {
      toast("연결 키를 입력하세요.");
      return;
    }
    busy = true;
    render();
    io.execute(
        () -> {
          String error = null;
          try {
            JSONObject body =
                new JSONObject()
                    .put("key", key)
                    .put("name", inputName.trim())
                    .put("model", Build.MANUFACTURER + " " + Build.MODEL)
                    .put("appVersion", BuildInfo.versionName(this));
            JSONObject r = Api.post(server, "/api/v1/sms-device/pair", null, body);
            prefs.setPaired(
                server, r.getString("token"), r.optString("academyName"), r.optString("deviceName"));
          } catch (Exception e) {
            error =
                e instanceof Api.ApiException
                    ? e.getMessage()
                    : "서버에 연결하지 못했습니다. 서버 주소와 인터넷 연결을 확인하세요.";
          }
          String result = error;
          runOnUiThread(
              () -> {
                busy = false;
                if (result == null) {
                  inputKey = "";
                  toast(prefs.academy() + "에 연결했습니다.");
                  if (hasPermission(Manifest.permission.SEND_SMS)) {
                    SmsGatewayService.start(this);
                  } else {
                    requestPermissions();
                  }
                } else {
                  prefs.setLastError(result);
                }
                render();
              });
        });
  }

  private void confirmUnpair() {
    new AlertDialog.Builder(this)
        .setTitle("연결을 해제할까요?")
        .setMessage("이 휴대폰으로 더 이상 학원 문자를 보내지 않습니다. 다시 쓰려면 새 연결 키가 필요합니다.")
        .setNegativeButton("취소", null)
        .setPositiveButton(
            "연결 해제",
            (d, w) -> {
              String server = prefs.server();
              String token = prefs.token();
              SmsGatewayService.stop(this);
              prefs.clearPairing();
              io.execute(
                  () -> {
                    try {
                      Api.post(server, "/api/v1/sms-device/unpair", token, new JSONObject());
                    } catch (Exception ignored) {
                      // 서버에 못 알려도 학원 설정에서 지울 수 있다
                    }
                  });
              render();
            })
        .show();
  }

  /**
   * 문자 권한 요청. 안드로이드 13부터 APK로 직접 설치한 앱은 '제한된 설정'으로 묶여 권한 창이 뜨지 않거나 바로 거부된다. 한 번 요청한 뒤에도 권한이 없으면 앱
   * 설정 화면으로 보내 '제한된 설정 허용'을 안내한다.
   */
  private void requestSmsPermission() {
    if (smsAsked() && !shouldShowRequestPermissionRationale(Manifest.permission.SEND_SMS)) {
      showSmsBlocked();
      return;
    }
    requestPermissions();
  }

  /** 권한 창 없이 거부됐을 때 버튼이 아무 반응 없어 보이지 않도록 풀이 방법을 창으로 보여 준다. */
  private void showSmsBlocked() {
    new AlertDialog.Builder(this)
        .setTitle("문자 권한이 막혀 있습니다")
        .setMessage(
            "APK로 설치한 앱은 안드로이드가 문자 권한을 막아 둡니다. 한 번만 풀어 주세요.\n\n"
                + "1. 아래 [앱 설정 열기]를 누릅니다.\n"
                + "2. 앱 정보 화면 오른쪽 위 ⋮ → '제한된 설정 허용'을 누르고 PIN·지문을 확인합니다.\n"
                + "3. 권한 → SMS → 허용을 선택합니다.\n\n"
                + "SMS 화면에서 '앱의 액세스가 거부됨'이 뜨면 [닫기] 후 뒤로 가기로 앱 정보 화면으로 돌아가 2번을 하세요.\n\n"
                + "⋮에 '제한된 설정 허용'이 없으면 설정 → 보안 및 개인정보 보호 → 자동 차단을 잠시 끄고 다시 해 보세요.")
        .setNegativeButton("닫기", null)
        .setPositiveButton("앱 설정 열기", (d, w) -> openAppSettings())
        .show();
  }

  private boolean smsAsked() {
    return getSharedPreferences("ui", MODE_PRIVATE).getBoolean("smsAsked", false);
  }

  private void openAppSettings() {
    startActivity(
        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
  }

  private void requestPermissions() {
    getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("smsAsked", true).apply();
    List<String> wanted = new ArrayList<>();
    wanted.add(Manifest.permission.SEND_SMS);
    if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS);
    requestPermissions(wanted.toArray(new String[0]), 1);
  }

  @Override
  public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(requestCode, permissions, results);
    if (!hasPermission(Manifest.permission.SEND_SMS)
        && !shouldShowRequestPermissionRationale(Manifest.permission.SEND_SMS)) {
      showSmsBlocked();
    }
    if (prefs.paired()
        && hasPermission(Manifest.permission.SEND_SMS)
        && !SmsGatewayService.isAlive()) {
      SmsGatewayService.start(this);
    }
    render();
  }

  private boolean hasPermission(String permission) {
    return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
  }

  // ---------------------------------------------------------------- 화면 부품

  private LinearLayout card(String title) {
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setBackgroundResource(R.drawable.card);
    card.setPadding(dp(16), dp(14), dp(16), dp(16));
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(14);
    card.setLayoutParams(lp);
    TextView t = text(title, 17, true, R.color.text);
    t.setPadding(0, 0, 0, dp(6));
    card.addView(t);
    return card;
  }

  private View row(String name, String value) {
    LinearLayout row = new LinearLayout(this);
    row.setPadding(0, dp(3), 0, dp(3));
    TextView n = text(name, 14, false, R.color.muted);
    n.setLayoutParams(new LinearLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT));
    row.addView(n);
    TextView v = text(value == null || value.isEmpty() ? "-" : value, 14, false, R.color.text);
    v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    row.addView(v);
    return row;
  }

  private View check(String name, boolean ok, String action, View.OnClickListener onClick) {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, dp(4), 0, dp(4));
    TextView t = colored((ok ? "✓ " : "✕ ") + name, ok ? R.color.good : R.color.bad);
    t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    row.addView(t);
    if (!ok) {
      Button b = new Button(this);
      b.setText(action);
      b.setAllCaps(false);
      b.setOnClickListener(onClick);
      row.addView(b);
    }
    return row;
  }

  private TextView label(String s) {
    TextView t = text(s, 13, false, R.color.muted);
    t.setPadding(0, dp(8), 0, 0);
    return t;
  }

  private TextView note(String s) {
    TextView t = text(s, 13, false, R.color.muted);
    t.setPadding(0, 0, 0, dp(6));
    t.setLineSpacing(0, 1.2f);
    return t;
  }

  private TextView colored(String s, int colorRes) {
    TextView t = text(s, 14, false, colorRes);
    t.setPadding(0, dp(4), 0, dp(4));
    return t;
  }

  private TextView text(String s, int sp, boolean bold, int colorRes) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(sp);
    t.setTextColor(color(colorRes));
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    return t;
  }

  private EditText input(String hint, String value, int type) {
    EditText e = new EditText(this);
    e.setHint(hint);
    e.setText(value);
    e.setSingleLine(true);
    e.setInputType(InputType.TYPE_CLASS_TEXT | type);
    return e;
  }

  private Button button(String s, boolean primary) {
    Button b = new Button(this);
    b.setText(s);
    b.setAllCaps(false);
    if (primary) {
      b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color(R.color.brand)));
      b.setTextColor(Color.WHITE);
    }
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.topMargin = dp(10);
    b.setLayoutParams(lp);
    return b;
  }

  private int color(int res) {
    return getColor(res);
  }

  private int dp(int v) {
    return Math.round(v * getResources().getDisplayMetrics().density);
  }

  private void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show();
  }

  private static String ago(long at) {
    if (at == 0) return "아직 없음";
    long s = (System.currentTimeMillis() - at) / 1000;
    if (s < 60) return s + "초 전";
    if (s < 3600) return (s / 60) + "분 전";
    return (s / 3600) + "시간 전";
  }

  /** 입력값 보관용 */
  private static final class Watcher implements android.text.TextWatcher {
    private final java.util.function.Consumer<String> onChange;

    Watcher(java.util.function.Consumer<String> onChange) {
      this.onChange = onChange;
    }

    @Override
    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

    @Override
    public void onTextChanged(CharSequence s, int start, int before, int count) {}

    @Override
    public void afterTextChanged(android.text.Editable s) {
      onChange.accept(s.toString());
    }
  }
}
