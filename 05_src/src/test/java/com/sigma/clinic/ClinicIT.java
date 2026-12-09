package com.sigma.clinic;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.messaging.dispatch.MessageDispatcher;
import com.sigma.support.ApiClient;
import com.sigma.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.context.WebApplicationContext;

/** 수업 관리 > 클리닉: 책상 배치·신청 가능 시간 → 학부모 포털 신청(여러 타임, 빈 책상만) → 고쳐 재신청 → 선생님 확정(+문자) → 대신 신청·참석 여부. */
@TestPropertySource(properties = "sigma.bootstrap.demo.enabled=true")
class ClinicIT extends IntegrationTestSupport {

  private static final String CLINIC = "/api/v1/academy/clinic";
  private static final String STUDENTS = "/api/v1/academy/students";

  @Autowired WebApplicationContext context;
  @Autowired MessageDispatcher dispatcher;

  @AfterEach
  void drain() {
    while (dispatcher.dispatchDue() > 0) {
      // 확정 문자·등원 알림을 다른 테스트에 남기지 않는다
    }
  }

  @Test
  @DisplayName("배치·시간 설정 → 포털 신청(찬 책상 표시·겹침 409) → 재신청 → 확정 후 수정 불가 → 대신 신청·참석 여부")
  @SuppressWarnings("unchecked")
  void flow() {
    ApiClient api = new ApiClient(context);
    String owner = api.loginToTenant("owner", "owner123!");
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    LocalDate tomorrow = today.plusDays(1);

    // 앞선 실행의 신청을 비운다 (배치 저장 시 앞으로의 신청이 있는 책상은 지울 수 없다)
    List<String> old =
        api.get(CLINIC + "/board?from=" + today + "&to=" + today.plusDays(60), owner)
            .json("$.bookings[*].id");
    old.forEach(id -> api.delete(CLINIC + "/bookings/" + id, owner));

    // 책상 배치 2x2, 책상 3개 (범위 밖·번호 중복은 400)
    assertThat(
            api.put(
                    CLINIC + "/layout",
                    owner,
                    Map.of(
                        "gridRows",
                        2,
                        "gridCols",
                        2,
                        "desks",
                        List.of(Map.of("deskNo", 1, "row", 2, "col", 0))))
                .status())
        .isEqualTo(400);
    assertThat(
            api.put(
                    CLINIC + "/layout",
                    owner,
                    Map.of(
                        "gridRows",
                        2,
                        "gridCols",
                        2,
                        "desks",
                        List.of(
                            Map.of("deskNo", 1, "row", 0, "col", 0),
                            Map.of("deskNo", 1, "row", 0, "col", 1))))
                .status())
        .isEqualTo(400);
    var layout =
        api.put(
            CLINIC + "/layout",
            owner,
            Map.of(
                "gridRows",
                2,
                "gridCols",
                2,
                "desks",
                List.of(
                    Map.of("deskNo", 1, "row", 0, "col", 0),
                    Map.of("deskNo", 2, "row", 0, "col", 1),
                    Map.of("deskNo", 3, "row", 1, "col", 0))));
    assertThat(layout.status()).as(layout.body()).isEqualTo(200);
    String desk1 = ((List<String>) layout.json("$.desks[?(@.deskNo == 1)].id")).getFirst();
    String desk2 = ((List<String>) layout.json("$.desks[?(@.deskNo == 2)].id")).getFirst();
    String desk3 = ((List<String>) layout.json("$.desks[?(@.deskNo == 3)].id")).getFirst();

    // 책상 1·2 자리 바꾸기 (같은 칸·번호를 서로 맞바꿔도 저장된다)
    var swapped =
        api.put(
            CLINIC + "/layout",
            owner,
            Map.of(
                "gridRows",
                2,
                "gridCols",
                2,
                "desks",
                List.of(
                    Map.of("id", desk1, "deskNo", 1, "row", 0, "col", 1),
                    Map.of("id", desk2, "deskNo", 2, "row", 0, "col", 0),
                    Map.of("id", desk3, "deskNo", 3, "row", 1, "col", 0),
                    Map.of("kind", "LABEL", "label", "선생님 책상", "row", 1, "col", 1))));
    assertThat(swapped.status()).as(swapped.body()).isEqualTo(200);
    assertThat((List<Integer>) swapped.json("$.desks[?(@.deskNo == 1)].col")).containsExactly(1);
    // 텍스트 칸(선생님 책상·칠판 등): 번호 없음, 글자 없으면 400
    String label = ((List<String>) swapped.json("$.desks[?(@.kind == 'LABEL')].id")).getFirst();
    assertThat((List<Object>) swapped.json("$.desks[?(@.kind == 'LABEL')].deskNo"))
        .containsExactly((Object) null);
    assertThat(
            api.put(
                    CLINIC + "/layout",
                    owner,
                    Map.of(
                        "gridRows",
                        2,
                        "gridCols",
                        2,
                        "desks",
                        List.of(Map.of("kind", "LABEL", "label", " ", "row", 0, "col", 0))))
                .status())
        .isEqualTo(400);

    // 신청 가능 시간: 요일별 from ~ to (내일 요일 14:00~18:00), 30분 단위
    int dow = tomorrow.getDayOfWeek().getValue();
    var days =
        api.put(
            CLINIC + "/open-hours",
            owner,
            Map.of("hours", List.of(Map.of("dayOfWeek", dow, "startTime", "14:00", "endTime", "18:00"))));
    assertThat(days.status()).as(days.body()).isEqualTo(200);
    assertThat((List<Integer>) days.json("$.open[*].dayOfWeek")).containsExactly(dow);
    assertThat((List<String>) days.json("$.open[*].endTime")).containsExactly("18:00");
    assertThat((List<?>) days.json("$.suggested")).hasSize(7);
    assertThat((List<Integer>) api.get(CLINIC + "/settings", owner).json("$.openDays")).containsExactly(dow);
    int ws = min("14:00");
    int we = min("18:00");
    String t0 = hm(ws);
    String t1 = hm(ws + 60);
    // 잘못된 요일·30분 단위 아님·끝이 시작보다 빠름·요일 중복 → 400
    for (List<Map<String, Object>> bad :
        List.<List<Map<String, Object>>>of(
            List.of(Map.of("dayOfWeek", 8, "startTime", "14:00", "endTime", "18:00")),
            List.of(Map.of("dayOfWeek", dow, "startTime", "14:10", "endTime", "18:00")),
            List.of(Map.of("dayOfWeek", dow, "startTime", "18:00", "endTime", "14:00")),
            List.of(
                Map.of("dayOfWeek", dow, "startTime", "14:00", "endTime", "18:00"),
                Map.of("dayOfWeek", dow, "startTime", "15:00", "endTime", "16:00")))) {
      assertThat(api.put(CLINIC + "/open-hours", owner, Map.of("hours", bad)).status())
          .as(bad.toString())
          .isEqualTo(400);
    }

    // 보호자 계정 2개 (학생 A, B)
    String a = createStudent("클리닉A");
    String parentA = parent(api, owner, a);
    String b = createStudent("클리닉B");

    // 포털 신청을 열기 전에는 시간이 보이지 않고 신청도 막힌다
    api.put(CLINIC + "/settings", owner, settings(false));
    String portal = "/api/v1/portal/children/" + a + "/clinic";
    assertThat((Boolean) api.get(portal, parentA).json("$.open")).isFalse();
    assertThat(
            api.post(
                    portal + "/bookings",
                    parentA,
                    Map.of("items", List.of(item(tomorrow, t0, desk1))))
                .status())
        .isEqualTo(409);
    api.put(CLINIC + "/settings", owner, settings(true));

    // 선생님이 B를 내일 15시 책상 2에 대신 신청 → A 화면에서 15시 책상 2는 찬 책상
    Map<String, Object> staffBooking = new HashMap<>();
    staffBooking.put("studentId", b);
    staffBooking.put("date", tomorrow.toString());
    staffBooking.put("startTime", t0);
    staffBooking.put("deskId", desk2);
    var sb = api.post(CLINIC + "/bookings", owner, staffBooking);
    assertThat(sb.status()).as(sb.body()).isEqualTo(201);
    String bBooking = sb.json("$.id");

    var view = api.get(portal, parentA);
    assertThat(view.status()).as(view.body()).isEqualTo(200);
    String d1 = "@.date == '" + tomorrow + "'";
    assertThat((List<String>) view.json("$.slots[?(" + d1 + " && @.startTime == '" + t0 + "')].takenDeskIds[*]"))
        .containsExactly(desk2);
    assertThat((List<?>) view.json("$.slots[?(" + d1 + " && @.startTime == '" + t1 + "')].takenDeskIds[*]")).isEmpty();
    // 내일 요일만 열렸고 (4주 동안 매주 같은 요일) 하루는 범위를 30분씩
    assertThat((List<?>) view.json("$.slots[?(" + d1 + ")]")).hasSize((we - ws) / 30);
    assertThat((List<String>) view.json("$.slots[*].date"))
        .allMatch(d -> LocalDate.parse(d).getDayOfWeek() == tomorrow.getDayOfWeek());
    assertThat(
            (List<String>)
                view.json("$.slots[?(" + d1 + " && @.startTime == '" + hm(ws + 30) + "')].endTime"))
        .containsExactly(t1);

    // 텍스트 칸은 신청할 수 없다
    assertThat((List<?>) view.json("$.desks")).hasSize(4);
    assertThat(
            api.post(
                    portal + "/bookings",
                    parentA,
                    Map.of("items", List.of(item(tomorrow, t1, label))))
                .status())
        .isEqualTo(404);

    // 찬 책상·열지 않은 시간은 신청할 수 없다
    assertThat(
            api.post(
                    portal + "/bookings",
                    parentA,
                    Map.of("items", List.of(item(tomorrow, t0, desk2))))
                .status())
        .isEqualTo(409);
    assertThat(
            api.post(
                    portal + "/bookings",
                    parentA,
                    Map.of("items", List.of(item(tomorrow.plusDays(1), t0, desk1))))
                .status())
        .as("열지 않은 요일")
        .isEqualTo(400);
    assertThat(
            api.post(
                    portal + "/bookings",
                    parentA,
                    Map.of("items", List.of(item(tomorrow, hm(ws + 15), desk1))))
                .status())
        .as("30분 단위가 아님")
        .isEqualTo(400);
    assertThat(
            api.post(
                    portal + "/bookings",
                    parentA,
                    Map.of(
                        "items",
                        List.of(
                            Map.of(
                                "date", tomorrow.toString(),
                                "startTime", hm(we - 30),
                                "endTime", hm(we + 30),
                                "deskId", desk1))))
                .status())
        .as("시간 범위 밖")
        .isEqualTo(400);

    // 30분 단위로 이어서 한 번에: 범위 끝 1시간
    var longer =
        api.post(
            portal + "/bookings",
            parentA,
            Map.of(
                "items",
                List.of(
                    Map.of(
                        "date", tomorrow.toString(),
                        "startTime", hm(we - 60),
                        "endTime", hm(we),
                        "deskId", desk1))));
    assertThat(longer.status()).as(longer.body()).isEqualTo(201);
    String longerId = ((List<String>) longer.json("$.ids")).getFirst();
    assertThat(
            (List<String>)
                api.get(portal, parentA).json("$.bookings[?(@.id == '" + longerId + "')].endTime"))
        .containsExactly(hm(we));
    assertThat(api.delete(portal + "/bookings/" + longerId, parentA).status()).isEqualTo(204);

    // 여러 타임 한 번에 신청
    var applied =
        api.post(
            portal + "/bookings",
            parentA,
            Map.of(
                "items", List.of(item(tomorrow, t0, desk1), item(tomorrow, t1, desk1))));
    assertThat(applied.status()).as(applied.body()).isEqualTo(201);
    List<String> ids = applied.json("$.ids");
    assertThat(ids).hasSize(2);

    // 확정 전에는 고쳐서 재신청 (16시 책상 1 → 16시 책상 3)
    var changed =
        api.put(portal + "/bookings/" + ids.get(1), parentA, item(tomorrow, t1, desk3));
    assertThat(changed.status()).as(changed.body()).isEqualTo(200);
    // 같은 학생이 같은 시간을 두 번 신청할 수 없다
    assertThat(
            api.put(portal + "/bookings/" + ids.get(1), parentA, item(tomorrow, t0, desk3))
                .status())
        .isEqualTo(409);

    // 선생님 현황: 책상별 이름
    var board = api.get(CLINIC + "/board?from=" + tomorrow + "&to=" + tomorrow, owner);
    assertThat((List<String>) board.json("$.bookings[?(@.deskNo == 3)].studentName"))
        .containsExactly("클리닉A");
    assertThat((List<String>) board.json("$.bookings[?(@.deskNo == 2)].source"))
        .containsExactly("STAFF");

    // 확정(+문자): A의 두 타임은 한 통으로
    var confirmed =
        api.post(
            CLINIC + "/bookings/confirm",
            owner,
            Map.of("ids", ids, "sendMessage", true, "content", "#{학생명} 클리닉 확정\n#{일정}"));
    assertThat(confirmed.status()).as(confirmed.body()).isEqualTo(200);
    assertThat((Integer) confirmed.json("$.confirmed")).isEqualTo(2);
    int queued = confirmed.json("$.messagesQueued");
    List<?> skipped = confirmed.json("$.skipped");
    assertThat(queued + skipped.size()).isEqualTo(1);

    // 확정된 신청은 포털에서 고치거나 취소할 수 없다
    assertThat(api.delete(portal + "/bookings/" + ids.get(0), parentA).status()).isEqualTo(409);
    assertThat(
            (List<Boolean>)
                api.get(portal, parentA).json("$.bookings[?(@.status == 'CONFIRMED')].editable"))
        .containsExactly(false, false);

    // 선생님 시간 조정: B 15:00 → 15:30~16:20, 책상 2 유지
    Map<String, Object> adjust = new HashMap<>(staffBooking);
    adjust.put("startTime", hm(ws + 30));
    adjust.put("endTime", hm(ws + 80));
    var adjusted = api.put(CLINIC + "/bookings/" + bBooking, owner, adjust);
    assertThat(adjusted.status()).as(adjusted.body()).isEqualTo(200);
    assertThat((String) adjusted.json("$.endTime")).isEqualTo(hm(ws + 80));
    // A의 16시 책상 3과 겹치는 시간으로 B를 책상 3에 옮기면 409
    adjust.put("deskId", desk3);
    assertThat(api.put(CLINIC + "/bookings/" + bBooking, owner, adjust).status()).isEqualTo(409);

    // 참석 여부: 오늘 하루 종일 클리닉 + 등원하면 참석, 등원 없는 학생은 아직 진행 중
    Map<String, Object> todayA = new HashMap<>();
    todayA.put("studentId", a);
    todayA.put("date", today.toString());
    todayA.put("startTime", "00:00");
    todayA.put("endTime", "23:59");
    todayA.put("confirm", true);
    assertThat(api.post(CLINIC + "/bookings", owner, todayA).status()).isEqualTo(201);
    Map<String, Object> todayB = new HashMap<>(todayA);
    todayB.put("studentId", b);
    assertThat(api.post(CLINIC + "/bookings", owner, todayB).status()).isEqualTo(201);
    var in =
        api.post(
            "/api/v1/academy/checkins",
            owner,
            Map.of("studentNo", studentNos.get(a), "direction", "IN", "method", "MANUAL"));
    assertThat(in.status()).as(in.body()).isLessThan(300);
    var todayBoard = api.get(CLINIC + "/board?from=" + today + "&to=" + today, owner);
    assertThat((List<String>) todayBoard.json("$.bookings[?(@.studentName == '클리닉A')].attendance"))
        .containsExactly("ATTENDED");
    assertThat((List<String>) todayBoard.json("$.bookings[?(@.studentName == '클리닉B')].attendance"))
        .containsExactly("WAITING");

    // 취소된 신청은 현황에서 빠지고 그 책상은 다시 빈다
    assertThat(api.post(CLINIC + "/bookings/" + bBooking + "/cancel", owner, Map.of()).status())
        .isEqualTo(200);
    assertThat(
            (List<?>)
                api.get(portal, parentA).json("$.slots[?(" + d1 + " && @.startTime == '" + t0 + "')].takenDeskIds[*]"))
        .isEmpty();

    // 미리보기(직원)는 읽기만
    assertThat(api.get(portal, owner).status()).isEqualTo(200);
    assertThat(
            api.post(
                    portal + "/bookings",
                    owner,
                    Map.of("items", List.of(item(tomorrow, t0, desk2))))
                .status())
        .isEqualTo(403);
  }

