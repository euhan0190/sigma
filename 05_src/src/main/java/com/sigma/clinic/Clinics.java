package com.sigma.clinic;

import com.sigma.messaging.AutoMessages;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 클리닉 공통: 설정·책상·신청 조회, 겹침 검사, 참석 여부 계산, 확정 문자. 호출자의 학원 트랜잭션 안에서 쓴다 (RLS). */
@Component
class Clinics {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");
  static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M/d(E)", Locale.KOREAN);

  static final String DEFAULT_CONTENT = "[#{학원명}] #{학생명} 학생 클리닉 신청이 확정되었습니다.\n#{일정}";

  record Setting(
      boolean portalOpen,
      int gridRows,
      int gridCols,
      boolean notifyOnConfirm,
      String notifyTarget,
      String confirmContent,
      String notice,
      List<Integer> openDays) {}

  /**
   * @param kind DESK 신청 가능한 책상 / LABEL 배치 안내 텍스트 (선생님 책상·칠판·출입문 등, 신청 불가)
   * @param deskNo 책상 번호 (LABEL이면 null)
   * @param label 텍스트 (DESK면 null)
   */
  record Desk(UUID id, String kind, Integer deskNo, String label, int row, int col) {}

  /** 신청 단위 (30분). 요일별로 지정한 신청 가능 시간(from ~ to) 안에서 만든다 */
  record Slot(LocalDate date, String startTime, String endTime) {}

  /** 요일별 신청 가능 시간 (clinic_open_hour). ISO 1=월 ~ 7=일 */
  record OpenHour(int dayOfWeek, String startTime, String endTime) {}

  /** 요일별 수업시간표 범위 (그날 첫 시작 ~ 마지막 끝). 요일을 켤 때 기본 시간으로 쓴다 */
  record DayHours(LocalDate date, int dayOfWeek, String startTime, String endTime) {}

  static final int UNIT_MINUTES = 30;
  private static final LocalTime DEFAULT_START = LocalTime.of(14, 0);
  private static final LocalTime DEFAULT_END = LocalTime.of(22, 0);

  /**
   * @param attendance UPCOMING 예정 / WAITING 시작했지만 아직 등원 기록 없음 / ATTENDED 참석 / ABSENT 불참 / null(취소)
   * @param checkins 그날 등하원 기록 (예: "등원 15:02 · 하원 16:40")
   */
  record Booking(
      UUID id,
      UUID studentId,
      String studentName,
      String studentNo,
      String grade,
      UUID deskId,
      Integer deskNo,
      LocalDate date,
      String startTime,
      String endTime,
      String status,
      String source,
      String memo,
      Instant confirmedAt,
      Instant createdAt,
      String attendance,
      String checkins) {}

  record ConfirmResult(int confirmed, int messagesQueued, List<String> skipped) {}

  private final JdbcClient jdbc;
  private final AutoMessages autoMessages;
  private final PiiCipher cipher;

  Clinics(DataSource dataSource, AutoMessages autoMessages, PiiCipher cipher) {
    this.jdbc = JdbcClient.create(dataSource);
    this.autoMessages = autoMessages;
    this.cipher = cipher;
  }

  JdbcClient jdbc() {
    return jdbc;
  }

  // ---------------------------------------------------------------------
  // 설정·책상·시간
  // ---------------------------------------------------------------------

