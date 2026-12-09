package com.sigma.staff;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.AccountWithdrawal;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 강사·직원과 역할별 권한 (FR-AC-080~081).
 *
 * <ul>
 *   <li>직원 등록: 로그인 아이디와 임시 비밀번호로 계정을 바로 만든다(초대 메일 흐름은 이후). 임시 비밀번호는 응답으로 한 번만 보여준다
 *   <li>요금제 직원 한도(STAFF_LIMIT)는 사용 중인 직원(원장 포함) 수로 센다
 *   <li>권한 표: 원장은 바꿀 수 없다. 바꾼 권한은 해당 역할 직원의 권한 캐시를 비워 바로 적용한다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class StaffController {

  private static final List<String> EDITABLE_ROLES = List.of("MANAGER", "STAFF", "TEACHER");
  private static final String TEMP_CHARS =
      "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";

  record MemberRow(
      UUID id,
      String name,
      String roleCode,
      String subject,
      String phone,
      String email,
      /** 주소·비고는 원장·실장과 본인에게만 보인다 */
      String address,
      String memo,
      String loginId,
      String status,
      LocalDate joinedOn,
      int classCount,
      int studentCount,
      double weeklyHours) {}

  record CreateMember(
      @NotBlank(message = "이름을 입력하세요") @Size(max = 50) String name,
      @NotNull @Pattern(regexp = "MANAGER|STAFF|TEACHER", message = "역할을 선택하세요") String roleCode,
      @NotBlank(message = "로그인 아이디를 입력하세요")
          @Pattern(regexp = "^[a-zA-Z0-9._-]{4,30}$", message = "아이디는 영문·숫자 4~30자입니다")
          String loginId,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @Email(message = "이메일 형식이 아닙니다") @Size(max = 120) String email,
      @Size(max = 30) String subject,
      @Size(max = 200, message = "주소는 200자까지 입력할 수 있습니다") String address,
      @Size(max = 1000, message = "비고는 1000자까지 입력할 수 있습니다") String memo) {}

  record Created(UUID id, String loginId, String temporaryPassword) {}

  /** 직원 정보 수정. phone·address·memo가 null이면 그대로 두고 빈 문자열이면 지운다. 원장은 역할을 바꿀 수 없다(roleCode 무시) */
  record UpdateMember(
      @NotBlank(message = "이름을 입력하세요") @Size(max = 50) String name,
      @Pattern(regexp = "MANAGER|STAFF|TEACHER", message = "역할을 선택하세요") String roleCode,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @Email(message = "이메일 형식이 아닙니다") @Size(max = 120) String email,
      @Size(max = 30) String subject,
      @Size(max = 200, message = "주소는 200자까지 입력할 수 있습니다") String address,
      @Size(max = 1000, message = "비고는 1000자까지 입력할 수 있습니다") String memo) {}

  record StatusChange(@NotNull @Pattern(regexp = "ACTIVE|DISABLED") String status) {}

  /** 직원을 지울 수 없게 하는 기록 (표 이름, 열 이름, 안내 문구) */
  private static final List<String[]> MEMBER_REFERENCES =
      List.of(
          new String[] {"class_group", "teacher_member_id", "담당 반"},
          new String[] {"lesson", "teacher_member_id", "수업"},
          new String[] {"attendance", "checked_by", "출결"},
          new String[] {"consultation_lead", "assignee_member_id", "상담 문의"},
          new String[] {"consultation_note", "counselor_member_id", "상담 기록"},
          new String[] {"assignment", "created_by", "과제"},
          new String[] {"notice", "author_id", "공지"},
          new String[] {"message_send", "requested_by", "메시지 발송"},
          new String[] {"tuition_payment", "received_by", "수납"},
          new String[] {"refund", "processed_by", "환불"});

  record RoleMatrix(Map<String, List<String>> permissions, Map<String, String> dataScope) {}

  record PermissionChange(boolean granted) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final PiiHasher hasher;
  private final PasswordEncoder passwordEncoder;
  private final AuditLogger audit;
  private final AccountWithdrawal accounts;
  private final SecureRandom random = new SecureRandom();

  StaffController(
      DataSource dataSource,
      AccessGuard guard,
      PiiCipher cipher,
      PiiHasher hasher,
      PasswordEncoder passwordEncoder,
      AuditLogger audit,
      AccountWithdrawal accounts) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.cipher = cipher;
    this.hasher = hasher;
    this.passwordEncoder = passwordEncoder;
    this.audit = audit;
    this.accounts = accounts;
  }

  // =====================================================================
  // 직원
  // =====================================================================
  @GetMapping("/staff")
  @Transactional(readOnly = true)
  List<MemberRow> list() {
    CurrentUser user = guard.read(Permission.STAFF_READ);
    boolean manager = "OWNER".equals(user.roleCode()) || "MANAGER".equals(user.roleCode());
    return jdbc.sql(
            """
            select m.id, m.display_name, r.code as role_code, m.subject, u.phone_enc, u.email, u.login_id, m.status, m.joined_on,
                   m.address_enc, m.memo,
                   (select count(*) from class_group cg where cg.teacher_member_id = m.id and cg.status = 'ACTIVE') as class_count,
                   (select count(*) from enrollment e join class_group cg on cg.id = e.class_group_id
                     where cg.teacher_member_id = m.id and cg.status = 'ACTIVE' and e.end_date is null) as student_count,
                   coalesce((select sum(extract(epoch from (s.end_time - s.start_time)) / 3600)
                               from class_schedule s join class_group cg on cg.id = s.class_group_id
                              where cg.teacher_member_id = m.id and cg.status = 'ACTIVE'
                                and (s.valid_to is null or s.valid_to >= current_date)), 0) as weekly_hours
              from tenant_member m
              join tenant_role r on r.id = m.role_id
              join user_account u on u.id = m.user_id
             where r.code not in ('GUARDIAN', 'STUDENT', 'KIOSK')
             order by case r.code when 'OWNER' then 0 when 'MANAGER' then 1 when 'STAFF' then 2 else 3 end, m.display_name
            """)
        .query(
            (rs, i) -> {
              byte[] phone = rs.getBytes("phone_enc");
              String status = rs.getString("status");
              UUID id = rs.getObject("id", UUID.class);
              boolean visible = manager || id.equals(user.memberId());
              byte[] address = rs.getBytes("address_enc");
              return new MemberRow(
                  id,
                  rs.getString("display_name"),
                  rs.getString("role_code"),
                  rs.getString("subject"),
                  phone == null ? null : Masking.phone(cipher.decrypt(phone)),
                  rs.getString("email"),
                  visible && address != null ? cipher.decrypt(address) : null,
                  visible ? rs.getString("memo") : null,
                  rs.getString("login_id"),
                  "ACTIVE".equals(status) ? "ACTIVE" : "DISABLED",
                  rs.getObject("joined_on", LocalDate.class),
                  rs.getInt("class_count"),
                  rs.getInt("student_count"),
                  Math.round(rs.getDouble("weekly_hours") * 10) / 10.0);
            })
        .list();
  }

  @PostMapping("/staff")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Created create(@Valid @RequestBody CreateMember r) {
    CurrentUser user = guard.write(Permission.STAFF_WRITE);
    Integer limit = guard.limit(user.tenantId(), "STAFF_LIMIT");
    long active =
        jdbc.sql(
                """
                select count(*) from tenant_member m join tenant_role r on r.id = m.role_id
                 where m.status = 'ACTIVE' and r.code not in ('GUARDIAN', 'STUDENT', 'KIOSK')
                """)
            .query(Long.class)
            .single();
    if (limit != null && active >= limit) {
      throw new BusinessException(
          ErrorCode.STAFF_LIMIT_EXCEEDED, "현재 요금제의 직원 계정 한도 " + limit + "명을 초과합니다. 요금제를 업그레이드하세요.");
    }
    String loginId = r.loginId().strip();
    boolean taken =
        jdbc.sql("select exists (select 1 from user_account where lower(login_id) = lower(?))")
            .param(loginId)
            .query(Boolean.class)
            .single();
    if (taken) {
      throw new BusinessException(
          ErrorCode.CONFLICT,
          "이미 사용 중인 아이디입니다: "
              + loginId
              + " (아이디는 Sigma의 모든 학원에서 하나만 쓸 수 있어, 다른 학원에서 쓰는 아이디일 수 있습니다. 다른 아이디를 입력하세요)");
    }
    String email = blank(r.email()) ? null : r.email().strip().toLowerCase();
    if (email != null
        && jdbc.sql("select exists (select 1 from user_account where lower(email) = ?)")
            .param(email)
            .query(Boolean.class)
            .single()) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 가입된 이메일입니다: " + email);
    }
    UUID roleId =
        jdbc.sql("select id from tenant_role where code = ?")
            .param(r.roleCode())
            .query(UUID.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "역할을 찾을 수 없습니다."));
    String phone = blank(r.phone()) ? null : r.phone();
    String temporary = temporaryPassword();
    UUID userId =
        jdbc.sql(
                """
                insert into user_account (login_id, email, password_hash, name, phone_enc, phone_hash)
                values (?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                loginId,
                email,
                passwordEncoder.encode(temporary),
                r.name().strip(),
                cipher.encrypt(phone),
                hasher.hashPhone(phone))
            .query(UUID.class)
            .single();
    UUID memberId =
        jdbc.sql(
                """
                insert into tenant_member (tenant_id, user_id, role_id, display_name, subject, address_enc, memo)
                values (?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                userId,
                roleId,
                r.name().strip(),
                trimToNull(r.subject()),
                cipher.encrypt(trimToNull(r.address())),
                trimToNull(r.memo()))
            .query(UUID.class)
            .single();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "STAFF_CREATE",
        "TENANT_MEMBER",
        memberId,
        Map.of("role", r.roleCode(), "loginId", loginId));
    return new Created(memberId, loginId, temporary);
  }

  @PutMapping("/staff/{id}/status")
  @Transactional
  void changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange r) {
    CurrentUser user = guard.write(Permission.STAFF_WRITE);
    String role =
        jdbc.sql(
                "select r.code from tenant_member m join tenant_role r on r.id = m.role_id where m.id = ?")
            .param(id)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if ("OWNER".equals(role)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "원장 계정은 중지할 수 없습니다.");
    }
    if (id.equals(user.memberId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "본인 계정은 중지할 수 없습니다.");
    }
    jdbc.sql(
            "update tenant_member set status = ?, left_on = case when ? = 'ACTIVE' then null else current_date end, updated_at = now() where id = ?")
        .params(r.status(), r.status(), id)
        .update();
    guard.evict(id);
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "STAFF_STATUS_CHANGE",
        "TENANT_MEMBER",
        id,
        Map.of("status", r.status()));
  }

  /** 직원 정보(이름·역할·과목·연락처·이메일·주소·비고) 수정. 원장 정보는 원장 본인만 고칠 수 있다 */
  @PutMapping("/staff/{id}")
  @Transactional
  void update(@PathVariable UUID id, @Valid @RequestBody UpdateMember r) {
    CurrentUser user = guard.write(Permission.STAFF_WRITE);
    record Target(UUID userId, String role) {}
    Target target =
        jdbc.sql(
                "select m.user_id, r.code from tenant_member m join tenant_role r on r.id = m.role_id where m.id = ? and r.code not in ('GUARDIAN', 'STUDENT', 'KIOSK')")
            .param(id)
            .query((rs, i) -> new Target(rs.getObject(1, UUID.class), rs.getString(2)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "직원을 찾을 수 없습니다."));
    boolean owner = "OWNER".equals(target.role());
    if (owner && !id.equals(user.memberId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "원장 정보는 원장 본인만 수정할 수 있습니다.");
    }
    String role = owner || r.roleCode() == null ? target.role() : r.roleCode();
    if (!role.equals(target.role()) && id.equals(user.memberId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "본인 역할은 바꿀 수 없습니다.");
    }
    String email = blank(r.email()) ? null : r.email().strip().toLowerCase();
    if (email != null
        && jdbc.sql("select exists (select 1 from user_account where lower(email) = ? and id <> ?)")
            .params(email, target.userId())
            .query(Boolean.class)
            .single()) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 가입된 이메일입니다: " + email);
    }
    jdbc.sql(
            """
            update tenant_member set display_name = ?, subject = ?, updated_at = now(),
                   role_id = (select id from tenant_role where code = ?)
             where id = ?
            """)
        .params(r.name().strip(), trimToNull(r.subject()), role, id)
        .update();
    // 주소·비고: null이면 그대로 두고(볼 수 없는 사람이 수정해도 지워지지 않게) 빈 문자열이면 지운다
    if (r.address() != null) {
      jdbc.sql("update tenant_member set address_enc = ? where id = ?")
          .params(cipher.encrypt(trimToNull(r.address())), id)
          .update();
    }
    if (r.memo() != null) {
      jdbc.sql("update tenant_member set memo = ? where id = ?")
          .params(trimToNull(r.memo()), id)
          .update();
    }
    jdbc.sql("update user_account set email = ?, updated_at = now() where id = ?")
        .params(email, target.userId())
        .update();
    if (r.phone() != null) {
      String phone = blank(r.phone()) ? null : r.phone();
      jdbc.sql(
              "update user_account set phone_enc = ?, phone_hash = ?, updated_at = now() where id = ?")
          .params(cipher.encrypt(phone), hasher.hashPhone(phone), target.userId())
          .update();
    }
    if (!role.equals(target.role())) {
      guard.evict(id);
    }
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "STAFF_UPDATE",
        "TENANT_MEMBER",
        id,
        Map.of("role", role, "phoneChanged", r.phone() != null));
  }

  /**
   * 잘못 등록한 직원 삭제. 수업·출결·상담 등 기록이 남은 직원은 지울 수 없고 비활성화해야 한다.
   *
   * <p>다른 학원·보호자·운영자로 쓰이지 않는 계정은 탈퇴 처리(로그인 불가)하고 아이디·이메일·연락처를 비워 다시 쓸 수 있게 한다.
   */
  @DeleteMapping("/staff/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    CurrentUser user = guard.write(Permission.STAFF_WRITE);
    record Target(UUID userId, String role, String name) {}
    Target target =
        jdbc.sql(
                "select m.user_id, r.code, m.display_name from tenant_member m join tenant_role r on r.id = m.role_id where m.id = ? and r.code not in ('GUARDIAN', 'STUDENT', 'KIOSK')")
            .param(id)
            .query(
                (rs, i) ->
                    new Target(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "직원을 찾을 수 없습니다."));
    if ("OWNER".equals(target.role())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "원장 계정은 삭제할 수 없습니다.");
    }
    if (id.equals(user.memberId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "본인 계정은 삭제할 수 없습니다.");
    }
    List<String> used = new ArrayList<>();
    for (String[] ref : MEMBER_REFERENCES) {
      boolean exists =
          jdbc.sql("select exists (select 1 from " + ref[0] + " where " + ref[1] + " = ?)")
              .param(id)
              .query(Boolean.class)
              .single();
      if (exists) {
        used.add(ref[2]);
      }
    }
    if (!used.isEmpty()) {
      throw new BusinessException(
          ErrorCode.CONFLICT, String.join("·", used) + " 기록이 있어 삭제할 수 없습니다. 퇴사한 직원은 비활성화하세요.");
    }
    try {
      jdbc.sql("delete from tenant_member where id = ?").param(id).update();
    } catch (DataIntegrityViolationException e) {
      throw new BusinessException(ErrorCode.CONFLICT, "업무 기록이 있어 삭제할 수 없습니다. 퇴사한 직원은 비활성화하세요.");
    }
    accounts.withdrawIfUnusedAfterCommit(target.userId());
    guard.evict(id);
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "STAFF_DELETE",
        "TENANT_MEMBER",
        id,
        Map.of("name", target.name()));
  }

  // =====================================================================
  // 권한 표
  // =====================================================================
  @GetMapping("/roles")
  @Transactional(readOnly = true)
  RoleMatrix roles() {
    guard.read(Permission.STAFF_READ);
    Map<String, List<String>> permissions = new LinkedHashMap<>();
    Map<String, String> scope = new LinkedHashMap<>();
    for (String code : List.of("OWNER", "MANAGER", "STAFF", "TEACHER")) {
      permissions.put(
          code,
          jdbc.sql(
                  """
                  select p.permission_code from tenant_role_permission p join tenant_role r on r.id = p.role_id
                   where r.code = ? order by p.permission_code
                  """)
              .param(code)
              .query(String.class)
              .list());
      scope.put(
          code,
          jdbc.sql("select data_scope from tenant_role where code = ?")
              .param(code)
              .query(String.class)
              .optional()
              .orElse("ALL"));
    }
    return new RoleMatrix(permissions, scope);
  }

  @PutMapping("/roles/{code}/permissions/{permission}")
  @Transactional
  void setPermission(
      @PathVariable String code, @PathVariable String permission, @RequestBody PermissionChange r) {
    CurrentUser user = guard.write(Permission.ROLE_WRITE);
    if (!EDITABLE_ROLES.contains(code)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "원장 역할의 권한은 변경할 수 없습니다.");
    }
    if (Arrays.stream(Permission.values()).noneMatch(p -> p.name().equals(permission))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "알 수 없는 권한입니다: " + permission);
    }
    UUID roleId =
        jdbc.sql("select id from tenant_role where code = ?")
            .param(code)
            .query(UUID.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (r.granted()) {
      jdbc.sql(
              """
              insert into tenant_role_permission (tenant_id, role_id, permission_code)
              select ?, ?, ? where not exists (select 1 from tenant_role_permission where role_id = ? and permission_code = ?)
              """)
          .params(user.tenantId(), roleId, permission, roleId, permission)
          .update();
    } else {
      jdbc.sql("delete from tenant_role_permission where role_id = ? and permission_code = ?")
          .params(roleId, permission)
          .update();
    }
    for (UUID member :
        jdbc.sql("select id from tenant_member where role_id = ?")
            .param(roleId)
            .query(UUID.class)
            .list()) {
      guard.evict(member);
    }
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "ROLE_PERMISSION_CHANGE",
        "TENANT_ROLE",
        roleId,
        Map.of("role", code, "permission", permission, "granted", r.granted()));
  }

  private String temporaryPassword() {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 10; i++) {
      sb.append(TEMP_CHARS.charAt(random.nextInt(TEMP_CHARS.length())));
    }
    return sb.insert(5, '-').toString();
  }

  private static String trimToNull(String s) {
    return blank(s) ? null : s.strip();
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
