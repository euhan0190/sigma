package com.sigma.clinic;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 수업 관리 > 클리닉 (선생님 화면): 신청 가능 요일, 책상 배치, 신청 현황(책상별 이름·참석 여부), 확정(+문자), 대신 신청·시간 조정·취소. */
@RestController
@RequestMapping("/api/v1/academy/clinic")
class ClinicController {

  private static final int MAX_DAYS = 120;
  private static final ZoneId KST = Clinics.KST;

  record SettingInput(
      Boolean portalOpen,
      Boolean notifyOnConfirm,
      @Pattern(regexp = "GUARDIAN|STUDENT|BOTH") String notifyTarget,
      @Size(max = 1000, message = "확정 문자는 1000자까지 쓸 수 있습니다") String confirmContent,
      @Size(max = 500, message = "안내 문구는 500자까지 쓸 수 있습니다") String notice) {}

  /** 요일별 신청 가능 시간 (ISO 1=월 ~ 7=일, HH:mm, 30분 단위). 넣지 않은 요일은 신청을 받지 않는다 */
  record OpenHourInput(
      @NotNull @Min(1) @Max(7) Integer dayOfWeek,
      @NotNull(message = "시작 시각을 입력하세요") String startTime,
      @NotNull(message = "끝 시각을 입력하세요") String endTime) {}

  record OpenHoursInput(@NotNull @Size(max = 7) List<@NotNull @Valid OpenHourInput> hours) {}

  /**
   * @param open 요일별 신청 가능 시간 (신청을 받는 요일만)
   * @param suggested 앞으로 7일의 요일별 수업시간표 범위 (요일을 켤 때 기본 시간)
   */
  record OpenHours(List<Clinics.OpenHour> open, List<Clinics.DayHours> suggested) {}

  /** kind: DESK(번호 필수) / LABEL(텍스트 필수, 신청 불가). 비우면 DESK */
  record DeskInput(
      UUID id,
      @Pattern(regexp = "DESK|LABEL") String kind,
      @Min(1) @Max(999) Integer deskNo,
      @Size(max = 20, message = "텍스트는 20자까지 쓸 수 있습니다") String label,
      @Min(0) int row,
      @Min(0) int col) {

    boolean isLabel() {
      return "LABEL".equals(kind);
    }

    String name() {
      return isLabel() ? "'" + label + "' 칸" : deskNo + "번 책상";
    }
  }

  record LayoutInput(
      @Min(1) @Max(20) int gridRows,
      @Min(1) @Max(20) int gridCols,
      @NotNull @Size(max = 400) List<@Valid DeskInput> desks) {}

  record Layout(int gridRows, int gridCols, List<Clinics.Desk> desks) {}

  record BookingInput(
      UUID studentId,
      @NotNull(message = "날짜를 고르세요") LocalDate date,
      String startTime,
      String endTime,
      UUID deskId,
      @Size(max = 500) String memo,
      Boolean confirm,
      Boolean sendMessage) {}

  record ConfirmInput(
      @NotEmpty(message = "확정할 신청을 고르세요") @Size(max = 500) List<UUID> ids,
      Boolean sendMessage,
      @Size(max = 1000) String content) {}

  record Board(
      Clinics.Setting setting,
      List<Clinics.Desk> desks,
      List<Clinics.Slot> slots,
      List<Clinics.Booking> bookings) {}

  private final Clinics clinics;
  private final JdbcClient jdbc;
  private final AccessGuard guard;

  ClinicController(Clinics clinics, AccessGuard guard) {
    this.clinics = clinics;
    this.jdbc = clinics.jdbc();
    this.guard = guard;
  }

  // ---------------------------------------------------------------------
  // 설정
  // ---------------------------------------------------------------------

  @GetMapping("/settings")
  @Transactional(readOnly = true)
  Clinics.Setting settings() {
    guard.read(Permission.CLASS_READ);
    return clinics.setting();
  }

  @PutMapping("/settings")
  @Transactional
  Clinics.Setting saveSettings(@Valid @RequestBody SettingInput r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    clinics.ensureSetting(user.tenantId());
    String content =
        r.confirmContent() == null || r.confirmContent().isBlank()
            ? Clinics.DEFAULT_CONTENT
            : r.confirmContent().strip();
    jdbc.sql(
            """
            update clinic_setting set portal_open = ?, notify_on_confirm = ?, notify_target = ?, confirm_content = ?,
                   notice = ?
            """)
        .params(
            Boolean.TRUE.equals(r.portalOpen()),
            !Boolean.FALSE.equals(r.notifyOnConfirm()),
            r.notifyTarget() != null ? r.notifyTarget() : "GUARDIAN",
            content,
            r.notice() == null || r.notice().isBlank() ? null : r.notice().strip())
        .update();
    return clinics.setting();
  }

