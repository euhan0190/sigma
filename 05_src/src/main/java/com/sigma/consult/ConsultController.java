package com.sigma.consult;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 상담·입학 (FR-AC-020~023). 문의 → 상담 예약 → 상담 완료 → 등록(전환) / 이탈 단계를 관리한다.
 *
 * <p>연락처는 암호화해 저장하고 목록에는 가려서 보여준다. 요금제 기능 CONSULTATION이 있어야 한다.
 */
@RestController
@RequestMapping("/api/v1/academy")
class ConsultController {

  private static final String FEATURE = "CONSULTATION";

  record LeadRow(
      UUID id,
      String studentName,
      String guardianName,
      String phone,
      String school,
      String grade,
      String interest,
      String source,
      String status,
      Instant scheduledAt,
      UUID assigneeId,
      String assignee,
      Instant createdAt,
      String memo,
      UUID convertedStudentId) {}

  record CreateLead(
      @NotBlank(message = "학생 이름을 입력하세요") @Size(max = 50) String studentName,
      @Size(max = 50) String guardianName,
      @NotBlank(message = "연락처를 입력하세요")
          @Pattern(regexp = "^0\\d{1,2}-?\\d{3,4}-?\\d{4}$", message = "연락처 형식이 아닙니다")
          String phone,
      @Size(max = 100) String school,
      @Size(max = 10) String grade,
      @Size(max = 50) String interest,
      @Size(max = 50) String source,
      Instant scheduledAt,
      UUID assigneeId,
      @Size(max = 2000) String memo) {}

  record StatusChange(
      @NotNull @Pattern(regexp = "NEW|SCHEDULED|CONSULTED|CONVERTED|LOST") String status,
      Instant scheduledAt,
      @Size(max = 200) String lostReason) {}

  record NoteRow(UUID id, Instant consultedAt, String channel, String content, String counselor) {}

  record CreateNote(
      @NotNull @Pattern(regexp = "VISIT|PHONE|MESSAGE|ONLINE") String channel,
      @NotBlank(message = "상담 내용을 입력하세요") @Size(max = 4000) String content,
      Instant consultedAt) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final PiiHasher hasher;
  private final AuditLogger audit;

