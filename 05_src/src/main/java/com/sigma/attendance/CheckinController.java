package com.sigma.attendance;

import com.sigma.learning.PointEvents;
import com.sigma.lesson.LessonCalendar;
import com.sigma.messaging.AutoMessages;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 등하원 (FR-AC-041, 042) — 출결 등록 앱(키패드)에서 학생 번호로 등원·하원을 기록한다.
 *
 * <ul>
 *   <li>보호자 알림: 학원 설정 > 등하원 알림의 발송 방법(문자·알림톡)과 문구로 기본 보호자 1명에게 보낸다(1건 1P)
 *   <li>수업 출결 연동: 그날 수업이 있는 학생은 등원 시 출석(시작 10분 경과 후면 지각), 수업 중 하원 시 조퇴로 기록한다. 직접 입력한 출결은 덮어쓰지 않는다
 *   <li>같은 학생이 2분 안에 같은 버튼을 다시 누르면 새로 기록하지 않는다(알림 중복 방지)
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class CheckinController {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final String AUTO_MEMO = "등하원 자동";
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN);

  record Lookup(
      UUID studentId,
      String studentNo,
      String name,
      String grade,
      String lastDirection,
      Instant lastCheckedAt,
      String suggested,
      /** 하원 시 오늘 학습 등록: REQUIRED / OPTIONAL / OFF (학원 설정 > 출결 설정) */
      String studyOnCheckout) {}

  record CheckinRequest(
      @NotBlank(message = "학생 번호를 입력하세요") @Pattern(regexp = "^\\d{1,10}$", message = "학생 번호는 숫자입니다")
          String studentNo,
      @NotNull @Pattern(regexp = "IN|OUT", message = "등원 또는 하원을 선택하세요") String direction,
      @Pattern(regexp = "KEYPAD|MANUAL") String method) {}

  record LessonMark(String className, String status) {}

  record CheckinResult(
      UUID id,
      UUID studentId,
      String studentName,
      String direction,
      Instant checkedAt,
      boolean duplicate,
      String notifyStatus,
      String notifyMessage,
      List<LessonMark> lessons,
      /** 하원 시: '출결화면 표기'를 켠 진행 중 포인트 이벤트의 현재 포인트 (학습 관리 > 이벤트관리) */
      List<PointEvents.CheckoutPoint> points) {}

  record RecentRow(
      UUID id,
      String name,
      String studentNo,
      String direction,
      Instant checkedAt,
      String notifyState) {}

  record BoardRow(
      UUID studentId,
      String studentNo,
      String name,
      String grade,
      String state,
      Instant checkInAt,
      Instant checkOutAt) {}

  record EventRow(
      UUID id,
      UUID studentId,
      String studentNo,
      String name,
      String grade,
      String direction,
      String method,
      Instant checkedAt,
      String notifyStatus,
      String notifyMessage,
      String messageStatus,
      String messageError,
      String checkedBy,
      UUID messageSendId,
      boolean resendable,
      boolean resent) {}

  record Board(
      LocalDate date,
      int enrolled,
      int arrived,
      int present,
      int left,
      String notifyChannel,
      List<BoardRow> students,
      List<EventRow> events) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final AutoMessages autoMessages;
  private final CheckinNotifySettings settings;
  private final CheckinSettings checkinSettings;
  private final LessonCalendar lessonCalendar;
  private final PointEvents pointEvents;

  CheckinController(
      DataSource dataSource,
      AccessGuard guard,
      PiiCipher cipher,
      AutoMessages autoMessages,
      CheckinNotifySettings settings,
      CheckinSettings checkinSettings,
      LessonCalendar lessonCalendar,
      PointEvents pointEvents) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.cipher = cipher;
    this.autoMessages = autoMessages;
    this.settings = settings;
    this.checkinSettings = checkinSettings;
    this.lessonCalendar = lessonCalendar;
    this.pointEvents = pointEvents;
  }

  // =====================================================================
  // 출결 등록 앱 (키패드)
  // =====================================================================
  @GetMapping("/checkin/lookup")
  @Transactional(readOnly = true)
  Lookup lookup(@RequestParam String studentNo) {
    guard.read(Permission.CHECKIN_OPERATE);
    Map<String, Object> s = enrolledStudent(studentNo);
    UUID studentId = (UUID) s.get("id");
    Map<String, Object> last = lastToday(studentId);
    String lastDirection = last == null ? null : (String) last.get("direction");
    return new Lookup(
        studentId,
        (String) s.get("student_no"),
        (String) s.get("name"),
        (String) s.get("grade"),
        lastDirection,
        last == null ? null : instant(last.get("checked_at")),
        "IN".equals(lastDirection) ? "OUT" : "IN",
        checkinSettings.load().studyOnCheckout());
  }

  /** 출결 등록 앱 'Event' 화면: 진행 중 이벤트(출결화면에 이벤트 현황 표시)의 기간과, 그 이벤트들 포인트를 합친 전체 순위 (10위까지, 공동 순위는 모두, 이름 가림) */
  @GetMapping("/checkin/events")
  @Transactional(readOnly = true)
  PointEvents.KioskBoard kioskEvents() {
    guard.read(Permission.CHECKIN_OPERATE);
    return pointEvents.kiosk(10);
  }

  @PostMapping("/checkins")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  CheckinResult checkin(@Valid @RequestBody CheckinRequest r) {
    boolean manual = "MANUAL".equals(r.method());
    CurrentUser user =
        manual
            ? guard.write(Permission.ATTENDANCE_WRITE, "CHECKIN")
            : guard.write(Permission.CHECKIN_OPERATE, "CHECKIN");
    Map<String, Object> s = enrolledStudent(r.studentNo());
    UUID studentId = (UUID) s.get("id");
    String name = (String) s.get("name");

    // 2분 안에 같은 버튼을 다시 누른 경우: 새로 기록하지 않고 앞의 기록을 돌려준다
    var recent =
        jdbc.sql(
                """
                select id, checked_at, notify_status, notify_message from checkin_log
                 where student_id = ? and direction = ? and checked_at > now() - interval '2 minutes'
                 order by checked_at desc limit 1
                """)
            .params(studentId, r.direction())
            .query()
            .listOfRows();
    if (!recent.isEmpty()) {
      Map<String, Object> d = recent.getFirst();
      return new CheckinResult(
          (UUID) d.get("id"),
          studentId,
          name,
          r.direction(),
          instant(d.get("checked_at")),
          true,
          (String) d.get("notify_status"),
          (String) d.get("notify_message"),
          List.of(),
          "OUT".equals(r.direction()) ? pointEvents.checkout(studentId) : List.of());
    }

    Map<String, Object> log =
        jdbc.sql(
                """
                insert into checkin_log (tenant_id, branch_id, student_id, direction, method, checked_by)
                values (?, ?, ?, ?, ?, ?) returning id, checked_at
                """)
            .params(
                user.tenantId(),
                s.get("branch_id"),
                studentId,
                r.direction(),
                manual ? "MANUAL" : "KEYPAD",
                user.memberId())
            .query()
            .singleRow();
    UUID logId = (UUID) log.get("id");
    Instant checkedAt = instant(log.get("checked_at"));

    List<LessonMark> lessons =
        "IN".equals(r.direction()) ? markArrival(user, studentId) : markLeave(studentId);

    String[] notify = notifyGuardian(user, studentId, name, r.direction(), checkedAt);
    jdbc.sql(
            "update checkin_log set notify_status = ?, notify_message = ?, message_send_id = ?::uuid where id = ?")
        .params(notify[0], notify[1], notify[2], logId)
        .update();
    return new CheckinResult(
        logId,
        studentId,
        name,
        r.direction(),
        checkedAt,
        false,
        notify[0],
        notify[1],
        lessons,
        "OUT".equals(r.direction()) ? pointEvents.checkout(studentId) : List.of());
  }

  /** 출결 등록 앱 하단의 오늘 최근 기록 (이름은 가린다) */
  @GetMapping("/checkins/recent")
  @Transactional(readOnly = true)
  List<RecentRow> recent() {
    guard.read(Permission.CHECKIN_OPERATE);
    return jdbc.sql(
            """
            select c.id, s.name, s.student_no, c.direction, c.checked_at, c.notify_status, m.status as message_status
              from checkin_log c join student s on s.id = c.student_id
              left join message_send m on m.id = c.message_send_id
             where c.checked_at >= ? order by c.checked_at desc limit 15
            """)
        .param(startOf(LocalDate.now(KST)))
        .query(
            (rs, i) ->
                new RecentRow(
                    rs.getObject("id", UUID.class),
                    Masking.name(rs.getString("name")),
                    rs.getString("student_no"),
                    rs.getString("direction"),
                    instant(rs.getTimestamp("checked_at")),
                    notifyLabel(rs.getString("notify_status"), rs.getString("message_status"))))
        .list();
  }

  // =====================================================================
  // 출결 관리 > 등하원 현황
  // =====================================================================
  @GetMapping("/checkins")
  @Transactional(readOnly = true)
  Board board(@RequestParam(required = false) LocalDate date) {
    guard.read(Permission.ATTENDANCE_READ);
    LocalDate day = date == null ? LocalDate.now(KST) : date;
    OffsetDateTime from = startOf(day);
    OffsetDateTime to = startOf(day.plusDays(1));
    List<BoardRow> students =
        jdbc.sql(
                """
                with logs as (select student_id, direction, checked_at from checkin_log where checked_at >= ? and checked_at < ?)
                select s.id, s.student_no, s.name, s.grade,
                       (select min(checked_at) from logs l where l.student_id = s.id and l.direction = 'IN') as first_in,
                       (select max(checked_at) from logs l where l.student_id = s.id and l.direction = 'OUT') as last_out,
                       (select direction from logs l where l.student_id = s.id order by checked_at desc limit 1) as last_dir,
                       (select max(checked_at) from logs l where l.student_id = s.id) as last_at
                  from student s
                 where s.status = 'ENROLLED' or exists (select 1 from logs l where l.student_id = s.id)
                 order by last_at desc nulls last, s.student_no
                """)
            .params(from, to)
            .query(
                (rs, i) ->
                    new BoardRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("student_no"),
                        rs.getString("name"),
                        rs.getString("grade"),
                        rs.getString("last_dir") == null
                            ? "NOT_ARRIVED"
                            : "IN".equals(rs.getString("last_dir")) ? "IN" : "OUT",
                        instant(rs.getTimestamp("first_in")),
                        instant(rs.getTimestamp("last_out"))))
            .list();
    List<EventRow> events =
        jdbc.sql(
                """
                select c.id, s.id as student_id, s.student_no, s.name, s.grade, c.direction, c.method, c.checked_at,
                       c.notify_status, c.notify_message, tm.display_name, m.id as message_send_id,
                       coalesce(rs.status, m.status) as message_status,
                       case when rs.id is null then m.error_message else rs.error_message end as error_message,
                       rs.id is not null as resent,
                       (rs.id is null and m.status in ('FAILED', 'PARTIAL')) as resendable
                  from checkin_log c join student s on s.id = c.student_id
                  left join message_send m on m.id = c.message_send_id
                  left join message_send rs on rs.resend_of = m.id
                  left join tenant_member tm on tm.id = c.checked_by
                 where c.checked_at >= ? and c.checked_at < ?
                 order by c.checked_at desc limit 500
                """)
            .params(from, to)
            .query(
                (rs, i) ->
                    new EventRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("student_id", UUID.class),
                        rs.getString("student_no"),
                        rs.getString("name"),
                        rs.getString("grade"),
                        rs.getString("direction"),
                        rs.getString("method"),
                        instant(rs.getTimestamp("checked_at")),
                        rs.getString("notify_status"),
                        rs.getString("notify_message"),
                        rs.getString("message_status"),
                        rs.getString("error_message"),
                        rs.getString("display_name"),
                        rs.getObject("message_send_id", UUID.class),
                        rs.getBoolean("resendable"),
                        rs.getBoolean("resent")))
            .list();
    long enrolled =
        jdbc.sql("select count(*) from student where status = 'ENROLLED'")
            .query(Long.class)
            .single();
    int arrived = (int) students.stream().filter(b -> b.checkInAt() != null).count();
    int present = (int) students.stream().filter(b -> "IN".equals(b.state())).count();
    int left = (int) students.stream().filter(b -> "OUT".equals(b.state())).count();
    return new Board(
        day, (int) enrolled, arrived, present, left, settings.load().channel(), students, events);
  }

  /** 잘못 누른 기록 삭제 (이미 보낸 알림은 취소되지 않는다) */
  @DeleteMapping("/checkins/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.ATTENDANCE_WRITE);
    if (jdbc.sql("delete from checkin_log where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }

  // =====================================================================
  /** 등원: 오늘 아직 끝나지 않은 수업에 출석(시작 10분 경과 후면 지각). 이미 입력된 출결은 그대로 둔다 */
  private List<LessonMark> markArrival(CurrentUser user, UUID studentId) {
    LocalDate today = LocalDate.now(KST);
    lessonCalendar.ensure(today, today); // 시간표로 오늘 회차가 아직 안 만들어졌을 수 있다
    return jdbc.sql(
            """
            with ins as (
              insert into attendance (tenant_id, lesson_id, student_id, status, memo, checked_by)
              select l.tenant_id, l.id, ?, case when now() <= l.starts_at + interval '10 minutes' then 'PRESENT' else 'LATE' end, ?, ?
                from lesson l
                join lesson_roster lr on lr.lesson_id = l.id and lr.student_id = ? -- 반 수강 또는 개인 수업시간
                join student st on st.id = lr.student_id and st.status = 'ENROLLED' -- 재원생만 수업 출결에 기록
               where l.status <> 'CANCELED' and l.starts_at >= ? and l.starts_at < ? and l.ends_at > now()
              on conflict (lesson_id, student_id) do nothing
              returning lesson_id, status)
            select coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end), ins.status from ins join lesson l on l.id = ins.lesson_id
              left join class_group cg on cg.id = l.class_group_id order by l.starts_at
            """)
        .params(
            studentId,
            AUTO_MEMO,
            user.memberId(),
            studentId,
            startOf(today),
            startOf(today.plusDays(1)))
        .query((rs, i) -> new LessonMark(rs.getString(1), rs.getString(2)))
        .list();
  }

  /**
   * 하원: 진행 중인 수업(끝나기 10분 전보다 이르면)은 조퇴로 바꾸고, 아직 시작하지 않은 수업에 등원으로 자동 기록한 출석은 지운다(다시 등원하면 새로 기록된다).
   */
  private List<LessonMark> markLeave(UUID studentId) {
    LocalDate today = LocalDate.now(KST);
    jdbc.sql(
            """
            delete from attendance a using lesson l
             where a.lesson_id = l.id and a.student_id = ? and a.memo = ? and l.starts_at > now() and l.starts_at < ?
            """)
        .params(studentId, AUTO_MEMO, startOf(today.plusDays(1)))
        .update();
    return jdbc.sql(
            """
            with upd as (
              update attendance a set status = 'EARLY_LEAVE', updated_at = now()
                from lesson l
               where a.lesson_id = l.id and a.student_id = ? and a.status in ('PRESENT', 'LATE')
                 and l.starts_at <= now() and l.ends_at > now() + interval '10 minutes'
              returning a.lesson_id, a.status)
            select coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end), upd.status from upd join lesson l on l.id = upd.lesson_id
              left join class_group cg on cg.id = l.class_group_id
            """)
        .param(studentId)
        .query((rs, i) -> new LessonMark(rs.getString(1), rs.getString(2)))
        .list();
  }

  /**
   * @return [notify_status, notify_message, message_send_id]
   */
  private String[] notifyGuardian(
      CurrentUser user, UUID studentId, String studentName, String direction, Instant checkedAt) {
    CheckinNotifySettings.Setting setting = settings.load();
    if ("NONE".equals(setting.channel())) {
      return new String[] {"OFF", null, null};
    }
    var guardians =
        jdbc.sql(
                """
                select g.id, g.phone_enc, g.phone_hash from student_guardian sg join guardian g on g.id = sg.guardian_id
                 where sg.student_id = ? and g.receive_info order by sg.is_primary desc limit 1
                """)
            .param(studentId)
            .query()
            .listOfRows();
    if (guardians.isEmpty()) {
      return new String[] {"SKIPPED", "알림을 받을 보호자 연락처가 없습니다", null};
    }
    Map<String, Object> g = guardians.getFirst();
    boolean in = "IN".equals(direction);
    String academy =
        jdbc.sql("select name from tenant where id = ?")
            .param(user.tenantId())
            .query(String.class)
            .optional()
            .orElse("");
    var local = checkedAt.atZone(KST);
    AutoMessages.Result result =
        autoMessages.enqueue(
            user.tenantId(),
            user.memberId(),
            new AutoMessages.Request(
                in ? "CHECK_IN" : "CHECK_OUT",
                "ALIMTALK".equals(setting.channel())
                    ? AutoMessages.Channel.ALIMTALK
                    : AutoMessages.Channel.SMS,
                in ? setting.checkInTemplateCode() : setting.checkOutTemplateCode(),
                (in ? "등원 알림 · " : "하원 알림 · ") + studentName,
                studentName + " 보호자",
                in ? setting.checkInContent() : setting.checkOutContent(),
                Map.of(
                    "학생명",
                    studentName,
                    "학원명",
                    academy,
                    "시각",
                    TIME.format(local),
                    "날짜",
                    DATE.format(local),
                    "구분",
                    in ? "등원" : "하원"),
                new AutoMessages.Recipient(
                    studentId,
                    (UUID) g.get("id"),
                    cipher.decrypt((byte[]) g.get("phone_enc")).replaceAll("\\D", ""),
                    (String) g.get("phone_hash"))));
    return result.queued()
        ? new String[] {"QUEUED", null, result.sendId().toString()}
        : new String[] {"SKIPPED", result.skipReason(), null};
  }

  private Map<String, Object> enrolledStudent(String studentNo) {
    String no = studentNo == null ? "" : studentNo.strip();
    Map<String, Object> s =
        jdbc
            .sql(
                "select id, student_no, name, grade, status, branch_id from student where student_no = ?")
            .param(no)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(
                () -> new BusinessException(ErrorCode.NOT_FOUND, "학생 번호 " + no + "번을 찾을 수 없습니다."));
    if (!"ENROLLED".equals(s.get("status"))) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, s.get("name") + " 학생은 재원 중이 아닙니다. 데스크에 문의하세요.");
    }
    return s;
  }

  private Map<String, Object> lastToday(UUID studentId) {
    return jdbc
        .sql(
            "select direction, checked_at from checkin_log where student_id = ? and checked_at >= ? order by checked_at desc limit 1")
        .params(studentId, startOf(LocalDate.now(KST)))
        .query()
        .listOfRows()
        .stream()
        .findFirst()
        .orElse(null);
  }

  /** 알림 표시: 꺼짐 / 건너뜀 / 발송 중 / 발송 완료 / 발송 실패 */
  static String notifyLabel(String notifyStatus, String messageStatus) {
    if ("OFF".equals(notifyStatus)) {
      return "OFF";
    }
    if ("SKIPPED".equals(notifyStatus) || messageStatus == null) {
      return "SKIPPED";
    }
    return switch (messageStatus) {
      case "DONE" -> "SENT";
      case "FAILED", "CANCELED" -> "FAILED";
      default -> "SENDING";
    };
  }

  private static OffsetDateTime startOf(LocalDate day) {
    return day.atStartOfDay(KST).toOffsetDateTime();
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