  Setting setting() {
    return jdbc.sql(
            """
            select portal_open, grid_rows, grid_cols, notify_on_confirm, notify_target, confirm_content, notice,
                   array(select day_of_week from clinic_open_hour order by day_of_week)
              from clinic_setting
            """)
        .query(
            (rs, i) ->
                new Setting(
                    rs.getBoolean(1),
                    rs.getInt(2),
                    rs.getInt(3),
                    rs.getBoolean(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                    days(rs.getArray(8))))
        .optional()
        .orElse(new Setting(false, 3, 3, true, "GUARDIAN", DEFAULT_CONTENT, null, List.of()));
  }

  /** 설정 행이 없으면 기본값으로 만든다 */
  void ensureSetting(UUID tenantId) {
    jdbc.sql("insert into clinic_setting (tenant_id) values (?) on conflict (tenant_id) do nothing")
        .param(tenantId)
        .update();
  }

  List<Desk> desks() {
    return jdbc.sql(
            """
            select id, kind, desk_no, label, grid_row, grid_col from clinic_desk where active
             order by kind, desk_no, grid_row, grid_col
            """)
        .query(
            (rs, i) ->
                new Desk(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    (Integer) rs.getObject(3),
                    rs.getString(4),
                    rs.getInt(5),
                    rs.getInt(6)))
        .list();
  }

  private static List<Integer> days(java.sql.Array a) throws java.sql.SQLException {
    if (a == null) {
      return List.of();
    }
    List<Integer> out = new ArrayList<>();
    for (Object o : (Object[]) a.getArray()) {
      out.add(((Number) o).intValue());
    }
    out.sort(null);
    return out;
  }

  /** 요일별 신청 가능 시간 (요일 순) */
  List<OpenHour> openHours() {
    return jdbc.sql(
            "select day_of_week, start_time, end_time from clinic_open_hour order by day_of_week")
        .query(
            (rs, i) ->
                new OpenHour(
                    rs.getInt(1),
                    HM.format(rs.getObject(2, LocalTime.class)),
                    HM.format(rs.getObject(3, LocalTime.class))))
        .list();
  }

  /** 그날 신청 가능 시간 [from, to]. 신청을 받지 않는 요일이면 null */
  LocalTime[] openWindow(LocalDate date) {
    int dow = date.getDayOfWeek().getValue();
    return openHours().stream()
        .filter(h -> h.dayOfWeek() == dow)
        .findFirst()
        .map(h -> new LocalTime[] {LocalTime.parse(h.startTime()), LocalTime.parse(h.endTime())})
        .orElse(null);
  }

  /**
   * 그날 수업시간표 범위 (요일을 켤 때 기본 시간): 그 요일 수업시간표(재원생 개인 수업시간 + 반 시간표, 그날 유효한 것)의 첫 시작 ~ 마지막 끝을 30분 단위로
   * 넓힌 것. 수업시간이 없으면 14:00~22:00
   */
  LocalTime[] window(LocalDate date) {
    int dow = date.getDayOfWeek().getValue();
    var row =
        jdbc.sql(
                """
                select min(s), max(e) from (
                  select ss.start_time s, ss.end_time e from student_schedule ss
                    join student st on st.id = ss.student_id and st.status = 'ENROLLED'
                   where ss.day_of_week = ? and ss.valid_from <= ? and (ss.valid_to is null or ss.valid_to >= ?)
                  union all
                  select cs.start_time, cs.end_time from class_schedule cs
                   where cs.day_of_week = ? and cs.valid_from <= ? and (cs.valid_to is null or cs.valid_to >= ?)
                ) x
                """)
            .params(dow, date, date, dow, date, date)
            .query()
            .singleRow();
    LocalTime start = (LocalTime) toTime(row.get("min"));
    LocalTime end = (LocalTime) toTime(row.get("max"));
    if (start == null || end == null) {
      return new LocalTime[] {DEFAULT_START, DEFAULT_END};
    }
    int s = start.getHour() * 60 + start.getMinute();
    int e = end.getHour() * 60 + end.getMinute();
    s = s / UNIT_MINUTES * UNIT_MINUTES;
    e = Math.min((e + UNIT_MINUTES - 1) / UNIT_MINUTES * UNIT_MINUTES, 24 * 60 - UNIT_MINUTES);
    return new LocalTime[] {LocalTime.of(s / 60, s % 60), LocalTime.of(e / 60, e % 60)};
  }

  private static Object toTime(Object o) {
    return o instanceof java.sql.Time t ? t.toLocalTime() : o;
  }

  /** 기간 안에서 신청 가능한 요일의 30분 단위 시간 (요일별 from ~ to) */
  List<Slot> slots(LocalDate from, LocalDate to) {
    Map<Integer, OpenHour> open = new HashMap<>();
    openHours().forEach(h -> open.put(h.dayOfWeek(), h));
    List<Slot> out = new ArrayList<>();
    if (open.isEmpty()) {
      return out;
    }
    for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
      OpenHour h = open.get(d.getDayOfWeek().getValue());
      if (h == null) {
        continue;
      }
      LocalTime[] w = {LocalTime.parse(h.startTime()), LocalTime.parse(h.endTime())};
      for (LocalTime t = w[0]; t.isBefore(w[1]); t = t.plusMinutes(UNIT_MINUTES)) {
        out.add(new Slot(d, HM.format(t), HM.format(t.plusMinutes(UNIT_MINUTES))));
        if (t.plusMinutes(UNIT_MINUTES).equals(LocalTime.MIDNIGHT)) {
          break;
        }
      }
    }
    return out;
  }