  /** 요일별 신청 가능 시간과 요일별 수업시간표 범위 (앞으로 7일 기준) */
  @GetMapping("/open-hours")
  @Transactional(readOnly = true)
  OpenHours openHours() {
    guard.read(Permission.CLASS_READ);
    return new OpenHours(clinics.openHours(), clinics.weekHours(LocalDate.now(KST)));
  }

  /** 요일별 신청 가능 시간을 통째로 바꾼다 (보내지 않은 요일은 닫힌다) */
  @PutMapping("/open-hours")
  @Transactional
  OpenHours putOpenHours(@Valid @RequestBody OpenHoursInput r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    clinics.ensureSetting(user.tenantId());
    Set<Integer> seen = new HashSet<>();
    String[] week = {"", "월", "화", "수", "목", "금", "토", "일"};
    for (OpenHourInput h : r.hours()) {
      String day = week[h.dayOfWeek()] + "요일";
      if (!seen.add(h.dayOfWeek())) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, day + "이 두 번 들어 있습니다.");
      }
      LocalTime start = Clinics.time(h.startTime(), day + " 시작");
      LocalTime end = Clinics.time(h.endTime(), day + " 끝");
      if (start.getMinute() % Clinics.UNIT_MINUTES != 0
          || end.getMinute() % Clinics.UNIT_MINUTES != 0
          || start.getSecond() != 0
          || end.getSecond() != 0) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, day + " 시간은 30분 단위로 정하세요 (예: 15:00, 15:30).");
      }
      if (!end.isAfter(start)) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, day + " 끝 시각은 시작 시각보다 늦어야 합니다.");
      }
    }
    jdbc.sql("delete from clinic_open_hour").update();
    for (OpenHourInput h : r.hours()) {
      jdbc.sql(
              "insert into clinic_open_hour (tenant_id, day_of_week, start_time, end_time) values (?, ?, ?, ?)")
          .params(
              user.tenantId(),
              h.dayOfWeek(),
              Clinics.time(h.startTime(), "시작"),
              Clinics.time(h.endTime(), "끝"))
          .update();
    }
    return openHours();
  }

  // ---------------------------------------------------------------------
  // 책상 배치
  // ---------------------------------------------------------------------

  @GetMapping("/layout")
  @Transactional(readOnly = true)
  Layout layout() {
    guard.read(Permission.CLASS_READ);
    Clinics.Setting s = clinics.setting();
    return new Layout(s.gridRows(), s.gridCols(), clinics.desks());
  }

  /** 배치를 통째로 저장한다. 목록에서 빠진 책상은 지운다 (앞으로 신청이 있으면 막는다) */
  @PutMapping("/layout")
  @Transactional
  Layout saveLayout(@Valid @RequestBody LayoutInput r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    Set<Integer> numbers = new HashSet<>();
    Set<String> cells = new HashSet<>();
    for (DeskInput d : r.desks()) {
      if (d.isLabel() ? d.label() == null || d.label().isBlank() : d.deskNo() == null) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, d.isLabel() ? "텍스트 칸에 글자를 입력하세요." : "책상 번호를 입력하세요.");
      }
      if (d.row() >= r.gridRows() || d.col() >= r.gridCols()) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, d.name() + "이 배치 범위 밖에 있습니다. 행·열 수를 늘리거나 옮기세요.");
      }
      if (!d.isLabel() && !numbers.add(d.deskNo())) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, d.deskNo() + "번 책상이 두 개 있습니다.");
      }
      if (!cells.add(d.row() + ":" + d.col())) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "한 칸에 두 개를 놓을 수 없습니다.");
      }
    }
    clinics.ensureSetting(user.tenantId());
    jdbc.sql("update clinic_setting set grid_rows = ?, grid_cols = ?")
        .params(r.gridRows(), r.gridCols())
        .update();

    UUID[] kept =
        r.desks().stream().map(DeskInput::id).filter(id -> id != null).toArray(UUID[]::new);
    LocalDate today = LocalDate.now(KST);
    List<Integer> busy =
        jdbc.sql(
                """
                select distinct d.desk_no from clinic_desk d join clinic_booking b on b.desk_id = d.id
                 where not (d.id = any (?)) and d.kind = 'DESK' and b.status <> 'CANCELED' and b.booking_date >= ?
                 order by 1
                """)
            .params(kept, today)
            .query(Integer.class)
            .list();
    if (!busy.isEmpty()) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE,
          busy.stream().map(n -> n + "번").reduce((a, b) -> a + ", " + b).orElse("")
              + " 책상에 앞으로의 신청이 있어 지울 수 없습니다. 신청을 다른 책상으로 옮긴 뒤 지우세요.");
    }
    jdbc.sql("delete from clinic_desk where not (id = any (?))").param(kept).update();
    for (DeskInput d : r.desks()) {
      String kind = d.isLabel() ? "LABEL" : "DESK";
      Integer deskNo = d.isLabel() ? null : d.deskNo();
      String label = d.isLabel() ? d.label().strip() : null;
      // 신청이 걸린 책상을 텍스트 칸으로 바꾸면 그 신청은 책상 미지정이 된다 (앞으로의 신청이 있으면 막는다)
      if (d.id() != null && d.isLabel()) {
        requireNoUpcoming(d.id(), today);
      }
      int n =
          d.id() == null
              ? 0
              : jdbc.sql(
                      "update clinic_desk set kind = ?, desk_no = ?, label = ?, grid_row = ?, grid_col = ?, active = true where id = ?")
                  .params(kind, deskNo, label, d.row(), d.col(), d.id())
                  .update();
      if (n == 0) {
        jdbc.sql(
                "insert into clinic_desk (tenant_id, kind, desk_no, label, grid_row, grid_col) values (?, ?, ?, ?, ?, ?)")
            .params(user.tenantId(), kind, deskNo, label, d.row(), d.col())
            .update();
      }
    }
    // 번호·칸 중복은 커밋 때 검사되므로 여기서 미리 확인해 409 대신 500이 나지 않게 한다
    jdbc.sql("set constraints all immediate").update();
    return layout();
  }

  // ---------------------------------------------------------------------
  // 신청 가능 시간 (요일만 지정, 30분 단위로 계산)
  // ---------------------------------------------------------------------

  @GetMapping("/slots")
  @Transactional(readOnly = true)
  List<Clinics.Slot> slots(@RequestParam LocalDate from, @RequestParam LocalDate to) {
    guard.read(Permission.CLASS_READ);
    checkRange(from, to);
    return clinics.slots(from, to);
  }

  // ---------------------------------------------------------------------
  // 신청 현황
  // ---------------------------------------------------------------------

  /** 기간의 신청 가능 시간·책상·신청(참석 여부 포함)을 한 번에 */
  @GetMapping("/board")
  @Transactional(readOnly = true)
  Board board(
      @RequestParam LocalDate from,
      @RequestParam LocalDate to,
      @RequestParam(defaultValue = "false") boolean withCanceled) {
    guard.read(Permission.CLASS_READ);
    checkRange(from, to);
    return new Board(
        clinics.setting(),
        clinics.desks(),
        clinics.slots(from, to),
        clinics.bookings(from, to, null, withCanceled));
  }

  /** 선생님이 대신 신청 (시간은 자유롭게, 바로 확정할 수 있다) */
  @PostMapping("/bookings")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Map<String, Object> create(@Valid @RequestBody BookingInput r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    if (r.studentId() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학생을 고르세요.");
    }
    boolean enrolled =
        jdbc.sql("select exists (select 1 from student where id = ? and status <> 'WITHDRAWN')")
            .param(r.studentId())
            .query(Boolean.class)
            .single();
    if (!enrolled) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
    LocalTime[] t = times(r);
    if (r.deskId() != null) {
      clinics.requireDesk(r.deskId());
    }
    clinics.lock(user.tenantId(), r.date());
    clinics.checkFree(r.studentId(), r.deskId(), r.date(), t[0], t[1], null);
    UUID id =
        jdbc.sql(
                """
                insert into clinic_booking (tenant_id, student_id, desk_id, booking_date, start_time, end_time, status,
                                            source, memo, requested_by)
                values (?, ?, ?, ?, ?, ?, 'REQUESTED', 'STAFF', ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                r.studentId(),
                r.deskId(),
                r.date(),
                t[0],
                t[1],
                blankToNull(r.memo()),
                user.userId())
            .query(UUID.class)
            .single();
    Clinics.ConfirmResult result =
        Boolean.TRUE.equals(r.confirm())
            ? clinics.confirm(user, List.of(id), Boolean.TRUE.equals(r.sendMessage()), null)
            : null;
    return result == null
        ? Map.of("id", id)
        : Map.of("id", id, "messagesQueued", result.messagesQueued(), "skipped", result.skipped());
  }

  /** 날짜·시간·책상 조정 (확정된 신청도 조정할 수 있다) */
  @PutMapping("/bookings/{id}")
  @Transactional
  Clinics.Booking update(@PathVariable UUID id, @Valid @RequestBody BookingInput r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    Clinics.Booking b = clinics.booking(id);
    if ("CANCELED".equals(b.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "취소된 신청은 고칠 수 없습니다.");
    }
    LocalTime[] t = times(r);
    if (r.deskId() != null) {
      clinics.requireDesk(r.deskId());
    }
    clinics.lock(user.tenantId(), r.date());
    clinics.checkFree(b.studentId(), r.deskId(), r.date(), t[0], t[1], id);
    jdbc.sql(
            """
            update clinic_booking set booking_date = ?, start_time = ?, end_time = ?, desk_id = ?, memo = ?
             where id = ?
            """)
        .params(r.date(), t[0], t[1], r.deskId(), blankToNull(r.memo()), id)
        .update();
    return clinics.booking(id);
  }

  @PostMapping("/bookings/confirm")
  @Transactional
  Clinics.ConfirmResult confirm(@Valid @RequestBody ConfirmInput r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    return clinics.confirm(user, r.ids(), Boolean.TRUE.equals(r.sendMessage()), r.content());
  }

  /** 확정 취소 → 다시 신청 상태 (학부모가 고칠 수 있게 된다) */
  @PostMapping("/bookings/{id}/unconfirm")
  @Transactional
  Clinics.Booking unconfirm(@PathVariable UUID id) {
    guard.write(Permission.CLASS_WRITE);
    int n =
        jdbc.sql(
                """
                update clinic_booking set status = 'REQUESTED', confirmed_by = null, confirmed_at = null
                 where id = ? and status = 'CONFIRMED'
                """)
            .param(id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "확정된 신청만 되돌릴 수 있습니다.");
    }
    return clinics.booking(id);
  }

  @PostMapping("/bookings/{id}/cancel")
  @Transactional
  Clinics.Booking cancel(@PathVariable UUID id) {
    guard.write(Permission.CLASS_WRITE);
    int n =
        jdbc.sql(
                "update clinic_booking set status = 'CANCELED', canceled_at = now() where id = ? and status <> 'CANCELED'")
            .param(id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 취소된 신청입니다.");
    }
    return clinics.booking(id);
  }

  @DeleteMapping("/bookings/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.CLASS_WRITE);
    if (jdbc.sql("delete from clinic_booking where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "클리닉 신청을 찾을 수 없습니다.");
    }
  }

  private void requireNoUpcoming(UUID deskId, LocalDate today) {
    Integer deskNo =
        jdbc.sql(
                """
                select d.desk_no from clinic_desk d
                 where d.id = ? and d.kind = 'DESK' and exists (
                   select 1 from clinic_booking b where b.desk_id = d.id and b.status <> 'CANCELED' and b.booking_date >= ?)
                """)
            .params(deskId, today)
            .query(Integer.class)
            .optional()
            .orElse(null);
    if (deskNo != null) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE,
          deskNo + "번 책상에 앞으로의 신청이 있어 텍스트 칸으로 바꿀 수 없습니다. 신청을 다른 책상으로 옮기세요.");
    }
  }

  // ---------------------------------------------------------------------

  private static LocalTime[] times(BookingInput r) {
    LocalTime start = Clinics.time(r.startTime(), "시작");
    LocalTime end =
        r.endTime() == null || r.endTime().isBlank()
            ? start.plusHours(1)
            : Clinics.time(r.endTime(), "끝나는");
    if (!end.isAfter(start)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "끝나는 시각이 시작 시각보다 늦어야 합니다.");
    }
    return new LocalTime[] {start, end};
  }

  private static void checkRange(LocalDate from, LocalDate to) {
    if (to.isBefore(from) || from.plusDays(MAX_DAYS).isBefore(to)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "조회 기간이 올바르지 않습니다.");
    }
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
