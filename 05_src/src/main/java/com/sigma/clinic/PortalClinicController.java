package com.sigma.clinic;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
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

/**
 * 학부모 포털 > 클리닉 신청. 1시간 단위 신청 가능 시간을 고르면 그 시간에 빈 책상만 고를 수 있다. 여러 타임을 한 번에 신청할 수 있고, 확정
 * 전(REQUESTED)에는 고쳐서 다시 신청하거나 취소할 수 있다. 다른 학생 이름은 보이지 않고 책상이 찼는지만 보인다.
 *
 * <p>보호자·학생 계정은 자기 자녀만, 학원 직원은 '학부모 화면 미리보기'로 읽기만 한다 (PortalController와 같은 규칙).
 */
@RestController
@RequestMapping("/api/v1/portal/children/{studentId}/clinic")
class PortalClinicController {

  private static final int DAYS_AHEAD = 28;
  private static final int DAYS_BACK = 14;

  record PortalSlot(LocalDate date, String startTime, String endTime, List<UUID> takenDeskIds) {}

  record PortalBooking(
      UUID id,
      LocalDate date,
      String startTime,
      String endTime,
      UUID deskId,
      Integer deskNo,
      String status,
      String attendance,
      boolean editable) {}

  record View(
      boolean open,
      String notice,
      int gridRows,
      int gridCols,
      List<Clinics.Desk> desks,
      List<PortalSlot> slots,
      List<PortalBooking> bookings) {}

  /** endTime을 비우면 30분. 30분 단위로 이어서 신청할 수 있다 */
  record Item(
      @NotNull(message = "날짜를 고르세요") LocalDate date,
      String startTime,
      String endTime,
      @NotNull(message = "책상을 고르세요") UUID deskId) {}

  record Apply(@NotEmpty(message = "신청할 시간을 고르세요") @Size(max = 20) List<@Valid Item> items) {}

  private final Clinics clinics;
  private final JdbcClient jdbc;
  private final AccessGuard guard;