  private static int min(String hm) {
    return Integer.parseInt(hm.substring(0, 2)) * 60 + Integer.parseInt(hm.substring(3, 5));
  }

  private static String hm(int m) {
    return String.format("%02d:%02d", m / 60, m % 60);
  }

  private ApiClient api() {
    return new ApiClient(context);
  }

  private static Map<String, Object> settings(boolean open) {
    Map<String, Object> m = new HashMap<>();
    m.put("portalOpen", open);
    m.put("notifyOnConfirm", true);
    m.put("notifyTarget", "GUARDIAN");
    return m;
  }

  private static Map<String, Object> item(LocalDate date, String time, String deskId) {
    return Map.of("date", date.toString(), "startTime", time, "deskId", deskId);
  }

  private String phone;
  private final Map<String, String> studentNos = new HashMap<>();

  private String createStudent(String name) {
    ApiClient api = api();
    String owner = api.loginToTenant("owner", "owner123!");
    phone =
        "010-7"
            + String.format("%03d", (int) (Math.random() * 1000))
            + "-"
            + String.format("%04d", (int) (Math.random() * 10000));
    var r =
        api.post(
            STUDENTS,
            owner,
            Map.of("name", name, "grade", "중2", "guardian", Map.of("name", "보호자", "phone", phone)));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    studentNos.put(r.json("$.id"), r.json("$.studentNo"));
    return r.json("$.id");
  }

  /** 마지막으로 만든 학생의 보호자로 포털 가입 후 로그인 */
  private String parent(ApiClient api, String owner, String child) {
    String guardianId =
        api.get(STUDENTS + "/" + child + "/detail", owner).json("$.student.guardians[0].id");
    String link =
        api.post(
                STUDENTS + "/" + child + "/guardians/" + guardianId + "/portal-invite",
                owner,
                Map.of())
            .json("$.link");
    String token = link.substring(link.indexOf("token=") + 6);
    String loginId = "cl" + UUID.randomUUID().toString().substring(0, 8);
    var accepted =
        api.post(
            "/api/v1/public/portal-invitations/" + token + "/accept",
            null,
            Map.of(
                "phoneLast4",
                phone.substring(phone.length() - 4),
                "loginId",
                loginId,
                "password",
                "parent-pass-1234"));
    assertThat(accepted.status()).as(accepted.body()).isLessThan(300);
    return api.loginToTenant(loginId, "parent-pass-1234");
  }
}
