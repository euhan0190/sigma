package com.sigma.sms;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 앱 설정·상태 (앱 전용 저장소). 기기 토큰은 학원 설정에서 연결을 해제하면 서버에서 무효가 된다. */
final class Prefs {

  private static final String NAME = "sigma";
  private static final int MAX_DONE = 300;

  /** 예전 서버 주소(IP, http). 학원 서버는 https://edu.ptec.kr로 옮겼다 */
  private static final String OLD_SERVER_HOST = "138.2.114.80";

  static final String SERVER = "https://edu.ptec.kr";

  private final SharedPreferences p;

  Prefs(Context context) {
    p = context.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    migrateServer();
  }

  /** IP로 연결해 둔 기기는 업데이트 후 같은 토큰 그대로 도메인 주소를 쓴다 (서버는 같은 곳) */
  private void migrateServer() {
    String s = p.getString("server", "");
    String host = s.replaceFirst("^https?://", "").replaceAll("[:/].*$", "");
    if (OLD_SERVER_HOST.equals(host)) p.edit().putString("server", SERVER).apply();
  }

  String server() {
    return p.getString("server", "");
  }

  String token() {
    return p.getString("token", "");
  }

  boolean paired() {
    return !token().isEmpty();
  }

  String academy() {
    return p.getString("academy", "");
  }

  String device() {
    return p.getString("device", "");
  }

  String route() {
    return p.getString("route", "");
  }

  int sentToday() {
    return p.getInt("sentToday", 0);
  }

  int dailyLimit() {
    return p.getInt("dailyLimit", 0);
  }

  long lastSyncAt() {
    return p.getLong("lastSyncAt", 0);
  }

  String lastError() {
    return p.getString("lastError", "");
  }

  /** 문자 발송을 켜 두었는지 (재부팅 후 자동 시작 여부) */
  boolean running() {
    return p.getBoolean("running", false);
  }

  /** 앱을 열면 바로 출결 등록 화면으로 */
  boolean kioskOnStart() {
    return p.getBoolean("kioskOnStart", false);
  }

  void setServer(String server) {
    p.edit().putString("server", server).apply();
  }

  void setPaired(String server, String token, String academy, String device) {
    p.edit()
        .putString("server", server)
        .putString("token", token)
        .putString("academy", academy)
        .putString("device", device)
        .putString("lastError", "")
        .putString("pending", "[]")
        .putString("done", "{}")
        .apply();
  }

  void clearPairing() {
    p.edit()
        .remove("token")
        .remove("academy")
        .remove("device")
        .remove("route")
        .remove("pending")
        .remove("done")
        .putBoolean("running", false)
        .apply();
  }

  void setRunning(boolean running) {
    p.edit().putBoolean("running", running).apply();
  }

  void setKioskOnStart(boolean value) {
    p.edit().putBoolean("kioskOnStart", value).apply();
  }

  void setSynced(String academy, String device, String route, int sentToday, int dailyLimit) {
    p.edit()
        .putString("academy", academy)
        .putString("device", device)
        .putString("route", route)
        .putInt("sentToday", sentToday)
        .putInt("dailyLimit", dailyLimit)
        .putLong("lastSyncAt", System.currentTimeMillis())
        .putString("lastError", "")
        .apply();
  }

  void setLastError(String error) {
    p.edit().putString("lastError", error == null ? "" : error).apply();
  }

  // ---------------------------------------------------------------- 결과 보관
  // 보낸 결과는 서버에 전달될 때까지 저장해 두고(pending), 보낸 문자 ID는 따로 기억해(done) 앱이 꺼졌다 켜져도 같은 문자를 두 번 보내지 않는다

  synchronized JSONArray pending() {
    try {
      return new JSONArray(p.getString("pending", "[]"));
    } catch (JSONException e) {
      return new JSONArray();
    }
  }

  /** 발송 결과 기록 (pending + done). 문자를 보낸 직후 바로 부른다 */
  synchronized void recordResult(String id, boolean ok, String error) {
    try {
      JSONObject r = new JSONObject().put("id", id).put("ok", ok);
      if (error != null) r.put("error", error);
      JSONArray pending = pending();
      pending.put(r);
      JSONObject done = done();
      done.put(id, r);
      while (done.length() > MAX_DONE) {
        Iterator<String> it = done.keys();
        done.remove(it.next());
      }
      p.edit().putString("pending", pending.toString()).putString("done", done.toString()).commit();
    } catch (JSONException ignored) {
      // 형식이 고정된 값이라 일어나지 않는다
    }
  }

  /** 서버에 전달한 결과를 pending에서 뺀다 */
  synchronized void removePending(JSONArray delivered) {
    JSONArray pending = pending();
    JSONArray rest = new JSONArray();
    outer:
    for (int i = 0; i < pending.length(); i++) {
      String id = pending.optJSONObject(i).optString("id");
      for (int j = 0; j < delivered.length(); j++) {
        if (id.equals(delivered.optJSONObject(j).optString("id"))) continue outer;
      }
      rest.put(pending.optJSONObject(i));
    }
    p.edit().putString("pending", rest.toString()).commit();
  }

  /** 이미 보낸 문자면 그 결과, 아니면 null */
  synchronized JSONObject doneResult(String id) {
    return done().optJSONObject(id);
  }

  private JSONObject done() {
    try {
      return new JSONObject(p.getString("done", "{}"));
    } catch (JSONException e) {
      return new JSONObject();
    }
  }
}
