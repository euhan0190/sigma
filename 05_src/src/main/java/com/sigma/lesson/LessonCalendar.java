package com.sigma.lesson;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 수업 회차 생성. 반의 주간 시간표(class_schedule)로 정규 회차(lesson)를 만들고, 학생 개인 수업시간(student_schedule)으로 개인 수업
 * 회차(class_group_id 없음, 같은 시각·같은 종류(본수업/클리닉)의 학생을 한 회차로 묶음)를 만든다.
 *
 * <p>조회한 기간 중 '반 시작일 ~ 오늘+8주' 안에서 빠진 회차만 만든다(같은 반·같은 시작 시각은 유일 인덱스로 한 번만). 시각은 한국 시간 기준이다. 학원 트랜잭션
 * 안에서 부른다. 등하원(attendance 모듈)도 수업 출결을 자동 기록하기 전에 오늘 회차를 만든다.
 */
@Component
public class LessonCalendar {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");
  static final int HORIZON_DAYS = 56;

  private final JdbcClient jdbc;

  LessonCalendar(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  static LocalDate today() {
    return LocalDate.now(KST);
  }

  static OffsetDateTime startOf(LocalDate day) {
    return day.atStartOfDay(KST).toOffsetDateTime();
  }

  /** from~to(포함) 기간의 정규 회차를 만든다. 만든 회차 수를 돌려준다 */
  public int ensure(LocalDate from, LocalDate to) {
    LocalDate limit = today().plusDays(HORIZON_DAYS);
    LocalDate end = to.isAfter(limit) ? limit : to;
    if (end.isBefore(from)) {
      return 0;
    }
    return jdbc.sql(
                """
            insert into lesson (tenant_id, class_group_id, starts_at, ends_at, classroom_id, teacher_member_id, type)
            select cg.tenant_id, cg.id,
                   (x.d + s.start_time) at time zone 'Asia/Seoul',
                   (x.d + s.end_time) at time zone 'Asia/Seoul',
                   s.classroom_id, cg.teacher_member_id, 'REGULAR'
              from class_group cg
              join class_schedule s on s.class_group_id = cg.id
             cross join lateral generate_series(greatest(?::date, cg.start_date), least(?::date, coalesce(cg.end_date, ?::date)),
                                                interval '1 day') g(dd)
             cross join lateral (select g.dd::date as d) x
             where cg.status = 'ACTIVE'
               and extract(isodow from x.d) = s.day_of_week
               and s.valid_from <= x.d and (s.valid_to is null or s.valid_to >= x.d)
            on conflict (class_group_id, starts_at) where type = 'REGULAR' do nothing
            """)
            .params(from, end, end)
            .update()
        + jdbc.sql(
                """
                insert into lesson (tenant_id, class_group_id, starts_at, ends_at, type, personal_kind)
                select distinct ss.tenant_id, null::uuid,
                       (x.d + ss.start_time) at time zone 'Asia/Seoul',
                       (x.d + ss.end_time) at time zone 'Asia/Seoul',
                       'REGULAR', ss.kind
                  from student_schedule ss
                  join student st on st.id = ss.student_id and st.status = 'ENROLLED'
                 cross join lateral generate_series(greatest(?::date, ss.valid_from), least(?::date, coalesce(ss.valid_to, ?::date)),
                                                    interval '1 day') g(dd)
                 cross join lateral (select g.dd::date as d) x
                 where extract(isodow from x.d) = ss.day_of_week
                on conflict (tenant_id, starts_at, ends_at, personal_kind) where type = 'REGULAR' and class_group_id is null do nothing
                """)
            .params(from, end, end)
            .update();
  }
}
