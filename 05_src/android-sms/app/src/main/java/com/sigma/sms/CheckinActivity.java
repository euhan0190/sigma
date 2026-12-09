package com.sigma.sms;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * 출결 등록 화면 (학원 입구 키오스크). 학원 서버의 출결 등록 페이지(/app/#/checkin)를 전체 화면으로 띄우고 화면이 꺼지지 않게 한다. 로그인 정보는 웹
 * 화면과 같이 이 앱 안에 저장되어 다음에 열면 그대로 이어진다. 뒤로 가기를 누르면 닫을지 묻는다.
 */
public class CheckinActivity extends Activity {

  private static final long RETRY_MS = 15_000;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private WebView web;
  private TextView offline;
  private String origin;

  @SuppressLint("SetJavaScriptEnabled")
  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

    Prefs prefs = new Prefs(this);
    origin = prefs.server().isEmpty() ? getString(R.string.default_server) : prefs.server();

    FrameLayout root = new FrameLayout(this);
    web = new WebView(this);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setDatabaseEnabled(true);
    s.setMediaPlaybackRequiresUserGesture(false);
    s.setUserAgentString(s.getUserAgentString() + " SigmaKiosk/" + BuildInfo.versionName(this));
    CookieManager.getInstance().setAcceptCookie(true);
    CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
    web.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            if (url.toString().startsWith(origin)) return false;
            // 학원 서버 밖의 주소는 브라우저로 연다
            startActivity(new Intent(Intent.ACTION_VIEW, url));
            return true;
          }

          @Override
          public void onPageFinished(WebView view, String url) {
            offline.setVisibility(View.GONE);
          }

          @Override
          public void onReceivedError(
              WebView view, WebResourceRequest request, WebResourceError error) {
            if (!request.isForMainFrame()) return;
            offline.setText(
                "학원 서버에 연결하지 못했습니다\n"
                    + origin
                    + "\n\n인터넷 연결을 확인하세요. 15초 뒤 다시 시도합니다.");
            offline.setVisibility(View.VISIBLE);
            handler.removeCallbacksAndMessages(null);
            handler.postDelayed(CheckinActivity.this::load, RETRY_MS);
          }
        });
    root.addView(web);

    offline = new TextView(this);
    offline.setGravity(Gravity.CENTER);
    offline.setTextSize(18);
    offline.setTextColor(Color.parseColor("#1C1F2E"));
    offline.setBackgroundColor(Color.WHITE);
    offline.setPadding(48, 48, 48, 48);
    offline.setVisibility(View.GONE);
    offline.setOnClickListener(v -> load());
    root.addView(offline);

    setContentView(root);
    if (savedInstanceState == null) {
      load();
    } else {
      web.restoreState(savedInstanceState);
    }
  }

  private void load() {
    web.loadUrl(origin + "/app/#/checkin");
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) hideSystemBars();
  }

  private void hideSystemBars() {
    if (android.os.Build.VERSION.SDK_INT >= 30) {
      WindowInsetsController c = getWindow().getInsetsController();
      if (c != null) {
        c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
      }
    } else {
      getWindow()
          .getDecorView()
          .setSystemUiVisibility(
              View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                  | View.SYSTEM_UI_FLAG_FULLSCREEN
                  | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                  | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                  | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                  | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    web.saveState(outState);
  }

  @Override
  protected void onPause() {
    super.onPause();
    CookieManager.getInstance().flush();
  }

  @Override
  protected void onDestroy() {
    handler.removeCallbacksAndMessages(null);
    web.destroy();
    super.onDestroy();
  }

  @SuppressWarnings("deprecation")
  @Override
  public void onBackPressed() {
    new AlertDialog.Builder(this)
        .setTitle("출결 등록 화면을 닫을까요?")
        .setMessage("닫아도 문자 발송은 계속됩니다.")
        .setNegativeButton("취소", null)
        .setPositiveButton(
            "닫기",
            (d, w) -> {
              startActivity(new Intent(this, MainActivity.class).putExtra("noKiosk", true));
              finish();
            })
        .show();
  }
}
