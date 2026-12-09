package com.sigma.student;

import com.sigma.billing.StudentTuitions;
import com.sigma.billing.StudentTuitions.TuitionInput;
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
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.sql.Array;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학생·보호자 기본 API (FR-AC-010, 012, 016). 학원 데이터는 앱 롤(RLS 적용)로만 다룬다.
 *
 * <p>연락처는 암호화해 저장하고 응답에는 마스킹한 값만 준다. 등록·엑셀 일괄 등록·목록·상세·수정·삭제를 제공한다.
 *
 * <p>삭제는 퇴원 처리된 학생만 가능하며, 상담·청구·출결 등 학생 관련 기록과 개인정보를 모두 지운다.
 *
 * <p>학생을 등록하면서 수강료를 함께 등록할 수 있다 (FR-AC-060). 반을 고른 항목은 반 배정(enrollment)과 학생 수강료를 함께 만들고, 반이 없는
 * 항목(특강·교재비 등)은 학생 수강료만 만든다. 수강료를 넘기면 BILLING_WRITE 권한도 필요하다.
 */
@RestController
@RequestMapping("/api/v1/academy/students")
class StudentController {

  /** 보호자. 상담 문의에서 등록할 때(leadId)는 연락처를 비우면 상담 때 받은 번호를 쓴다 */
  record GuardianInput(
      @NotBlank(message = "보호자 이름을 입력하세요") @Size(max = 50) String name,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @Pattern(regexp = "MOTHER|FATHER|GRANDPARENT|OTHER") String relation) {}

  /** 학생 등록 시 함께 등록하는 수강료. classGroupId가 있으면 그 반에 배정하고, amount를 비우면 반 기본 수강료를 쓴다. */
  record TuitionItem(
      UUID classGroupId,
      @Size(max = 100) String name,
      @PositiveOrZero(message = "수강료는 0원 이상입니다") Long amount,
      @PositiveOrZero(message = "할인은 0원 이상입니다") Long discount,
      @Size(max = 200) String discountReason,
      @Size(max = 500) String memo) {}