  ConsultController(
      DataSource dataSource,
      AccessGuard guard,
      PiiCipher cipher,
      PiiHasher hasher,
      AuditLogger audit) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.cipher = cipher;
    this.hasher = hasher;
    this.audit = audit;
  }

  @GetMapping("/leads")
  @Transactional(readOnly = true)
  List<LeadRow> list() {
    guard.read(Permission.CONSULT_READ);
    return jdbc.sql(
            """
            select l.*, m.display_name as assignee_name from consultation_lead l
              left join tenant_member m on m.id = l.assignee_member_id
             where l.hidden_at is null
             order by coalesce(l.scheduled_at, l.created_at) desc
            """)
        .query(
            (rs, i) ->
                new LeadRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("student_name"),
                    nz(rs.getString("guardian_name")),
                    Masking.phone(cipher.decrypt(rs.getBytes("phone_enc"))),
                    nz(rs.getString("school_name")),
                    nz(rs.getString("grade")),
                    nz(rs.getString("interest")),
                    nz(rs.getString("source")),
                    rs.getString("status"),
                    instant(rs.getTimestamp("scheduled_at")),
                    rs.getObject("assignee_member_id", UUID.class),
                    rs.getString("assignee_name") == null ? "-" : rs.getString("assignee_name"),
                    instant(rs.getTimestamp("created_at")),
                    rs.getString("memo") != null
                        ? rs.getString("memo")
                        : nz(rs.getString("lost_reason")),
                    rs.getObject("converted_student_id", UUID.class)))
        .list();
  }

  @PostMapping("/leads")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID create(@Valid @RequestBody CreateLead r) {
    CurrentUser user = guard.write(Permission.CONSULT_WRITE, FEATURE);
    UUID assignee = r.assigneeId() != null ? r.assigneeId() : user.memberId();
    return jdbc.sql(
            """
            insert into consultation_lead (tenant_id, branch_id, student_name, guardian_name, phone_enc, phone_hash, school_name,
                                           grade, interest, source, status, scheduled_at, assignee_member_id, memo)
            values (?, (select id from branch where is_default), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
            """)
        .params(
            user.tenantId(),
            r.studentName().strip(),
            blankToNull(r.guardianName()),
            cipher.encrypt(r.phone()),
            hasher.hashPhone(r.phone()),
            blankToNull(r.school()),
            blankToNull(r.grade()),
            blankToNull(r.interest()),
            blankToNull(r.source()),
            r.scheduledAt() == null ? "NEW" : "SCHEDULED",
            r.scheduledAt() == null
                ? null
                : OffsetDateTime.ofInstant(r.scheduledAt(), ZoneOffset.UTC),
            assignee,
            blankToNull(r.memo()))
        .query(UUID.class)
        .single();
  }

  /** 연락처 원문 조회 (학생 개인정보 조회 권한 필요). 조회 기록을 감사 로그에 남긴다. */
  @GetMapping("/leads/{id}/pii")
  @Transactional(readOnly = true)
  Map<String, String> pii(@PathVariable UUID id) {
    guard.read(Permission.CONSULT_READ);
    CurrentUser user = guard.read(Permission.STUDENT_PII_READ);
    byte[] enc =
        jdbc.sql("select phone_enc from consultation_lead where id = ? and hidden_at is null")
            .param(id)
            .query((rs, i) -> rs.getBytes(1))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "상담 문의를 찾을 수 없습니다."));
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "CONSULT_PII_READ",
        "CONSULTATION_LEAD",
        id,
        Map.of());
    return Map.of("phone", cipher.decrypt(enc));
  }

  /** 문의 내용 수정. 새로 예약 일시를 넣은 '신규 문의'는 '상담 예약'으로 옮긴다 (다른 단계는 그대로). */
  @PutMapping("/leads/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void update(@PathVariable UUID id, @Valid @RequestBody CreateLead r) {
    guard.write(Permission.CONSULT_WRITE, FEATURE);
    int n =
        jdbc.sql(
                """
                update consultation_lead
                   set student_name = ?, guardian_name = ?, phone_enc = ?, phone_hash = ?, school_name = ?, grade = ?,
                       interest = ?, source = ?, scheduled_at = ?, assignee_member_id = coalesce(?, assignee_member_id),
                       memo = ?, status = case when status = 'NEW' and ?::timestamptz is not null then 'SCHEDULED' else status end,
                       updated_at = now()
                 where id = ? and hidden_at is null
                """)
            .params(
                r.studentName().strip(),
                blankToNull(r.guardianName()),
                cipher.encrypt(r.phone()),
                hasher.hashPhone(r.phone()),
                blankToNull(r.school()),
                blankToNull(r.grade()),
                blankToNull(r.interest()),
                blankToNull(r.source()),
                utc(r.scheduledAt()),
                r.assigneeId(),
                blankToNull(r.memo()),
                utc(r.scheduledAt()),
                id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "상담 문의를 찾을 수 없습니다.");
    }
  }

  private static OffsetDateTime utc(Instant at) {
    return at == null ? null : OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
  }

  @PutMapping("/leads/{id}/status")
  @Transactional
  void changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange r) {
    guard.write(Permission.CONSULT_WRITE, FEATURE);
    int n =
        jdbc.sql(
                """
                update consultation_lead
                   set status = ?, scheduled_at = coalesce(?, scheduled_at),
                       lost_reason = case when ? = 'LOST' then coalesce(?, lost_reason) else lost_reason end,
                       updated_at = now()
                 where id = ?
                """)
            .params(
                r.status(),
                r.scheduledAt() == null
                    ? null
                    : OffsetDateTime.ofInstant(r.scheduledAt(), ZoneOffset.UTC),
                r.status(),
                blankToNull(r.lostReason()),
                id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "상담 문의를 찾을 수 없습니다.");
    }
  }

  @GetMapping("/leads/{id}/notes")
  @Transactional(readOnly = true)
  List<NoteRow> notes(@PathVariable UUID id) {
    guard.read(Permission.CONSULT_READ);
    return jdbc.sql(
            """
            select n.id, n.consulted_at, n.channel, n.content, m.display_name from consultation_note n
              join tenant_member m on m.id = n.counselor_member_id
             where n.lead_id = ? order by n.consulted_at desc
            """)
        .param(id)
        .query(
            (rs, i) ->
                new NoteRow(
                    rs.getObject("id", UUID.class),
                    instant(rs.getTimestamp("consulted_at")),
                    rs.getString("channel"),
                    rs.getString("content"),
                    rs.getString("display_name")))
        .list();
  }

  @PostMapping("/leads/{id}/notes")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  void addNote(@PathVariable UUID id, @Valid @RequestBody CreateNote r) {
    CurrentUser user = guard.write(Permission.CONSULT_WRITE, FEATURE);
    jdbc.sql(
            """
            insert into consultation_note (tenant_id, lead_id, counselor_member_id, consulted_at, channel, content)
            select tenant_id, id, ?, ?, ?, ? from consultation_lead where id = ?
            """)
        .params(
            user.memberId(),
            OffsetDateTime.ofInstant(
                r.consultedAt() == null ? Instant.now() : r.consultedAt(), ZoneOffset.UTC),
            r.channel(),
            r.content().strip(),
            id)
        .update();
    // 첫 상담 기록이면 '상담 완료' 단계로
    jdbc.sql(
            "update consultation_lead set status = 'CONSULTED', updated_at = now() where id = ? and status in ('NEW', 'SCHEDULED')")
        .param(id)
        .update();
  }

  /** 재원생 상담 기록 (학생 상세 '상담 기록' 탭). 조회는 학생 상세 API가 함께 내려준다. */
  @PostMapping("/students/{id}/consult-notes")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID addStudentNote(@PathVariable UUID id, @Valid @RequestBody CreateNote r) {
    CurrentUser user = guard.write(Permission.CONSULT_WRITE, FEATURE);
    return jdbc.sql(
            """
            insert into consultation_note (tenant_id, student_id, counselor_member_id, consulted_at, channel, content)
            select tenant_id, id, ?, ?, ?, ? from student where id = ? returning id
            """)
        .params(
            user.memberId(),
            OffsetDateTime.ofInstant(
                r.consultedAt() == null ? Instant.now() : r.consultedAt(), ZoneOffset.UTC),
            r.channel(),
            r.content().strip(),
            id)
        .query(UUID.class)
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
  }

  /** 상담 문의 삭제. 등록 전환된 문의는 지우지 않고 상담 목록에서만 숨긴다(학생·상담 기록·전환 이력은 그대로). 그 밖의 문의는 상담 기록과 함께 지운다. */
  @DeleteMapping("/leads/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteLead(@PathVariable UUID id) {
    guard.write(Permission.CONSULT_WRITE, FEATURE);
    int hidden =
        jdbc.sql(
                "update consultation_lead set hidden_at = now(), updated_at = now() where id = ? and converted_student_id is not null")
            .param(id)
            .update();
    if (hidden > 0) {
      return;
    }
    jdbc.sql("delete from consultation_note where lead_id = ?").param(id).update();
    if (jdbc.sql("delete from consultation_lead where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "상담 문의를 찾을 수 없습니다.");
    }
  }

  /** 상담 기록 한 건 삭제 (문의·재원생 공통). */
  @DeleteMapping("/consult-notes/{noteId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteNote(@PathVariable UUID noteId) {
    guard.write(Permission.CONSULT_WRITE, FEATURE);
    if (jdbc.sql("delete from consultation_note where id = ?").param(noteId).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "상담 기록을 찾을 수 없습니다.");
    }
  }

  private static String nz(String s) {
    return s == null ? "" : s;
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