  /** 앞으로 7일의 요일별 수업시간표 범위 (설정 화면에서 요일을 켤 때 기본 시간) */
  List<DayHours> weekHours(LocalDate from) {
    List<DayHours> out = new ArrayList<>();
    for (int i = 0; i < 7; i++) {
      LocalDate d = from.plusDays(i);
      LocalTime[] w = window(d);
      out.add(new DayHours(d, d.getDayOfWeek().getValue(), HM.format(w[0]), HM.format(w[1])));
    }
    out.sort((a, b) -> a.dayOfWeek() - b.dayOfWeek());
    return out;
  }

  /** 학부모 신청 시간 확인: 신청 가능 요일, 30분 단위, 그 요일 신청 가능 시간(from ~ to) 안 */
  void requireOpenTime(LocalDate date, LocalTime start, LocalTime end) {
    LocalTime[] w = openWindow(date);
    if (w == null) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, day(date) + "은 클리닉을 신청할 수 없는 요일입니다.");
    }
    if (start.getMinute() % UNIT_MINUTES != 0 || end.getMinute() % UNIT_MINUTES != 0) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "클리닉은 30분 단위로 신청합니다.");
    }
    if (!end.isAfter(start) || start.isBefore(w[0]) || end.isAfter(w[1])) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED,
          day(date) + " " + HM.format(start) + "은 신청할 수 없는 시간입니다. ("
              + HM.format(w[0]) + "~" + HM.format(w[1]) + " 안에서 고르세요)");
    }
  }

  // ---------------------------------------------------------------------
  // 신청 조회
  // ---------------------------------------------------------------------

  List<Booking> bookings(LocalDate from, LocalDate to, UUID studentId, boolean withCanceled) {
    StringBuilder sql =
        new StringBuilder(
            """
            select b.id, b.student_id, s.name, s.student_no, s.grade, b.desk_id, d.desk_no, b.booking_date,
                   b.start_time, b.end_time, b.status, b.source, b.memo, b.confirmed_at, b.created_at
              from clinic_booking b join student s on s.id = b.student_id
              left join clinic_desk d on d.id = b.desk_id
             where b.booking_date between ? and ?
            """);
    List<Object> params = new ArrayList<>(List.of(from, to));
    if (studentId != null) {
      sql.append(" and b.student_id = ?");
      params.add(studentId);
    }
    if (!withCanceled) {
      sql.append(" and b.status <> 'CANCELED'");
    }
    sql.append(" order by b.booking_date, b.start_time, d.desk_no nulls last, s.name");
    List<Booking> rows =
        jdbc.sql(sql.toString())
            .params(params)
            .query(
                (rs, i) ->
                    new Booking(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getObject(6, UUID.class),
                        (Integer) rs.getObject(7),
                        rs.getObject(8, LocalDate.class),
                        HM.format(rs.getObject(9, LocalTime.class)),
                        HM.format(rs.getObject(10, LocalTime.class)),
                        rs.getString(11),
                        rs.getString(12),
                        rs.getString(13),
                        toInstant(rs.getTimestamp(14)),
                        toInstant(rs.getTimestamp(15)),
                        null,
                        null))
            .list();
    return withAttendance(rows);
  }

  Booking booking(UUID id) {
    return jdbc.sql("select booking_date from clinic_booking where id = ?")
        .param(id)
        .query(LocalDate.class)
        .optional()
        .flatMap(
            d -> bookings(d, d, null, true).stream().filter(b -> b.id().equals(id)).findFirst())
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "클리닉 신청을 찾을 수 없습니다."));
  }

  // ---------------------------------------------------------------------
  // 겹침 검사
  // ---------------------------------------------------------------------

  /** 같은 날 신청을 동시에 넣거나 옮길 때 책상 겹침 검사가 엇갈리지 않게 날짜 단위로 잠근다 */
  void lock(UUID tenantId, LocalDate date) {
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("clinic:" + tenantId + ":" + date)
        .query()
        .listOfRows();
  }

  void requireDesk(UUID deskId) {
    boolean ok =
        jdbc.sql(
                "select exists (select 1 from clinic_desk where id = ? and active and kind = 'DESK')")
            .param(deskId)
            .query(Boolean.class)
            .single();
    if (!ok) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "책상을 찾을 수 없습니다.");
    }
  }

  /** 책상이 그 시간에 비어 있는지, 학생이 같은 시간에 다른 신청이 없는지 확인한다 */
  void checkFree(
      UUID studentId, UUID deskId, LocalDate date, LocalTime start, LocalTime end, UUID exceptId) {
    UUID except = exceptId != null ? exceptId : new UUID(0, 0);
    if (deskId != null) {
      Integer deskNo =
          jdbc.sql(
                  """
                  select d.desk_no from clinic_booking b join clinic_desk d on d.id = b.desk_id
                   where b.desk_id = ? and b.booking_date = ? and b.status <> 'CANCELED' and b.id <> ?
                     and b.start_time < ? and b.end_time > ? limit 1
                  """)
              .params(deskId, date, except, end, start)
              .query(Integer.class)
              .optional()
              .orElse(null);
      if (deskNo != null) {
        throw new BusinessException(
            ErrorCode.CONFLICT,
            deskNo + "번 책상은 " + day(date) + " " + HM.format(start) + "에 이미 신청되었습니다.");
      }
    }
    boolean mine =
        jdbc.sql(
                """
                select exists (select 1 from clinic_booking
                                where student_id = ? and booking_date = ? and status <> 'CANCELED' and id <> ?
                                  and start_time < ? and end_time > ?)
                """)
            .params(studentId, date, except, end, start)
            .query(Boolean.class)
            .single();
    if (mine) {
      throw new BusinessException(
          ErrorCode.CONFLICT, day(date) + " " + HM.format(start) + "에 이미 신청한 클리닉이 있습니다.");
    }
  }

  // ---------------------------------------------------------------------
  // 확정 + 문자
  // ---------------------------------------------------------------------

  /**
   * 신청(REQUESTED)을 확정한다. notify면 학생별로 확정한 일정을 모아 한 통씩 보낸다.
   *
   * @param content 이번에 보낼 본문 (비우면 설정의 확정 문자)
   */
  ConfirmResult confirm(CurrentUser user, Collection<UUID> ids, boolean notify, String content) {
    if (ids.isEmpty()) {
      return new ConfirmResult(0, 0, List.of());
    }
    List<UUID> confirmed =
        jdbc.sql(
                """
                update clinic_booking set status = 'CONFIRMED', confirmed_by = ?, confirmed_at = now()
                 where id = any (?) and status = 'REQUESTED' returning id
                """)
            .params(user.memberId(), ids.toArray(UUID[]::new))
            .query(UUID.class)
            .list();
    if (!notify || confirmed.isEmpty()) {
      return new ConfirmResult(confirmed.size(), 0, List.of());
    }
    Setting setting = setting();
    String body = content == null || content.isBlank() ? setting.confirmContent() : content.strip();
    // 학생별로 묶는다 (같은 학생의 여러 타임은 한 통)
    Map<UUID, List<Booking>> byStudent = new LinkedHashMap<>();
    for (UUID id : confirmed) {
      Booking b = booking(id);
      byStudent.computeIfAbsent(b.studentId(), k -> new ArrayList<>()).add(b);
    }
    String academy =
        jdbc.sql("select name from tenant where id = ?")
            .param(user.tenantId())
            .query(String.class)
            .optional()
            .orElse("");
    int queued = 0;
    List<String> skipped = new ArrayList<>();
    for (var e : byStudent.entrySet()) {
      List<Booking> list = e.getValue();
      list.sort((a, b) -> (a.date() + a.startTime()).compareTo(b.date() + b.startTime()));
      Booking first = list.getFirst();
      List<String> lines = new ArrayList<>();
      for (Booking b : list) {
        lines.add(
            day(b.date())
                + " "
                + b.startTime()
                + "~"
                + b.endTime()
                + (b.deskNo() != null ? " · " + b.deskNo() + "번 책상" : ""));
      }
      Map<String, String> vars = new HashMap<>();
      vars.put("학생명", first.studentName());
      vars.put("학원명", academy);
      vars.put("일정", String.join("\n", lines));
      vars.put("날짜", day(first.date()));
      vars.put("시간", first.startTime() + "~" + first.endTime());
      vars.put("책상", first.deskNo() != null ? first.deskNo() + "번" : "");
      List<AutoMessages.Recipient> recipients = recipients(e.getKey(), setting.notifyTarget());
      if (recipients.isEmpty()) {
        skipped.add(first.studentName() + ": 받을 연락처가 없습니다");
        continue;
      }
      for (AutoMessages.Recipient to : recipients) {
        AutoMessages.Result r =
            autoMessages.enqueue(
                user.tenantId(),
                user.memberId(),
                new AutoMessages.Request(
                    "CLINIC_CONFIRM",
                    AutoMessages.Channel.SMS,
                    null,
                    "클리닉 확정 · " + first.studentName(),
                    first.studentName() + (to.guardianId() != null ? " 보호자" : " 학생"),
                    body,
                    vars,
                    to));
        if (r.queued()) {
          queued++;
          jdbc.sql("update clinic_booking set message_send_id = ? where id = any (?)")
              .params(r.sendId(), list.stream().map(Booking::id).toArray(UUID[]::new))
              .update();
        } else {
          skipped.add(first.studentName() + ": " + r.skipReason());
        }
      }
    }
    return new ConfirmResult(confirmed.size(), queued, skipped);
  }

  /** 확정 문자를 받을 사람: 보호자(정보성 수신 동의, 대표 보호자 먼저 1명)·학생 본인 휴대폰 */
  private List<AutoMessages.Recipient> recipients(UUID studentId, String target) {
    List<AutoMessages.Recipient> list = new ArrayList<>();
    if (!"STUDENT".equals(target)) {
      jdbc.sql(
              """
              select g.id, g.phone_enc, g.phone_hash from student_guardian sg join guardian g on g.id = sg.guardian_id
               where sg.student_id = ? and g.receive_info order by sg.is_primary desc limit 1
              """)
          .param(studentId)
          .query()
          .listOfRows()
          .forEach(
              g ->
                  list.add(
                      new AutoMessages.Recipient(
                          studentId,
                          (UUID) g.get("id"),
                          cipher.decrypt((byte[]) g.get("phone_enc")).replaceAll("\\D", ""),
                          (String) g.get("phone_hash"))));
    }
    if (!"GUARDIAN".equals(target)) {
      jdbc.sql("select phone_enc, phone_hash from student where id = ? and phone_enc is not null")
          .param(studentId)
          .query()
          .listOfRows()
          .forEach(
              s -> {
                String phone = cipher.decrypt((byte[]) s.get("phone_enc")).replaceAll("\\D", "");
                if (!phone.isBlank()) {
                  list.add(
                      new AutoMessages.Recipient(
                          studentId, null, phone, (String) s.get("phone_hash")));
                }
              });
    }
    return list;
  }

  // ---------------------------------------------------------------------
  // 참석 여부 (등하원 기록이 클리닉 시간과 조금이라도 겹치면 참석)
  // ---------------------------------------------------------------------

  private record Log(UUID studentId, LocalDateTime at, boolean in) {}

  private List<Booking> withAttendance(List<Booking> rows) {
    if (rows.isEmpty()) {
      return rows;
    }
    LocalDate min = rows.stream().map(Booking::date).min(LocalDate::compareTo).orElseThrow();
    LocalDate max = rows.stream().map(Booking::date).max(LocalDate::compareTo).orElseThrow();
    UUID[] students = rows.stream().map(Booking::studentId).distinct().toArray(UUID[]::new);
    List<Log> logs =
        jdbc.sql(
                """
                select student_id, checked_at, direction from checkin_log
                 where student_id = any (?) and checked_at >= ? and checked_at < ?
                 order by checked_at
                """)
            .params(
                students,
                Timestamp.from(min.atStartOfDay(KST).toInstant()),
                Timestamp.from(max.plusDays(1).atStartOfDay(KST).toInstant()))
            .query(
                (rs, i) ->
                    new Log(
                        rs.getObject(1, UUID.class),
                        LocalDateTime.ofInstant(rs.getTimestamp(2).toInstant(), KST),
                        "IN".equals(rs.getString(3))))
            .list();
    Map<String, List<Log>> byDay = new HashMap<>();
    for (Log l : logs) {
      byDay
          .computeIfAbsent(l.studentId() + "|" + l.at().toLocalDate(), k -> new ArrayList<>())
          .add(l);
    }
    LocalDateTime now = LocalDateTime.now(KST);
    List<Booking> out = new ArrayList<>(rows.size());
    for (Booking b : rows) {
      List<Log> day = byDay.getOrDefault(b.studentId() + "|" + b.date(), List.of());
      String attendance = null;
      if (!"CANCELED".equals(b.status())) {
        LocalDateTime start = b.date().atTime(LocalTime.parse(b.startTime()));
        LocalDateTime end = b.date().atTime(LocalTime.parse(b.endTime()));
        if (overlaps(day, b.date(), start, end, now)) {
          attendance = "ATTENDED";
        } else if (now.isBefore(start)) {
          attendance = "UPCOMING";
        } else if (now.isBefore(end)) {
          attendance = "WAITING";
        } else {
          attendance = "ABSENT";
        }
      }
      List<String> texts = new ArrayList<>();
      for (Log l : day) {
        texts.add((l.in() ? "등원 " : "하원 ") + HM.format(l.at()));
      }
      out.add(
          new Booking(
              b.id(),
              b.studentId(),
              b.studentName(),
              b.studentNo(),
              b.grade(),
              b.deskId(),
              b.deskNo(),
              b.date(),
              b.startTime(),
              b.endTime(),
              b.status(),
              b.source(),
              b.memo(),
              b.confirmedAt(),
              b.createdAt(),
              attendance,
              texts.isEmpty() ? null : String.join(" · ", texts)));
    }
    return out;
  }

  /** 등원~하원 구간 중 하나라도 [start, end)와 겹치면 true. 하원 기록이 없으면 그날 끝(오늘이면 지금)까지 있었던 것으로 본다 */
  static boolean overlaps(
      List<Log> day, LocalDate date, LocalDateTime start, LocalDateTime end, LocalDateTime now) {
    LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();
    LocalDateTime open = null;
    List<LocalDateTime[]> ranges = new ArrayList<>();
    for (Log l : day) {
      if (l.in()) {
        if (open == null) {
          open = l.at();
        }
      } else {
        ranges.add(new LocalDateTime[] {open != null ? open : date.atStartOfDay(), l.at()});
        open = null;
      }
    }
    if (open != null) {
      ranges.add(new LocalDateTime[] {open, now.isBefore(dayEnd) ? now : dayEnd});
    }
    for (LocalDateTime[] r : ranges) {
      if (r[0].isBefore(end) && r[1].isAfter(start)) {
        return true;
      }
    }
    return false;
  }

  // ---------------------------------------------------------------------
  // 공통 변환
  // ---------------------------------------------------------------------

  static LocalTime time(String s, String label) {
    try {
      return LocalTime.parse(s == null ? "" : s.strip());
    } catch (DateTimeParseException e) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, label + " 시각이 올바르지 않습니다 (예: 15:00).");
    }
  }

  static String day(LocalDate d) {
    return DAY.format(d);
  }

  private static Instant toInstant(Timestamp t) {
    return t == null ? null : t.toInstant();
  }
}