  record CreateStudent(
      @NotBlank(message = "이름을 입력하세요") @Size(max = 50) String name,
      @Size(max = 100) String schoolName,
      @Size(max = 10) String grade,
      @Pattern(regexp = "^$|M|F") String gender,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 200) String email,
      @Size(max = 200, message = "주소는 200자까지 입력할 수 있습니다") String address,
      @Size(max = 2000) String memo,
      @Valid GuardianInput guardian,
      @Valid @Size(max = 20, message = "수강료는 20개까지 등록할 수 있습니다") List<TuitionItem> tuitions,
      UUID leadId,
      /** 학생 번호(등하원 키패드 번호). 비우면 자동으로 매기고, 등록한 뒤에는 바꿀 수 없다 */
      @Pattern(regexp = "^$|^[0-9]{1,9}$", message = "학생 번호는 숫자 1~9자리입니다") String studentNo,
      /** 등록일자. 비우면 오늘 */
      LocalDate enrolledOn,
      /** 등록상태 (공통코드 STUDENT_STATUS). 비우면 재원. 재원이 아니면 수강 반·수강료를 넣을 수 없다 */
      @Pattern(regexp = "^$|ENROLLED|PAUSED|WITHDRAWN", message = "등록상태를 선택하세요") String status) {}

  record StudentNoCheck(String studentNo, boolean available, String next) {}

  record StudentRow(
      UUID id,
      String studentNo,
      String name,
      String grade,
      String schoolName,
      String status,
      String guardianName,
      String guardianPhone,
      LocalDate enrolledOn,
      List<String> classNames,
      long monthlyTuition) {}

  /** 학생 수정. 연락처는 null이면 그대로 두고, 빈 문자열이면 지운다(학생). 보호자 연락처를 바꾸면 그 번호의 보호자로 다시 연결한다. */
  record UpdateGuardian(
      @NotBlank(message = "보호자 이름을 입력하세요") @Size(max = 50) String name,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @Pattern(regexp = "MOTHER|FATHER|GRANDPARENT|OTHER") String relation) {}

  record UpdateStudent(
      @NotBlank(message = "이름을 입력하세요") @Size(max = 50) String name,
      @Size(max = 100) String schoolName,
      @Size(max = 10) String grade,
      @Pattern(regexp = "^$|M|F") String gender,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 200) String email,
      /** null이면 그대로, 빈 문자열이면 지운다 */
      @Size(max = 200, message = "주소는 200자까지 입력할 수 있습니다") String address,
      @Size(max = 2000) String memo,
      @Valid UpdateGuardian guardian,
      /** 등록일자. null이면 그대로 (등록상태는 status-changes로 바꾼다: 반·수강료 종료와 이력이 함께 남는다) */
      LocalDate enrolledOn) {}

  record GuardianView(String name, String phone, String relation) {}

  record StudentView(
      UUID id,
      String studentNo,
      String name,
      String gender,
      String grade,
      String schoolName,
      String phone,
      String email,
      String address,
      boolean hasPhoto,
      String status,
      String memo,
      LocalDate enrolledOn,
      GuardianView guardian,
      List<String> classNames,
      long monthlyTuition) {}

  /** 엑셀 일괄 등록 한 행. rowNo는 엑셀 행 번호(오류 안내용). 성별·관계는 코드(M/F, MOTHER 등)로 받는다 */
  record ImportRow(
      Integer rowNo,
      String name,
      String grade,
      String schoolName,
      String gender,
      String phone,
      String email,
      String guardianName,
      String guardianPhone,
      String guardianRelation,
      String memo,
      String studentNo) {

    CreateStudent toCreate() {
      return new CreateStudent(
          trim(name),
          trim(schoolName),
          trim(grade),
          trim(gender),
          trim(phone),
          trim(email),
          null,
          trim(memo),
          blank(guardianName)
              ? null
              : new GuardianInput(
                  guardianName.strip(),
                  trim(guardianPhone),
                  blank(guardianRelation) ? null : guardianRelation.strip()),
          List.of(),
          null,
          trim(studentNo),
          null,
          null);
    }

    private static String trim(String s) {
      return s == null || s.isBlank() ? null : s.strip();
    }
  }

  record ImportRequest(List<ImportRow> rows) {}

  record ImportResult(int created) {}

  private static final int IMPORT_MAX_ROWS = 500;

  /** 학생 등록 화면의 반 선택지 */
  record ClassOption(
      UUID id, String name, String courseName, long tuition, Integer capacity, int enrolled) {}

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final PiiHasher hasher;
  private final StudentTuitions tuitions;
  private final AuditLogger audit;
  private final Validator validator;
  private final Enrollments enrollments;

  StudentController(
      DataSource dataSource,
      AccessGuard guard,
      PiiCipher cipher,
      PiiHasher hasher,
      StudentTuitions tuitions,
      AuditLogger audit,
      Validator validator,
      Enrollments enrollments) {
    this.enrollments = enrollments;
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.cipher = cipher;
    this.hasher = hasher;
    this.tuitions = tuitions;
    this.audit = audit;
    this.validator = validator;
  }

  /** 학생 번호 중복 확인 (등록 화면). next 는 비워 둘 때 자동으로 매길 번호 */
  @GetMapping("/student-no-check")
  @Transactional(readOnly = true)
  StudentNoCheck checkStudentNo(@RequestParam String no) {
    guard.read(Permission.STUDENT_READ);
    String n = no.strip();
    boolean valid = n.matches("^[0-9]{1,9}$");
    return new StudentNoCheck(n, valid && !studentNoTaken(n), nextStudentNo());
  }

  /** 같은 학원에 같은 번호가 있는지 (앞의 0은 무시: 7 = 007) */
  private boolean studentNoTaken(String no) {
    return jdbc.sql(
            "select exists (select 1 from student where student_no = ? or (student_no ~ '^[0-9]+$' and student_no::bigint = ?::bigint))")
        .params(no, no)
        .query(Boolean.class)
        .single();
  }

  private String nextStudentNo() {
    return String.valueOf(
        jdbc.sql(
                "select coalesce(max(student_no::bigint), 1000) + 1 from student where student_no ~ '^[0-9]+$'")
            .query(Long.class)
            .single());
  }

  @GetMapping
  @Transactional(readOnly = true)
  List<StudentRow> list(
      @RequestParam(required = false) String status, @RequestParam(required = false) String q) {
    guard.read(Permission.STUDENT_READ);
    String keyword = q == null ? "" : q.strip();
    return jdbc.sql(
            """
            select s.id, s.student_no, s.name, s.grade, s.school_name, s.status, s.enrolled_on, g.name as guardian_name, g.phone_enc,
                   coalesce((select array_agg(cg.name order by cg.name) from enrollment e join class_group cg on cg.id = e.class_group_id
                              where e.student_id = s.id and e.end_date is null), '{}') as class_names,
                   coalesce((select sum(t.amount - t.discount_amount) from student_tuition t
                              where t.student_id = s.id and t.start_month <= date_trunc('month', current_date)
                                and (t.end_month is null or t.end_month >= date_trunc('month', current_date))), 0) as monthly_tuition
              from student s
              left join lateral (select g.name, g.phone_enc from student_guardian sg join guardian g on g.id = sg.guardian_id
                                  where sg.student_id = s.id order by sg.is_primary desc limit 1) g on true
             where (? = '' or s.status = ?)
               and (? = '' or s.name like '%' || ? || '%' or s.student_no = ? or s.phone_last4 = ?)
             order by s.student_no::bigint desc
            """)
        .params(nz(status), nz(status), keyword, keyword, keyword, keyword)
        .query(
            (rs, i) ->
                new StudentRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("student_no"),
                    rs.getString("name"),
                    rs.getString("grade"),
                    rs.getString("school_name"),
                    rs.getString("status"),
                    rs.getString("guardian_name"),
                    guardianPhone(rs.getBytes("phone_enc")),
                    rs.getObject("enrolled_on", LocalDate.class),
                    strings(rs.getArray("class_names")),
                    rs.getLong("monthly_tuition")))
        .list();
  }

  /** 학생 등록 시 고를 수 있는 반 (운영 중인 반, 기본 수강료·정원 포함) */
  @GetMapping("/class-options")
  @Transactional(readOnly = true)
  List<ClassOption> classOptions() {
    guard.read(Permission.STUDENT_WRITE);
    return jdbc.sql(
            """
            select cg.id, cg.name, c.name as course_name, cg.tuition_amount, cg.capacity,
                   (select count(*) from enrollment e where e.class_group_id = cg.id and e.end_date is null) as enrolled
              from class_group cg join course c on c.id = cg.course_id
             where cg.status = 'ACTIVE'
             order by cg.name
            """)
        .query(
            (rs, i) ->
                new ClassOption(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("course_name"),
                    rs.getLong("tuition_amount"),
                    rs.getObject("capacity", Integer.class),
                    rs.getInt("enrolled")))
        .list();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  StudentRow create(@Valid @RequestBody CreateStudent r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    List<TuitionItem> items = r.tuitions() == null ? List.of() : r.tuitions();
    boolean enrolledStatus = blank(r.status()) || "ENROLLED".equals(r.status());
    if (!enrolledStatus && !items.isEmpty()) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "휴원·퇴원 상태로 등록할 때는 수강 반·수강료를 넣을 수 없습니다.");
    }
    if (!items.isEmpty()) {
      guard.write(Permission.BILLING_WRITE);
    }
    Set<UUID> classIds = new HashSet<>();
    for (TuitionItem item : items) {
      if (item.classGroupId() != null && !classIds.add(item.classGroupId())) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "같은 반을 두 번 선택했습니다.");
      }
    }
    UUID tenantId = user.tenantId();
    // 상담 문의에서 등록: 아직 학생과 연결되지 않은 문의여야 한다. 보호자 연락처를 비우면 문의 번호를 쓴다
    String leadPhone = null;
    if (r.leadId() != null) {
      record Lead(String status, UUID studentId, byte[] phoneEnc) {}
      Lead lead =
          jdbc.sql(
                  "select status, converted_student_id, phone_enc from consultation_lead where id = ? for update")
              .param(r.leadId())
              .query(
                  (rs, i) -> new Lead(rs.getString(1), rs.getObject(2, UUID.class), rs.getBytes(3)))
              .optional()
              .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "상담 문의를 찾을 수 없습니다."));
      if (lead.studentId() != null) {
        throw new BusinessException(ErrorCode.INVALID_STATE, "이미 학생으로 등록된 상담 문의입니다.");
      }
      leadPhone = cipher.decrypt(lead.phoneEnc());
    }
    String guardianPhone =
        r.guardian() == null
            ? null
            : blank(r.guardian().phone()) ? leadPhone : r.guardian().phone();
    if (r.guardian() != null && guardianPhone == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "보호자 연락처를 입력하세요.");
    }
    Integer limit = guard.limit(tenantId, "STUDENT_LIMIT");
    long enrolled =
        jdbc.sql("select count(*) from student where status = 'ENROLLED'")
            .query(Long.class)
            .single();
    if (enrolledStatus && limit != null && enrolled >= limit) {
      throw new BusinessException(
          ErrorCode.STUDENT_LIMIT_EXCEEDED, "현재 요금제의 재원생 한도 " + limit + "명을 초과합니다. 요금제를 업그레이드하세요.");
    }
    UUID branchId = jdbc.sql("select id from branch where is_default").query(UUID.class).single();
    Inserted inserted = insert(tenantId, branchId, r, guardianPhone);
    UUID studentId = inserted.id();
    String studentNo = inserted.studentNo();
    if (r.leadId() != null) {
      jdbc.sql(
              "update consultation_lead set status = 'CONVERTED', converted_student_id = ?, updated_at = now() where id = ?")
          .params(studentId, r.leadId())
          .update();
    }
    LocalDate today = LocalDate.now(KST);
    for (TuitionItem item : items) {
      UUID enrollmentId =
          item.classGroupId() == null
              ? null
              : enrollments.enroll(tenantId, studentId, item.classGroupId(), today);
      tuitions.create(
          tenantId,
          studentId,
          enrollmentId,
          new TuitionInput(
              item.classGroupId(),
              item.name(),
              item.amount(),
              item.discount() == null ? 0 : item.discount(),
              item.discountReason(),
              YearMonth.from(today),
              null,
              item.memo()),
          user.memberId());
    }
    return list("", studentNo).stream()
        .filter(s -> s.id().equals(studentId))
        .findFirst()
        .orElseThrow();
  }

  /**
   * 엑셀 일괄 등록 (FR-AC-010). 화면이 엑셀 파일을 읽어 행 단위로 보낸다.
   *
   * <p>한 행이라도 잘못되면 아무것도 등록하지 않는다. 같은 이름·같은 보호자 연락처의 학생이 이미 있거나 파일 안에서 겹치면 중복으로 거부한다. 반 배정·수강료는 등록 후
   * 학생별로 한다.
   */
  @PostMapping("/import")
  @Transactional
  ImportResult importStudents(@RequestBody ImportRequest request) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    List<ImportRow> rows = request == null || request.rows() == null ? List.of() : request.rows();
    if (rows.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "등록할 학생이 없습니다.");
    }
    if (rows.size() > IMPORT_MAX_ROWS) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "한 번에 " + IMPORT_MAX_ROWS + "명까지 등록할 수 있습니다.");
    }
    UUID tenantId = user.tenantId();
    List<String> errors = new ArrayList<>();
    List<CreateStudent> students = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < rows.size(); i++) {
      ImportRow row = rows.get(i);
      String label = (row.rowNo() == null ? i + 2 : row.rowNo()) + "행";
      CreateStudent s = row.toCreate();
      String invalid =
          validator.validate(s).stream()
              .map(v -> v.getMessage())
              .distinct()
              .sorted()
              .collect(Collectors.joining(", "));
      if (!invalid.isEmpty()) {
        errors.add(label + ": " + invalid);
      }
      if (s.guardian() == null && !blank(row.guardianPhone())) {
        errors.add(label + ": 보호자 이름을 입력하세요");
      }
      if (s.guardian() != null && blank(s.guardian().phone())) {
        errors.add(label + ": 보호자 연락처를 입력하세요");
      }
      if (s.guardian() != null && !blank(s.guardian().phone()) && !blank(s.name())) {
        String key = s.name().strip() + "|" + s.guardian().phone().replaceAll("\\D", "");
        if (!seen.add(key)) {
          errors.add(label + ": 파일 안에 같은 학생(이름·보호자 연락처)이 두 번 있습니다");
        } else if (exists(s.name().strip(), s.guardian().phone())) {
          errors.add(label + ": 이미 등록된 학생입니다 (이름·보호자 연락처가 같음)");
        }
      }
      students.add(s);
    }
    if (!errors.isEmpty()) {
      String head = String.join("\n", errors.subList(0, Math.min(5, errors.size())));
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED,
          errors.size() > 5 ? head + "\n외 " + (errors.size() - 5) + "건" : head);
    }
    Integer limit = guard.limit(tenantId, "STUDENT_LIMIT");
    long enrolled =
        jdbc.sql("select count(*) from student where status = 'ENROLLED'")
            .query(Long.class)
            .single();
    if (limit != null && enrolled + students.size() > limit) {
      throw new BusinessException(
          ErrorCode.STUDENT_LIMIT_EXCEEDED,
          "현재 요금제의 재원생 한도 "
              + limit
              + "명을 초과합니다 (현재 "
              + enrolled
              + "명 + 등록 "
              + students.size()
              + "명). 요금제를 업그레이드하세요.");
    }
    UUID branchId = jdbc.sql("select id from branch where is_default").query(UUID.class).single();
    for (CreateStudent s : students) {
      insert(tenantId, branchId, s, s.guardian() == null ? null : s.guardian().phone());
    }
    audit.record(
        ActorType.USER,
        user.userId(),
        tenantId,
        "STUDENT_IMPORT",
        "STUDENT",
        null,
        Map.of("count", students.size()));
    return new ImportResult(students.size());
  }

  /** 같은 이름이면서 같은 연락처의 보호자와 연결된 학생이 있는지 */
  private boolean exists(String name, String guardianPhone) {
    return jdbc.sql(
            """
            select exists (select 1 from student s join student_guardian sg on sg.student_id = s.id
                             join guardian g on g.id = sg.guardian_id
                            where s.name = ? and g.phone_hash = ?)
            """)
        .params(name, hasher.hashPhone(guardianPhone))
        .query(Boolean.class)
        .single();
  }

  private record Inserted(UUID id, String studentNo) {}

  /** 학생과 기본 보호자를 저장한다. 같은 연락처의 보호자가 있으면 그 보호자에 연결한다(형제·자매). */
  private Inserted insert(UUID tenantId, UUID branchId, CreateStudent r, String guardianPhone) {
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("student-no:" + tenantId)
        .query()
        .listOfRows();
    String studentNo;
    if (!blank(r.studentNo())) {
      studentNo = r.studentNo().strip();
      if (!studentNo.matches("^[0-9]{1,9}$")) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학생 번호는 숫자 1~9자리입니다.");
      }
      if (studentNoTaken(studentNo)) {
        throw new BusinessException(ErrorCode.CONFLICT, "이미 사용 중인 학생 번호입니다: " + studentNo);
      }
    } else {
      studentNo = nextStudentNo();
    }
    String phone = blank(r.phone()) ? null : r.phone();
    UUID studentId =
        jdbc.sql(
                """
                insert into student (tenant_id, branch_id, student_no, name, gender, school_name, grade, phone_enc, phone_hash, phone_last4, email,
                                     address_enc, memo, status, enrolled_on, withdrawn_on)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                tenantId,
                branchId,
                studentNo,
                r.name().strip(),
                blank(r.gender()) ? null : r.gender(),
                r.schoolName(),
                r.grade(),
                cipher.encrypt(phone),
                hasher.hashPhone(phone),
                Masking.phoneLast4(phone),
                email(r.email()),
                cipher.encrypt(blank(r.address()) ? null : r.address().strip()),
                r.memo(),
                blank(r.status()) ? "ENROLLED" : r.status(),
                r.enrolledOn() == null ? LocalDate.now(KST) : r.enrolledOn(),
                "WITHDRAWN".equals(r.status()) ? LocalDate.now(KST) : null)
            .query(UUID.class)
            .single();
    if (r.guardian() != null) {
      String gPhone = guardianPhone;
      String gHash = hasher.hashPhone(gPhone);
      UUID guardianId =
          jdbc.sql("select id from guardian where phone_hash = ?")
              .param(gHash)
              .query(UUID.class)
              .optional()
              .orElseGet(
                  () ->
                      jdbc.sql(
                              "insert into guardian (tenant_id, name, phone_enc, phone_hash, phone_last4) values (?, ?, ?, ?, ?) returning id")
                          .params(
                              tenantId,
                              r.guardian().name().strip(),
                              cipher.encrypt(gPhone),
                              gHash,
                              Masking.phoneLast4(gPhone))
                          .query(UUID.class)
                          .single());
      jdbc.sql(
              "insert into student_guardian (tenant_id, student_id, guardian_id, relation, is_primary) values (?, ?, ?, ?, true)")
          .params(
              tenantId,
              studentId,
              guardianId,
              r.guardian().relation() == null ? "MOTHER" : r.guardian().relation())
          .update();
    }
    return new Inserted(studentId, studentNo);
  }

  /** 학생 상세 (수정 화면용). 연락처는 마스킹해서 준다. */
  @GetMapping("/{id}")
  @Transactional(readOnly = true)
  StudentView get(@PathVariable UUID id) {
    guard.read(Permission.STUDENT_READ);
    return jdbc.sql(
            """
            select s.*, g.name as guardian_name, g.phone_enc as guardian_phone, g.relation,
                   exists (select 1 from student_photo p where p.student_id = s.id) as has_photo,
                   coalesce((select array_agg(cg.name order by cg.name) from enrollment e join class_group cg on cg.id = e.class_group_id
                              where e.student_id = s.id and e.end_date is null), '{}') as class_names,
                   coalesce((select sum(t.amount - t.discount_amount) from student_tuition t
                              where t.student_id = s.id and t.start_month <= date_trunc('month', current_date)
                                and (t.end_month is null or t.end_month >= date_trunc('month', current_date))), 0) as monthly_tuition
              from student s
              left join lateral (select g.name, g.phone_enc, sg.relation from student_guardian sg join guardian g on g.id = sg.guardian_id
                                  where sg.student_id = s.id order by sg.is_primary desc limit 1) g on true
             where s.id = ?
            """)
        .param(id)
        .query(
            (rs, i) ->
                new StudentView(
                    id,
                    rs.getString("student_no"),
                    rs.getString("name"),
                    rs.getString("gender"),
                    rs.getString("grade"),
                    rs.getString("school_name"),
                    maskedPhone(rs.getBytes("phone_enc")),
                    rs.getString("email"),
                    rs.getBytes("address_enc") == null
                        ? null
                        : cipher.decrypt(rs.getBytes("address_enc")),
                    rs.getBoolean("has_photo"),
                    rs.getString("status"),
                    rs.getString("memo"),
                    rs.getObject("enrolled_on", LocalDate.class),
                    rs.getString("guardian_name") == null
                        ? null
                        : new GuardianView(
                            rs.getString("guardian_name"),
                            guardianPhone(rs.getBytes("guardian_phone")),
                            rs.getString("relation")),
                    strings(rs.getArray("class_names")),
                    rs.getLong("monthly_tuition")))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
  }

  /** 학생 기본 정보·기본 보호자 수정 */
  @PutMapping("/{id}")
  @Transactional
  StudentView update(@PathVariable UUID id, @Valid @RequestBody UpdateStudent r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    requireStudent(id);
    jdbc.sql(
            """
            update student set name = ?, gender = ?, school_name = ?, grade = ?, memo = ? where id = ?
            """)
        .params(
            r.name().strip(),
            blank(r.gender()) ? null : r.gender(),
            blank(r.schoolName()) ? null : r.schoolName().strip(),
            blank(r.grade()) ? null : r.grade(),
            blank(r.memo()) ? null : r.memo(),
            id)
        .update();
    if (r.phone() != null) {
      String phone = blank(r.phone()) ? null : r.phone();
      jdbc.sql("update student set phone_enc = ?, phone_hash = ?, phone_last4 = ? where id = ?")
          .params(cipher.encrypt(phone), hasher.hashPhone(phone), Masking.phoneLast4(phone), id)
          .update();
    }
    if (r.email() != null) {
      jdbc.sql("update student set email = ? where id = ?").params(email(r.email()), id).update();
    }
    if (r.enrolledOn() != null) {
      jdbc.sql("update student set enrolled_on = ? where id = ?")
          .params(r.enrolledOn(), id)
          .update();
    }
    if (r.address() != null) {
      jdbc.sql("update student set address_enc = ? where id = ?")
          .params(cipher.encrypt(blank(r.address()) ? null : r.address().strip()), id)
          .update();
    }
    if (r.guardian() != null) {
      updatePrimaryGuardian(user.tenantId(), id, r.guardian());
    }
    return get(id);
  }

  /**
   * 학생 삭제 — 퇴원(WITHDRAWN) 처리된 학생만 지울 수 있다. 재원·휴원 학생은 409.
   *
   * <p>학생과 관련된 기록과 개인정보를 모두 지운다: 상담(상담 기록·상담 요청·답변, 이 학생으로 전환된 신규 상담), 결제 없는 청구서, 출결·등하원, 반
   * 배정·수강료·할인, 성적·과제·학습·포인트, 사진·일정, 다른 학생과 연결되지 않은 보호자. 문자 발송 이력은 포인트 차감 근거라 행은 남기되 학생·보호자 연결과
   * 연락처·발송 문구를 지운다.
   */
  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    record Target(String studentNo, String status) {}
    Target target =
        jdbc.sql("select student_no, status from student where id = ? for update")
            .param(id)
            .query((rs, i) -> new Target(rs.getString(1), rs.getString(2)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다."));
    if (!"WITHDRAWN".equals(target.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "퇴원 처리된 학생만 삭제할 수 있습니다. 먼저 퇴원 처리하세요.");
    }
    // 이 학생에게만 연결된 보호자 (다른 학생과도 연결된 보호자는 남긴다)
    UUID[] guardians =
        jdbc.sql(
                """
                select sg.guardian_id from student_guardian sg
                 where sg.student_id = ?
                   and not exists (select 1 from student_guardian o
                                    where o.guardian_id = sg.guardian_id and o.student_id <> sg.student_id)
                """)
            .param(id)
            .query(UUID.class)
            .list()
            .toArray(UUID[]::new);

    // 문자 발송 이력: 행(포인트 차감 근거)은 남기고 개인정보만 지운다. 아직 안 나간 건은 실패로 돌린다
    purge(
        """
        update message_recipient set status = 'FAILED', result_code = 'STUDENT_DELETED'
         where status = 'PENDING' and (student_id = ? or guardian_id = any(?))
        """,
        id,
        guardians);
    int messages =
        purge(
            """
            update message_recipient
               set student_id = null, guardian_id = null, phone_enc = ?, phone_hash = null,
                   rendered_content = '(삭제된 학생)', template_params = null
             where student_id = ? or guardian_id = any(?)
            """,
            cipher.encrypt(""),
            id,
            guardians);

    // 상담: 상담 기록, 상담 요청·답변, 이 학생으로 전환된 신규 상담(리드)과 그 기록
    int consults =
        purge(
            """
            delete from consultation_note
             where student_id = ?
                or lead_id in (select l.id from consultation_lead l where l.converted_student_id = ?)
            """,
            id,
            id);
    purge(
        """
        delete from consultation_request_reply
         where request_id in (select r.id from consultation_request r where r.student_id = ? or r.guardian_id = any(?))
        """,
        id,
        guardians);
    consults +=
        purge(
            "delete from consultation_request where student_id = ? or guardian_id = any(?)",
            id,
            guardians);
    consults += purge("delete from consultation_lead where converted_student_id = ?", id);

    // 청구·수납: 결제가 한 번도 없는 청구서는 지우고, 결제가 있는 청구서(수납·환불 기록)는 남기되 학생 연결과 납부자 이름·결제 링크를 지운다
    purge(
        """
        delete from invoice_item
         where invoice_id in (select i.id from invoice i where i.student_id = ?
                                 and not exists (select 1 from tuition_payment p where p.invoice_id = i.id))
        """,
        id);
    int invoices =
        purge(
            """
            delete from invoice i where i.student_id = ?
               and not exists (select 1 from tuition_payment p where p.invoice_id = i.id)
            """,
            id);
    purge(
        """
        update tuition_payment set payer_name = null
         where invoice_id in (select id from invoice where student_id = ?)
        """,
        id);
    int keptInvoices =
        purge(
            """
            update invoice set student_id = null, pay_link_token = null, payssam_url = null, updated_at = now()
             where student_id = ?
            """,
            id);
    // 다른 청구서에 묶인 항목은 남기고 이 학생 수강료와의 연결만 끊는다
    purge(
        """
        update invoice_item set student_tuition_id = null
         where student_tuition_id in (select id from student_tuition where student_id = ?)
        """,
        id);

    // 학습·과제·성적·포인트
    purge(
        "delete from worksheet_answer where assignment_id in (select id from worksheet_assignment where student_id = ?)",
        id);
    int attendance = purge("delete from attendance where student_id = ?", id);
    int checkins = purge("delete from checkin_log where student_id = ?", id);
    for (String table :
        List.of(
            "worksheet_assignment",
            "assignment_submission",
            "exam_score",
            "learning_report",
            "clinic_booking",
            "point_grant",
            "point_event_student",
            "student_tuition_history",
            "student_tuition",
            "student_discount",
            "enrollment",
            "student_status_history")) {
      purge("delete from " + table + " where student_id = ?", id);
    }
    // 학생 본인 (사진·일정·보호자 연결·진도·단원 점수·학습 기록은 함께 지워진다)
    purge("delete from student where id = ?", id);
    // 이 학생에게만 연결된 보호자 개인정보
    int guardianCount = purge("delete from guardian where id = any(?)", (Object) guardians);

    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "STUDENT_DELETE",
        "STUDENT",
        id,
        Map.of(
            "studentNo", target.studentNo(),
            "consults", String.valueOf(consults),
            "invoicesDeleted", String.valueOf(invoices),
            "invoicesKept", String.valueOf(keptInvoices),
            "attendance", String.valueOf(attendance),
            "checkins", String.valueOf(checkins),
            "guardians", String.valueOf(guardianCount),
            "messagesScrubbed", String.valueOf(messages)));
  }

  private int purge(String sql, Object... params) {
    return jdbc.sql(sql).params(params).update();
  }

  private void updatePrimaryGuardian(UUID tenantId, UUID studentId, UpdateGuardian g) {
    record Link(UUID guardianId, String relation) {}
    Link current =
        jdbc.sql(
                "select guardian_id, relation from student_guardian where student_id = ? order by is_primary desc limit 1")
            .param(studentId)
            .query((rs, i) -> new Link(rs.getObject(1, UUID.class), rs.getString(2)))
            .optional()
            .orElse(null);
    String relation =
        g.relation() != null ? g.relation() : current != null ? current.relation() : "MOTHER";
    UUID guardianId = current == null ? null : current.guardianId();
    if (!blank(g.phone())) {
      String hash = hasher.hashPhone(g.phone());
      guardianId =
          jdbc.sql("select id from guardian where phone_hash = ?")
              .param(hash)
              .query(UUID.class)
              .optional()
              .orElseGet(
                  () ->
                      jdbc.sql(
                              "insert into guardian (tenant_id, name, phone_enc, phone_hash, phone_last4) values (?, ?, ?, ?, ?) returning id")
                          .params(
                              tenantId,
                              g.name().strip(),
                              cipher.encrypt(g.phone()),
                              hash,
                              Masking.phoneLast4(g.phone()))
                          .query(UUID.class)
                          .single());
    }
    if (guardianId == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "보호자 연락처를 입력하세요.");
    }
    jdbc.sql("update guardian set name = ? where id = ?")
        .params(g.name().strip(), guardianId)
        .update();
    if (current == null || !current.guardianId().equals(guardianId)) {
      if (current != null) {
        jdbc.sql("delete from student_guardian where student_id = ? and guardian_id = ?")
            .params(studentId, current.guardianId())
            .update();
      }
      jdbc.sql("delete from student_guardian where student_id = ? and guardian_id = ?")
          .params(studentId, guardianId)
          .update();
      jdbc.sql(
              "insert into student_guardian (tenant_id, student_id, guardian_id, relation, is_primary) values (?, ?, ?, ?, true)")
          .params(tenantId, studentId, guardianId, relation)
          .update();
    } else {
      jdbc.sql("update student_guardian set relation = ? where student_id = ? and guardian_id = ?")
          .params(relation, studentId, guardianId)
          .update();
    }
  }

  private void requireStudent(UUID id) {
    boolean exists =
        jdbc.sql("select exists (select 1 from student where id = ?)")
            .param(id)
            .query(Boolean.class)
            .single();
    if (!exists) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
  }

  private static List<String> strings(Array array) throws SQLException {
    return array == null ? List.of() : List.of((String[]) array.getArray());
  }

  private String maskedPhone(byte[] enc) {
    return enc == null ? null : Masking.phone(cipher.decrypt(enc));
  }

  /** 보호자 연락처는 가리지 않고 보여 준다 (010-1234-5678) */
  private String guardianPhone(byte[] enc) {
    return enc == null ? null : Masking.phoneFormatted(cipher.decrypt(enc));
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  /** 메일 주소는 소문자로 모아 둔다. 비어 있으면 저장하지 않는다 */
  private static String email(String email) {
    return blank(email) ? null : email.strip().toLowerCase();
  }

  private static String nz(String s) {
    return s == null ? "" : s.strip();
  }
}
