package com.sigma.lesson;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 수업 회차 조회 (시간표·출결 체크·대시보드). 조회 전에 그 기간의 정규 회차를 만든다({@link LessonCalendar}). 학원 트랜잭션 안에서 부른다. */
@Component
public class LessonQueries {

  private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

  /**
   * @param state DONE(끝남) / ONGOING(진행 중) / UPCOMING(예정) / CANCELED(휴강)
   * @param conflict 같은 시간에 강사나 강의실이 겹치는 다른 회차가 있음
   * @param classGroupId null 이면 개인 회차 (className '본수업' 또는 '클리닉')
   * @param kind CLASS 반 회차 / LESSON 개인 본수업 / CLINIC 개인 클리닉
   */
  public record LessonView(
      UUID id,
      UUID classGroupId,
      String className,
      String subject,
      String teacher,
      String room,
      LocalDate date,
      String startTime,
      String endTime,
      int enrolled,
      int checked,
      String state,
      boolean conflict,
      String kind) {}

  private final JdbcClient jdbc;
  private final LessonCalendar calendar;

  LessonQueries(DataSource dataSource, LessonCalendar calendar) {
    this.jdbc = JdbcClient.create(dataSource);
    this.calendar = calendar;
  }

  /** start~end(포함) 기간의 회차, 시작 시각 순 */
  public List<LessonView> between(LocalDate start, LocalDate end) {
    calendar.ensure(start, end);
    Instant now = Instant.now();
    return jdbc.sql(
            """
            select l.id, l.class_group_id, coalesce(cg.name, case l.personal_kind when 'CLINIC' then '클리닉' else '본수업' end) as class_name, coalesce(s.name, case l.personal_kind when 'CLINIC' then '클리닉' else '개인' end) as subject,
                   case when l.class_group_id is not null then 'CLASS' else coalesce(l.personal_kind, 'LESSON') end as kind,
                   tm.display_name as teacher, cr.name as room,
                   l.starts_at, l.ends_at, l.status,
                   (select count(*) from lesson_roster lr join student st on st.id = lr.student_id
                     where lr.lesson_id = l.id and st.status = 'ENROLLED') as enrolled,
                   (select count(*) from attendance a where a.lesson_id = l.id) as checked,
                   exists (select 1 from lesson o
                            where o.id <> l.id and o.status <> 'CANCELED' and l.status <> 'CANCELED'
                              and o.starts_at < l.ends_at and l.starts_at < o.ends_at
                              and (o.classroom_id = l.classroom_id or o.teacher_member_id = l.teacher_member_id)) as conflict
              from lesson l
              left join class_group cg on cg.id = l.class_group_id
              left join course c on c.id = cg.course_id
              left join subject s on s.id = c.subject_id
              left join tenant_member tm on tm.id = l.teacher_member_id
              left join classroom cr on cr.id = l.classroom_id
             where l.starts_at >= ? and l.starts_at < ?
               -- 개인 수업 회차는 대상 학생이나 출결이 있을 때만 (시간표를 바꿔 아무도 없는 회차는 숨긴다)
               and (l.class_group_id is not null
                    or exists (select 1 from lesson_roster lr join student st on st.id = lr.student_id
                                where lr.lesson_id = l.id and st.status = 'ENROLLED')
                    or exists (select 1 from attendance a where a.lesson_id = l.id))
             order by l.starts_at, cg.name nulls first
            """)
        .params(LessonCalendar.startOf(start), LessonCalendar.startOf(end.plusDays(1)))
        .query(
            (rs, i) -> {
              Instant startsAt = rs.getTimestamp("starts_at").toInstant();
              Instant endsAt = rs.getTimestamp("ends_at").toInstant();
              ZonedDateTime s = startsAt.atZone(LessonCalendar.KST);
              String state =
                  "CANCELED".equals(rs.getString("status"))
                      ? "CANCELED"
                      : !endsAt.isAfter(now)
                          ? "DONE"
                          : !startsAt.isAfter(now) ? "ONGOING" : "UPCOMING";
              return new LessonView(
                  rs.getObject("id", UUID.class),
                  rs.getObject("class_group_id", UUID.class),
                  rs.getString("class_name"),
                  rs.getString("subject"),
                  rs.getString("teacher") == null ? "-" : rs.getString("teacher"),
                  rs.getString("room") == null ? "-" : rs.getString("room"),
                  s.toLocalDate(),
                  HM.format(s),
                  HM.format(endsAt.atZone(LessonCalendar.KST)),
                  rs.getInt("enrolled"),
                  rs.getInt("checked"),
                  state,
                  rs.getBoolean("conflict"),
                  rs.getString("kind"));
            })
        .list();
  }
}
