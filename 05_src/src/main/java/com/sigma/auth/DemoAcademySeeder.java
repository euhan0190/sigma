package com.sigma.auth;

import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.db.PlatformDb;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 로컬 데모 학원에 수업·학습·상담·공지 예시 데이터를 넣는다 ({@code sigma.bootstrap.demo.enabled=true}일 때만).
 *
 * <p>과목이 하나도 없을 때 한 번 실행된다: 강사 계정 3명(teacher1~3 / teacher123!), 과목·강의실, 반 7개와 주간 시간표, 학년에 맞는 재원생 반
 * 배정(학생 수강료 포함), 지난 5주 수업 회차와 출결, 과제·시험·상담·공지. 연락처는 실제로 쓰지 않는 010-0000-xxxx 번호대.
 */
@Component
@Order(110) // 데모 학원(AuthBootstrap)·데모 학생(DemoStudentSeeder) 다음
class DemoAcademySeeder implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(DemoAcademySeeder.class);
  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final String TEACHER_PASSWORD = "teacher123!";

  private record Teacher(String loginId, String name, String subject) {}

  private record ClassSpec(
      String name,
      String subject,
      String grade,
      int teacher,
      int capacity,
      long tuition,
      String textbook,
      int[] days,
      String start,
      String end,
      int room) {}

  private static final List<Teacher> TEACHERS =
      List.of(
          new Teacher("teacher1", "박정민", "수학"),
          new Teacher("teacher2", "이수현", "영어"),
          new Teacher("teacher3", "최하늘", "국어"));

  private static final List<ClassSpec> CLASSES =
      List.of(
          new ClassSpec(
              "중1 수학 기본반",
              "수학",
              "중1",
              0,
              14,
              280000,
              "개념원리 중1-2",
              new int[] {1, 3},
              "17:00",
              "19:00",
              0),
          new ClassSpec(
              "중2 수학 심화반",
              "수학",
              "중2",
              0,
              12,
              320000,
              "블랙라벨 중2-2",
              new int[] {2, 4},
              "17:00",
              "19:00",
              0),
          new ClassSpec(
              "고1 수학 내신반",
              "수학",
              "고1",
              0,
              12,
              380000,
              "쎈 수학(상)",
              new int[] {1, 3},
              "19:30",
              "21:30",
              1),
          new ClassSpec(
              "중등 영어 문법반",
              "영어",
              "중2",
              1,
              16,
              260000,
              "Grammar Zone 기본",
              new int[] {2, 4},
              "17:00",
              "18:30",
              1),
          new ClassSpec(
              "고1 영어 독해반",
              "영어",
              "고1",
              1,
              14,
              340000,
              "리딩 파워 고1",
              new int[] {1, 3},
              "19:30",
              "21:00",
              2),
          new ClassSpec(
              "초등 국어 논술반",
              "국어",
              "초5",
              2,
              10,
              220000,
              "초등 독서논술",
              new int[] {5},
              "16:00",
              "18:00",
              3),
          new ClassSpec(
              "중등 과학 탐구반", "과학", "중1", 2, 12, 240000, "오투 과학", new int[] {6}, "10:00", "12:00", 3));

  private final PlatformDb db;
  private final PasswordEncoder passwordEncoder;
  private final PiiCipher cipher;
  private final PiiHasher hasher;
  private final boolean demoEnabled;

  DemoAcademySeeder(
      PlatformDb db,
      PasswordEncoder passwordEncoder,
      PiiCipher cipher,
      PiiHasher hasher,
      @Value("${sigma.bootstrap.demo.enabled:false}") boolean demoEnabled) {
    this.db = db;
    this.passwordEncoder = passwordEncoder;
    this.cipher = cipher;
    this.hasher = hasher;
    this.demoEnabled = demoEnabled;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!demoEnabled) {
      return;
    }
    Optional<UUID> tenant =
        db.jdbc()
            .sql(
                """
                select m.tenant_id from tenant_member m join user_account u on u.id = m.user_id
                 where u.login_id = 'owner' limit 1
                """)
            .query(UUID.class)
            .optional();
    if (tenant.isEmpty()) {
      return;
    }
    UUID tenantId = tenant.get();
    seedDiscountPolicies(tenantId);
    boolean seeded =
        db.jdbc()
            .sql("select exists (select 1 from subject where tenant_id = ?)")
            .param(tenantId)
            .query(Boolean.class)
            .single();
    if (seeded) {
      return;
    }
    db.transaction().executeWithoutResult(status -> seed(tenantId));
    log.info("[로컬] 데모 학원에 수업·출결·학습·상담·공지 예시 데이터를 넣었습니다. 강사 로그인: teacher1~3 / {}", TEACHER_PASSWORD);
  }

  private void seed(UUID tenantId) {
    Random rnd = new Random(20261014L);
    LocalDate today = LocalDate.now(KST);
    LocalDate classStart = today.minusDays(35);
    UUID branchId =
        db.jdbc()
            .sql("select id from branch where tenant_id = ? and is_default")
            .param(tenantId)
            .query(UUID.class)
            .single();
    UUID ownerMember =
        db.jdbc()
            .sql(
                """
                select m.id from tenant_member m join tenant_role r on r.id = m.role_id
                 where m.tenant_id = ? and r.code = 'OWNER' limit 1
                """)
            .param(tenantId)
            .query(UUID.class)
            .single();

    // 강사 계정
    UUID teacherRole =
        db.jdbc()
            .sql("select id from tenant_role where tenant_id = ? and code = 'TEACHER'")
            .param(tenantId)
            .query(UUID.class)
            .single();
    List<UUID> teachers = new ArrayList<>();
    for (int i = 0; i < TEACHERS.size(); i++) {
      Teacher t = TEACHERS.get(i);
      String phone = String.format("010-0000-%04d", 9001 + i);
      UUID userId =
          db.jdbc()
              .sql("select id from user_account where login_id = ?")
              .param(t.loginId())
              .query(UUID.class)
              .optional()
              .orElseGet(
                  () ->
                      db.jdbc()
                          .sql(
                              """
                              insert into user_account (login_id, email, password_hash, name, phone_enc, phone_hash)
                              values (?, ?, ?, ?, ?, ?) returning id
                              """)
                          .params(
                              t.loginId(),
                              t.loginId() + "@sigma.example",
                              passwordEncoder.encode(TEACHER_PASSWORD),
                              t.name(),
                              cipher.encrypt(phone),
                              hasher.hashPhone(phone))
                          .query(UUID.class)
                          .single());
      teachers.add(
          db.jdbc()
              .sql(
                  """
                  insert into tenant_member (tenant_id, user_id, role_id, display_name, subject, joined_on)
                  values (?, ?, ?, ?, ?, ?) returning id
                  """)
              .params(
                  tenantId,
                  userId,
                  teacherRole,
                  t.name(),
                  t.subject(),
                  today.minusDays(400 - i * 90))
              .query(UUID.class)
              .single());
    }

    // 과목·강의실
    Map<String, UUID> subjects = new java.util.LinkedHashMap<>();
    int order = 1;
    for (String name : List.of("수학", "영어", "국어", "과학")) {
      subjects.put(
          name,
          db.jdbc()
              .sql(
                  "insert into subject (tenant_id, name, sort_order) values (?, ?, ?) returning id")
              .params(tenantId, name, order++)
              .query(UUID.class)
              .single());
    }
    List<UUID> rooms = new ArrayList<>();
    int[][] roomSpec = {{101, 14}, {102, 16}, {103, 14}, {201, 12}};
    for (int[] r : roomSpec) {
      rooms.add(
          db.jdbc()
              .sql(
                  "insert into classroom (tenant_id, branch_id, name, capacity) values (?, ?, ?, ?) returning id")
              .params(tenantId, branchId, r[0] + "호", r[1])
              .query(UUID.class)
              .single());
    }

    // 반·시간표
    List<UUID> classIds = new ArrayList<>();
    for (ClassSpec c : CLASSES) {
      UUID courseId =
          db.jdbc()
              .sql(
                  "insert into course (tenant_id, subject_id, name, textbook) values (?, ?, ?, ?) returning id")
              .params(tenantId, subjects.get(c.subject()), c.name() + " 과정", c.textbook())
              .query(UUID.class)
              .single();
      UUID classId =
          db.jdbc()
              .sql(
                  """
                  insert into class_group (tenant_id, branch_id, course_id, name, teacher_member_id, capacity, start_date,
                                           tuition_amount, grade)
                  values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                  """)
              .params(
                  tenantId,
                  branchId,
                  courseId,
                  c.name(),
                  teachers.get(c.teacher()),
                  c.capacity(),
                  classStart,
                  c.tuition(),
                  c.grade())
              .query(UUID.class)
              .single();
      classIds.add(classId);
      for (int d : c.days()) {
        db.jdbc()
            .sql(
                """
                insert into class_schedule (tenant_id, class_group_id, day_of_week, start_time, end_time, classroom_id, valid_from)
                values (?, ?, ?, ?, ?, ?, ?)
                """)
            .params(
                tenantId,
                classId,
                d,
                LocalTime.parse(c.start()),
                LocalTime.parse(c.end()),
                rooms.get(c.room()),
                classStart)
            .update();
      }
    }

    // 반 배정: 재원생을 학년에 맞는 반에 (정원 안에서). 학생 수강료도 같이 만든다
    List<Map<String, Object>> students =
        db.jdbc()
            .sql(
                "select id, grade from student where tenant_id = ? and status = 'ENROLLED' order by student_no")
            .param(tenantId)
            .query()
            .listOfRows();
    int[] filled = new int[CLASSES.size()];
    for (Map<String, Object> s : students) {
      String grade = (String) s.get("grade");
      if (grade == null) {
        continue;
      }
      List<Integer> fits = new ArrayList<>();
      for (int i = 0; i < CLASSES.size(); i++) {
        if (fitsGrade(CLASSES.get(i), grade) && filled[i] < CLASSES.get(i).capacity() - 2) {
          fits.add(i);
        }
      }
      java.util.Collections.shuffle(fits, rnd);
      // 학년이 정확히 맞는 반을 먼저 (중2 학생 → 중2 수학 심화반)
      fits.sort(
          (x, y) ->
              Boolean.compare(
                  !CLASSES.get(x).grade().equals(grade), !CLASSES.get(y).grade().equals(grade)));
      for (int k = 0; k < Math.min(fits.size(), 1 + rnd.nextInt(2)); k++) {
        int i = fits.get(k);
        filled[i]++;
        enroll(
            tenantId, (UUID) s.get("id"), classIds.get(i), CLASSES.get(i), classStart, ownerMember);
      }
    }

    // 지난 5주 + 다음 2주 정규 회차, 지난 회차 출결
    LocalDate until = today.plusDays(14);
    db.jdbc()
        .sql(
            """
            insert into lesson (tenant_id, class_group_id, starts_at, ends_at, classroom_id, teacher_member_id, type)
            select cg.tenant_id, cg.id, (x.d + s.start_time) at time zone 'Asia/Seoul', (x.d + s.end_time) at time zone 'Asia/Seoul',
                   s.classroom_id, cg.teacher_member_id, 'REGULAR'
              from class_group cg join class_schedule s on s.class_group_id = cg.id
             cross join lateral generate_series(cg.start_date, ?::date, interval '1 day') g(dd)
             cross join lateral (select g.dd::date as d) x
             where cg.tenant_id = ? and extract(isodow from x.d) = s.day_of_week
            on conflict (class_group_id, starts_at) where type = 'REGULAR' do nothing
            """)
        .params(until, tenantId)
        .update();
    List<Map<String, Object>> pairs =
        db.jdbc()
            .sql(
                """
                select l.id as lesson_id, e.student_id, l.teacher_member_id
                  from lesson l join enrollment e on e.class_group_id = l.class_group_id
                 where l.tenant_id = ? and l.ends_at < now()
                 order by l.starts_at, e.student_id
                """)
            .param(tenantId)
            .query()
            .listOfRows();
    for (Map<String, Object> p : pairs) {
      int roll = rnd.nextInt(100);
      String status =
          roll < 86
              ? "PRESENT"
              : roll < 92 ? "LATE" : roll < 96 ? "ABSENT" : roll < 98 ? "EARLY_LEAVE" : "EXCUSED";
      db.jdbc()
          .sql(
              """
              insert into attendance (tenant_id, lesson_id, student_id, status, memo, checked_by)
              values (?, ?, ?, ?, ?, ?) on conflict do nothing
              """)
          .params(
              tenantId,
              p.get("lesson_id"),
              p.get("student_id"),
              status,
              "EXCUSED".equals(status) ? "병결 (보호자 연락)" : null,
              p.get("teacher_member_id"))
          .update();
    }

    seedLearning(tenantId, classIds, today, rnd);
    seedConsultations(tenantId, branchId, teachers, ownerMember, today, rnd);
    seedNotices(tenantId, classIds, ownerMember, today);
  }

  /** 할인 정책 (예시 화면과 같은 4개). 정책이 하나도 없을 때만 */
  private void seedDiscountPolicies(UUID tenantId) {
    boolean exists =
        db.jdbc()
            .sql("select exists (select 1 from discount_policy where tenant_id = ?)")
            .param(tenantId)
            .query(Boolean.class)
            .single();
    if (exists) {
      return;
    }
    Object[][] policies = {
      {"형제 할인", "SIBLING", "RATE", 10, true},
      {"장기 수강 (1년 이상)", "LONG_TERM", "RATE", 5, true},
      {"2과목 수강 할인", "MULTI_CLASS", "AMOUNT", 20000, true},
      {"신규 등록 이벤트", "MANUAL", "AMOUNT", 30000, false}
    };
    for (Object[] p : policies) {
      db.jdbc()
          .sql(
              "insert into discount_policy (tenant_id, name, kind, discount_type, discount_value, active) values (?, ?, ?, ?, ?, ?)")
          .params(tenantId, p[0], p[1], p[2], p[3], p[4])
          .update();
    }
  }

  private void enroll(
      UUID tenantId, UUID studentId, UUID classId, ClassSpec c, LocalDate start, UUID actor) {
    UUID enrollmentId =
        db.jdbc()
            .sql(
                "insert into enrollment (tenant_id, student_id, class_group_id, start_date) values (?, ?, ?, ?) returning id")
            .params(tenantId, studentId, classId, start)
            .query(UUID.class)
            .single();
    LocalDate month = start.withDayOfMonth(1);
    UUID tuitionId =
        db.jdbc()
            .sql(
                """
                insert into student_tuition (tenant_id, student_id, class_group_id, enrollment_id, name, amount, start_month,
                                             created_by, updated_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                tenantId,
                studentId,
                classId,
                enrollmentId,
                c.name() + " 수강료",
                c.tuition(),
                month,
                actor,
                actor)
            .query(UUID.class)
            .single();
    db.jdbc()
        .sql(
            """
            insert into student_tuition_history (tenant_id, student_tuition_id, student_id, name, action, amount, discount_amount,
                                                 start_month, changed_by)
            values (?, ?, ?, ?, 'CREATE', ?, 0, ?, ?)
            """)
        .params(tenantId, tuitionId, studentId, c.name() + " 수강료", c.tuition(), month, actor)
        .update();
  }

  private static boolean fitsGrade(ClassSpec c, String grade) {
    if (c.name().startsWith("중등")) {
      return grade.startsWith("중");
    }
    if (c.name().startsWith("초등")) {
      return grade.startsWith("초");
    }
    return c.grade().equals(grade) || (c.grade().startsWith("고") && grade.startsWith("고"));
  }

  private void seedLearning(UUID tenantId, List<UUID> classIds, LocalDate today, Random rnd) {
    String[][] titles = {
      {"단원평가 대비 오답노트", "교재 3단원 연습문제"},
      {"심화 문제 20선", "서술형 대비 풀이 정리"},
      {"내신 기출 1회분", "개념 정리 노트"},
      {"Unit 5 문법 워크북", "단어 테스트 준비"},
      {"독해 지문 10개 요약", "어휘 리스트 암기"},
      {"독서 감상문", "논술 개요 작성"},
      {"실험 보고서", "단원 요약 정리"}
    };
    for (int i = 0; i < classIds.size(); i++) {
      UUID classId = classIds.get(i);
      List<UUID> roster =
          db.jdbc()
              .sql(
                  "select student_id from enrollment where class_group_id = ? and end_date is null")
              .param(classId)
              .query(UUID.class)
              .list();
      for (int k = 0; k < 2; k++) {
        LocalDate due = k == 0 ? today.minusDays(5) : today.plusDays(3);
        UUID assignmentId =
            db.jdbc()
                .sql(
                    "insert into assignment (tenant_id, class_group_id, title, due_at) values (?, ?, ?, ?) returning id")
                .params(
                    tenantId,
                    classId,
                    titles[i][k],
                    due.atTime(22, 0).atZone(KST).toOffsetDateTime())
                .query(UUID.class)
                .single();
        for (UUID s : roster) {
          boolean submitted = k == 0 ? rnd.nextInt(10) < 8 : rnd.nextInt(10) < 4;
          db.jdbc()
              .sql(
                  """
                  insert into assignment_submission (tenant_id, assignment_id, student_id, status, submitted_at)
                  values (?, ?, ?, ?, ?)
                  """)
              .params(
                  tenantId,
                  assignmentId,
                  s,
                  submitted ? "SUBMITTED" : "NOT_SUBMITTED",
                  submitted ? due.minusDays(1).atTime(20, 0).atZone(KST).toOffsetDateTime() : null)
              .update();
        }
      }
      UUID examId =
          db.jdbc()
              .sql(
                  "insert into exam (tenant_id, class_group_id, name, exam_date) values (?, ?, ?, ?) returning id")
              .params(tenantId, classId, "10월 월말평가", today.minusDays(4))
              .query(UUID.class)
              .single();
      for (UUID s : roster) {
        int score = rnd.nextInt(10) == 0 ? -1 : 55 + rnd.nextInt(46);
        db.jdbc()
            .sql(
                "insert into exam_score (tenant_id, exam_id, student_id, score) values (?, ?, ?, ?)")
            .params(tenantId, examId, s, score < 0 ? null : score)
            .update();
      }
    }
  }

  private void seedConsultations(
      UUID tenantId, UUID branchId, List<UUID> teachers, UUID owner, LocalDate today, Random rnd) {
    String[][] leads = {
      {"한도윤", "한미영", "대치중", "중1", "수학", "지인 소개", "NEW"},
      {"송서아", "송은정", "대곡초", "초6", "영어", "블로그", "SCHEDULED"},
      {"문지후", "문수진", "휘문중", "중2", "수학", "전단지", "SCHEDULED"},
      {"배하린", "배지현", "숙명여고", "고1", "영어", "네이버 지도", "CONSULTED"},
      {"남궁현", "남궁선희", "도곡중", "중3", "국어", "지인 소개", "CONSULTED"},
      {"유채윤", "유혜진", "언북초", "초5", "국어", "인스타그램", "CONVERTED"},
      {"고태민", "고정은", "개포고", "고1", "수학", "블로그", "LOST"}
    };
    for (int i = 0; i < leads.length; i++) {
      String[] l = leads[i];
      String phone = String.format("010-0000-%04d", 8001 + i);
      var scheduled =
          "SCHEDULED".equals(l[6])
              ? today.plusDays(1 + i % 3).atTime(15 + i % 4, 0).atZone(KST).toOffsetDateTime()
              : null;
      UUID leadId =
          db.jdbc()
              .sql(
                  """
                  insert into consultation_lead (tenant_id, branch_id, student_name, guardian_name, phone_enc, phone_hash,
                                                 school_name, grade, interest, source, status, scheduled_at, assignee_member_id,
                                                 lost_reason, created_at)
                  values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                  """)
              .params(
                  tenantId,
                  branchId,
                  l[0],
                  l[1],
                  cipher.encrypt(phone),
                  hasher.hashPhone(phone),
                  l[2],
                  l[3],
                  l[4],
                  l[5],
                  l[6],
                  scheduled,
                  i % 2 == 0 ? owner : teachers.get(i % teachers.size()),
                  "LOST".equals(l[6]) ? "통학 거리" : null,
                  today.minusDays(2 + i * 2).atTime(11, 0).atZone(KST).toOffsetDateTime())
              .query(UUID.class)
              .single();
      if (!"NEW".equals(l[6]) && !"SCHEDULED".equals(l[6])) {
        db.jdbc()
            .sql(
                """
                insert into consultation_note (tenant_id, lead_id, counselor_member_id, consulted_at, channel, content)
                values (?, ?, ?, ?, ?, ?)
                """)
            .params(
                tenantId,
                leadId,
                owner,
                today.minusDays(1 + i).atTime(16, 0).atZone(KST).toOffsetDateTime(),
                rnd.nextBoolean() ? "VISIT" : "PHONE",
                l[4] + " 수업 상담. 현재 성적과 학교 진도 확인, 레벨 테스트 안내.")
            .update();
      }
    }
  }

  private void seedNotices(UUID tenantId, List<UUID> classIds, UUID owner, LocalDate today) {
    String[][] notices = {
      {"10월 휴원 안내", "10월 9일(목) 한글날은 휴원합니다. 해당일 수업은 보강 일정으로 안내드립니다.", "ALL", "true"},
      {"2학기 기말고사 대비 특강", "11월 중 주말 특강을 운영합니다. 신청은 데스크로 문의해 주세요.", "ALL", "false"},
      {"중2 수학 심화반 교재 변경", "다음 주부터 블랙라벨 중2-2 교재로 진행합니다. 교재비는 다음 달 청구서에 포함됩니다.", "CLASS", "false"},
      {"학부모 상담 주간 안내", "10월 넷째 주는 학부모 상담 주간입니다. 원하시는 시간을 회신해 주세요.", "ALL", "false"}
    };
    for (int i = 0; i < notices.length; i++) {
      String[] n = notices[i];
      UUID id =
          db.jdbc()
              .sql(
                  """
                  insert into notice (tenant_id, title, content, target_type, is_pinned, published_at, author_id, view_count)
                  values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                  """)
              .params(
                  tenantId,
                  n[0],
                  n[1],
                  n[2],
                  Boolean.parseBoolean(n[3]),
                  today.minusDays(1 + i * 4).atTime(10, 0).atZone(KST).toOffsetDateTime(),
                  owner,
                  20 + i * 17)
              .query(UUID.class)
              .single();
      if ("CLASS".equals(n[2])) {
        db.jdbc()
            .sql(
                "insert into notice_target (tenant_id, notice_id, class_group_id) values (?, ?, ?)")
            .params(tenantId, id, classIds.get(1))
            .update();
      }
    }
  }
}