  PortalClinicController(Clinics clinics, AccessGuard guard) {
    this.clinics = clinics;
    this.jdbc = clinics.jdbc();
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  View view(@PathVariable UUID studentId, @RequestParam(required = false) LocalDate from) {
    CurrentUser user = viewer();
    requireChild(user, studentId);
    Clinics.Setting s = clinics.setting();
    LocalDate today = LocalDate.now(Clinics.KST);
    LocalDate start = from != null && from.isAfter(today) ? from : today;
    LocalDate end = start.plusDays(DAYS_AHEAD);
    LocalDateTime now = LocalDateTime.now(Clinics.KST);

    // 시간대별로 찬 책상 (자기 신청 제외: 고칠 때 자기 자리를 고를 수 있게)
    List<Clinics.Booking> all = clinics.bookings(start, end, null, false);
    List<PortalSlot> slots = new ArrayList<>();
    if (s.portalOpen()) {
      for (Clinics.Slot slot : clinics.slots(start, end)) {
        LocalTime st = LocalTime.parse(slot.startTime());
        if (!slot.date().atTime(st).isAfter(now)) {
          continue; // 이미 시작한 시간은 신청할 수 없다
        }
        LocalTime et = LocalTime.parse(slot.endTime());
        List<UUID> desks =
            all.stream()
                .filter(b -> !b.studentId().equals(studentId))
                .filter(b -> b.date().equals(slot.date()) && b.deskId() != null)
                .filter(
                    b ->
                        LocalTime.parse(b.startTime()).isBefore(et)
                            && LocalTime.parse(b.endTime()).isAfter(st))
                .map(Clinics.Booking::deskId)
                .distinct()
                .toList();
        slots.add(new PortalSlot(slot.date(), slot.startTime(), slot.endTime(), desks));
      }
    }
    List<PortalBooking> mine =
        clinics.bookings(today.minusDays(DAYS_BACK), end, studentId, false).stream()
            .map(
                b ->
                    new PortalBooking(
                        b.id(),
                        b.date(),
                        b.startTime(),
                        b.endTime(),
                        b.deskId(),
                        b.deskNo(),
                        b.status(),
                        b.attendance(),
                        "REQUESTED".equals(b.status())
                            && b.date().atTime(LocalTime.parse(b.startTime())).isAfter(now)))
            .toList();
    return new View(
        s.portalOpen(),
        s.notice(),
        s.gridRows(),
        s.gridCols(),
        s.portalOpen() ? clinics.desks() : List.of(),
        slots,
        mine);
  }

  /** 여러 타임 한 번에 신청 (하나라도 안 되면 모두 취소) */
  @PostMapping("/bookings")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Map<String, Object> apply(@PathVariable UUID studentId, @Valid @RequestBody Apply r) {
    CurrentUser user = writer();
    requireChild(user, studentId);
    requireOpen();
    Set<String> seen = new HashSet<>();
    List<UUID> ids = new ArrayList<>();
    for (Item it : r.items()) {
      LocalTime[] t = openSlot(it);
      if (!seen.add(it.date() + "|" + t[0])) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "같은 시간을 두 번 골랐습니다.");
      }
      clinics.requireDesk(it.deskId());
      clinics.lock(user.tenantId(), it.date());
      clinics.checkFree(studentId, it.deskId(), it.date(), t[0], t[1], null);
      ids.add(
          jdbc.sql(
                  """
                  insert into clinic_booking (tenant_id, student_id, desk_id, booking_date, start_time, end_time, status,
                                              source, requested_by)
                  values (?, ?, ?, ?, ?, ?, 'REQUESTED', 'PORTAL', ?) returning id
                  """)
              .params(user.tenantId(), studentId, it.deskId(), it.date(), t[0], t[1], user.userId())
              .query(UUID.class)
              .single());
    }
    return Map.of("ids", ids);
  }

  /** 확정 전 신청을 다른 시간·책상으로 고쳐 다시 신청 */
  @PutMapping("/bookings/{id}")
  @Transactional
  Map<String, Object> change(
      @PathVariable UUID studentId, @PathVariable UUID id, @Valid @RequestBody Item it) {
    CurrentUser user = writer();
    requireChild(user, studentId);
    requireOpen();
    requireEditable(studentId, id);
    LocalTime[] t = openSlot(it);
    clinics.requireDesk(it.deskId());
    clinics.lock(user.tenantId(), it.date());
    clinics.checkFree(studentId, it.deskId(), it.date(), t[0], t[1], id);
    jdbc.sql(
            """
            update clinic_booking set booking_date = ?, start_time = ?, end_time = ?, desk_id = ?, requested_by = ?,
                   created_at = now()
             where id = ?
            """)
        .params(it.date(), t[0], t[1], it.deskId(), user.userId(), id)
        .update();
    return Map.of("id", id);
  }

  @DeleteMapping("/bookings/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void cancel(@PathVariable UUID studentId, @PathVariable UUID id) {
    CurrentUser user = writer();
    requireChild(user, studentId);
    requireEditable(studentId, id);
    jdbc.sql("update clinic_booking set status = 'CANCELED', canceled_at = now() where id = ?")
        .param(id)
        .update();
  }

  // ---------------------------------------------------------------------

  private void requireOpen() {
    if (!clinics.setting().portalOpen()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "지금은 클리닉 신청을 받지 않습니다.");
    }
  }

  /** 신청 가능 요일·30분 단위·그 요일 시간 범위 안이고 아직 시작하지 않은 시간인지 */
  private LocalTime[] openSlot(Item it) {
    LocalTime start = Clinics.time(it.startTime(), "시작");
    LocalTime end =
        it.endTime() == null || it.endTime().isBlank()
            ? start.plusMinutes(Clinics.UNIT_MINUTES)
            : Clinics.time(it.endTime(), "끝나는");
    clinics.requireOpenTime(it.date(), start, end);
    if (!it.date().atTime(start).isAfter(LocalDateTime.now(Clinics.KST))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "이미 시작한 시간은 신청할 수 없습니다.");
    }
    return new LocalTime[] {start, end};
  }

  private void requireEditable(UUID studentId, UUID id) {
    String status =
        jdbc.sql("select status from clinic_booking where id = ? and student_id = ?")
            .params(id, studentId)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "클리닉 신청을 찾을 수 없습니다."));
    if (!"REQUESTED".equals(status)) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE,
          "CONFIRMED".equals(status) ? "확정된 클리닉은 학원에 문의해 바꾸세요." : "취소된 신청입니다.");
    }
  }

  // 접근 확인 (PortalController와 같은 규칙)

  private CurrentUser viewer() {
    return staff(CurrentUser.require())
        ? guard.read(Permission.STUDENT_READ)
        : guard.read(Permission.PORTAL_READ);
  }

  private CurrentUser writer() {
    if (staff(CurrentUser.require())) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "미리보기에서는 신청할 수 없습니다.");
    }
    return guard.write(Permission.PORTAL_REQUEST);
  }

  private static boolean staff(CurrentUser user) {
    return !"GUARDIAN".equals(user.roleCode()) && !"STUDENT".equals(user.roleCode());
  }

  private void requireChild(CurrentUser user, UUID studentId) {
    boolean ok =
        staff(user)
            ? jdbc.sql("select exists (select 1 from student where id = ?)")
                .param(studentId)
                .query(Boolean.class)
                .single()
            : jdbc.sql(
                    """
                    select exists (select 1 from guardian g join student_guardian sg on sg.guardian_id = g.id
                                     join student s on s.id = sg.student_id
                                    where g.user_id = ? and sg.student_id = ? and s.status <> 'WITHDRAWN')
                    """)
                .params(user.userId(), studentId)
                .query(Boolean.class)
                .single();
    if (!ok) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "자녀 정보를 찾을 수 없습니다.");
    }
  }
}
