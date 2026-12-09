package com.sigma.auth;

import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.db.PlatformDb;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 로컬 데모 학원에 예시 학생·보호자를 넣는다 ({@code sigma.bootstrap.demo.enabled=true}일 때만).
 *
 * <p>데모 학원의 학생이 {@value #MIN_EXISTING}명 미만일 때 한 번 실행된다. 연락처는 실제로 쓰이지 않는 010-0000-xxxx 번호대를 써서 알림톡을
 * 보내도 실제 사람에게 가지 않게 한다.
 */
@Component
@Order(100) // 데모 학원을 만드는 AuthBootstrap 다음에 실행
class DemoStudentSeeder implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(DemoStudentSeeder.class);
  private static final int MIN_EXISTING = 10;
  private static final int COUNT = 48;

  private static final String[] SURNAMES = {
    "김", "이", "박", "최", "정", "강", "조", "윤", "장", "임", "한", "오", "서", "신", "권", "황"
  };
  private static final String[] BOY = {
    "민준", "서준", "도윤", "예준", "시우", "하준", "주원", "지호", "준우", "건우", "현우", "우진"
  };
  private static final String[] GIRL = {
    "서연", "서윤", "지우", "하은", "민서", "하윤", "윤서", "지유", "채원", "수아", "지민", "다은"
  };
  private static final String[] MOTHER = {"미영", "은정", "수진", "지현", "현주", "정은", "선희", "혜진"};
  private static final String[] FATHER = {"성호", "재훈", "동현", "상민", "정우", "영수"};
  private static final String[] GRADES = {"초4", "초5", "초6", "중1", "중2", "중3", "고1", "고2"};

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final PiiHasher hasher;
  private final boolean demoEnabled;

  DemoStudentSeeder(
      PlatformDb db,
      PiiCipher cipher,
      PiiHasher hasher,
      @Value("${sigma.bootstrap.demo.enabled:false}") boolean demoEnabled) {
    this.db = db;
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
    long existing =
        db.jdbc()
            .sql("select count(*) from student where tenant_id = ?")
            .param(tenantId)
            .query(Long.class)
            .single();
    if (existing >= MIN_EXISTING) {
      return;
    }
    db.transaction().executeWithoutResult(status -> seed(tenantId));
    log.info("[로컬] 데모 학원에 예시 학생 {}명을 넣었습니다.", COUNT);
  }

  private void seed(UUID tenantId) {
    UUID branchId =
        db.jdbc()
            .sql("select id from branch where tenant_id = ? and is_default")
            .param(tenantId)
            .query(UUID.class)
            .single();
    long nextNo =
        db.jdbc()
            .sql(
                "select coalesce(max(student_no::bigint), 1000) + 1 from student where tenant_id = ? and student_no ~ '^[0-9]+$'")
            .param(tenantId)
            .query(Long.class)
            .single();
    Random rnd = new Random(20261013L); // 매번 같은 데이터
    LocalDate today = LocalDate.now();
    UUID previousGuardian = null;
    String previousSurname = null;
    for (int i = 0; i < COUNT; i++) {
      boolean boy = rnd.nextBoolean();
      String grade = GRADES[rnd.nextInt(GRADES.length)];
      // 몇 명은 앞 학생의 형제·자매로 같은 보호자에 연결한다
      boolean sibling = previousGuardian != null && i % 9 == 0;
      String surname = sibling ? previousSurname : pick(rnd, SURNAMES);
      String name = surname + pick(rnd, boy ? BOY : GIRL);
      String status = i % 16 == 7 ? "WITHDRAWN" : i % 12 == 5 ? "PAUSED" : "ENROLLED";
      LocalDate enrolledOn = today.minusDays(rnd.nextInt(540));
      String studentPhone = grade.startsWith("초") ? null : String.format("010-0001-%04d", 1000 + i);
      UUID studentId =
          db.jdbc()
              .sql(
                  """
                  insert into student (tenant_id, branch_id, student_no, name, gender, school_name, grade, phone_enc, phone_hash,
                                       phone_last4, status, enrolled_on, withdrawn_on, withdraw_reason, memo)
                  values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '데모 데이터') returning id
                  """)
              .params(
                  tenantId,
                  branchId,
                  String.valueOf(nextNo + i),
                  name,
                  boy ? "M" : "F",
                  school(grade, rnd),
                  grade,
                  cipher.encrypt(studentPhone),
                  hasher.hashPhone(studentPhone),
                  Masking.phoneLast4(studentPhone),
                  status,
                  enrolledOn,
                  "WITHDRAWN".equals(status) ? today.minusDays(rnd.nextInt(60)) : null,
                  "WITHDRAWN".equals(status) ? "이사" : null)
              .query(UUID.class)
              .single();
      UUID guardianId;
      String relation;
      if (sibling) {
        guardianId = previousGuardian;
        relation = "MOTHER";
      } else {
        boolean father = rnd.nextInt(5) == 0;
        relation = father ? "FATHER" : "MOTHER";
        String gName =
            (father ? surname : pick(rnd, SURNAMES)) + pick(rnd, father ? FATHER : MOTHER);
        String gPhone = String.format("010-0000-%04d", 1000 + i);
        guardianId =
            db.jdbc()
                .sql(
                    "insert into guardian (tenant_id, name, phone_enc, phone_hash, phone_last4) values (?, ?, ?, ?, ?) returning id")
                .params(
                    tenantId,
                    gName,
                    cipher.encrypt(gPhone),
                    hasher.hashPhone(gPhone),
                    Masking.phoneLast4(gPhone))
                .query(UUID.class)
                .single();
      }
      db.jdbc()
          .sql(
              "insert into student_guardian (tenant_id, student_id, guardian_id, relation, is_primary) values (?, ?, ?, ?, true)")
          .params(tenantId, studentId, guardianId, relation)
          .update();
      previousGuardian = guardianId;
      previousSurname = surname;
    }
  }

  private static String school(String grade, Random rnd) {
    List<String> pool =
        switch (grade.charAt(0)) {
          case '초' -> List.of("대치초", "대곡초", "도곡초", "언북초");
          case '중' -> List.of("대명중", "대청중", "역삼중", "도곡중");
          default -> List.of("개포고", "현대고", "영동고", "중대부고");
        };
    return pool.get(rnd.nextInt(pool.size()));
  }

  private static String pick(Random rnd, String[] values) {
    return values[rnd.nextInt(values.length)];
  }
}
