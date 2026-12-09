package com.sigma.learning;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 포인트 이벤트 계산 (학습 관리 > 이벤트관리).
 *
 * <ul>
 *   <li>출결 포인트: 이벤트 기간에 시작한 수업(취소 제외)의 출결 상태별 기준 점수 합. 기준은 본수업(반 수업 포함)과 클리닉이 따로다 (point_rule.lesson_kind). '등원' 기준이 있으면 키패드·수동으로 등원한 날마다 1회 점수를 준다 (반
 *       배정·수업이 없어도 이벤트 대상이면 쌓인다). 그날 기준이 있는 수업 출결이 있으면 수업 출결로 계산하고 등원 점수는 주지 않는다
 *   <li>과제 포인트: 기간 안에 제출(제출·완료)한 과제, 제출(제출·채점)한 AI 학습지 1건마다 기준 점수
 *   <li>특별 포인트: 선생님이 직접 부여한 점수 합
 * </ul>
 *
 * <p>시간(분) 기준(STAY_MINUTES): 그날 첫 등원 ~ 마지막 하원의 분 × 1분당 포인트, 최대 포인트를 넘지 않는다. 등원·하원 중 하나만 있으면
 * 최소 포인트. 하루 1번.
 *
 * <p>수업 출결 포인트는 학생마다 하루에 본수업 1번, 클리닉 1번만 쌓인다 (같은 날 같은 종류 수업이 여럿이면 점수가 가장 높은 출결 하나).
 *
 * <p>기록에서 바로 계산하므로 출결·과제를 고치면 포인트도 바로 바뀐다. 학원 트랜잭션(RLS) 안에서 부른다.
 */
@Component
public class PointEvents {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 학생 한 명의 포인트 항목 (기준 하나 또는 특별 포인트 묶음) */
  public record Line(UUID studentId, String kind, String label, int sort, int count, int points) {}

  /** 하루 적립 (학생·날짜·종류별) */
  public record DayLine(UUID studentId, LocalDate day, String kind, int count, int points) {}

  public record Reward(int minPoints, Integer maxPoints, String gift) {}

  /**
   * 하원 시 출결 등록 앱에 보여 줄 이벤트 포인트.
   *
   * @param basisPoints 기준 포인트: 다음 선물 구간의 시작 점수 (모든 구간을 넘었으면 받은 구간의 시작 점수)
   * @param gift 지금 점수로 받을 선물 (없으면 null)
   * @param nextGift 다음 구간 선물 (없으면 null)
   * @param attendancePoints 이벤트 기간 누적 출결 포인트 ("출석점수 50 point 적립되었습니다.")
   * @param todayAttendancePoints 오늘 수업 출결로 받은 포인트
   */
  public record CheckoutPoint(
      UUID eventId,
      String eventName,
      LocalDate endDate,
      int points,
      Integer basisPoints,
      String gift,
      String nextGift,
      int attendancePoints,
      int assignmentPoints,
      int specialPoints,
      int todayAttendancePoints) {}

  private final JdbcClient jdbc;

  PointEvents(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  /** 이벤트 대상 학생: 전체면 재원생, 지정이면 지정 학생. 특별 포인트를 받은 학생도 포함한다 */
  List<UUID> targets(UUID eventId) {
    return jdbc.sql(
            """
            select s.id from student s join point_event e on e.id = :id
             where (e.target = 'ALL' and s.status = 'ENROLLED')
                or (e.target = 'SELECTED' and exists (select 1 from point_event_student ps where ps.event_id = e.id and ps.student_id = s.id))
                or exists (select 1 from point_grant g where g.event_id = e.id and g.student_id = s.id)
            """)
        .param("id", eventId)
        .query(UUID.class)
        .list();
  }

  /** 이벤트 기간의 학생별 포인트 항목 */
  List<Line> lines(UUID eventId, LocalDate start, LocalDate end, Collection<UUID> studentIds) {
    if (studentIds.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            select * from (
              select x.student_id, x.kind, x.label, x.sort_order, count(*) as cnt, sum(x.points) as pts
                from (select distinct on (a.student_id, (l.starts_at at time zone 'Asia/Seoul')::date, r.lesson_kind)
                             a.student_id, (l.starts_at at time zone 'Asia/Seoul')::date as day, r.kind, r.label, r.sort_order, r.points
                        from attendance a join lesson l on l.id = a.lesson_id
                        join point_rule r on r.event_id = :id and r.kind = 'ATTENDANCE' and r.code = a.status
                         and r.lesson_kind = coalesce(l.personal_kind, 'LESSON')
                       where l.status <> 'CANCELED' and l.starts_at >= :from and l.starts_at < :to
                       order by a.student_id, (l.starts_at at time zone 'Asia/Seoul')::date, r.lesson_kind, r.points desc, r.sort_order) x
               group by 1, 2, 3, 4
              union all
              select d.student_id, r.kind, r.label, r.sort_order, count(*), sum(r.points)
                from (select distinct c.student_id, (c.checked_at at time zone 'Asia/Seoul')::date as day
                        from checkin_log c where c.direction = 'IN' and c.checked_at >= :from and c.checked_at < :to) d
                join point_rule r on r.event_id = :id and r.kind = 'ATTENDANCE' and r.code = 'CHECKIN'
               where not exists (
                       select 1 from attendance a join lesson l on l.id = a.lesson_id
                         join point_rule lr on lr.event_id = :id and lr.kind = 'ATTENDANCE' and lr.code = a.status
                          and lr.lesson_kind = coalesce(l.personal_kind, 'LESSON')
                        where a.student_id = d.student_id and l.status <> 'CANCELED'
                          and l.starts_at >= (d.day::timestamp at time zone 'Asia/Seoul')
                          and l.starts_at < ((d.day + 1)::timestamp at time zone 'Asia/Seoul'))
               group by 1, 2, 3, 4
              union all
              select d.student_id, r.kind, r.label, r.sort_order, count(*), sum(case when d.first_in is not null and d.last_out is not null and d.last_out > d.first_in
                            then least(r.max_points, (floor(extract(epoch from d.last_out - d.first_in) / 60))::int * r.points)
                            else r.min_points end)
                from (select c.student_id, (c.checked_at at time zone 'Asia/Seoul')::date as day,
                             min(c.checked_at) filter (where c.direction = 'IN') as first_in,
                             max(c.checked_at) filter (where c.direction = 'OUT') as last_out
                        from checkin_log c where c.checked_at >= :from and c.checked_at < :to
                       group by 1, 2) d
                join point_rule r on r.event_id = :id and r.kind = 'ATTENDANCE' and r.code = 'STAY_MINUTES'
               group by 1, 2, 3, 4
              union all
              select sub.student_id, r.kind, r.label, r.sort_order, count(*), sum(r.points)
                from assignment_submission sub
                join point_rule r on r.event_id = :id and r.kind = 'ASSIGNMENT' and r.code = 'ASSIGNMENT_SUBMITTED'
               where sub.status in ('SUBMITTED', 'COMPLETED')
                 and coalesce(sub.submitted_at, sub.updated_at) >= :from and coalesce(sub.submitted_at, sub.updated_at) < :to
               group by 1, 2, 3, 4
              union all
              select wa.student_id, r.kind, r.label, r.sort_order, count(*), sum(r.points)
                from worksheet_assignment wa
                join point_rule r on r.event_id = :id and r.kind = 'ASSIGNMENT' and r.code = 'WORKSHEET_SUBMITTED'
               where wa.status in ('SUBMITTED', 'GRADED') and wa.submitted_at >= :from and wa.submitted_at < :to
               group by 1, 2, 3, 4
              union all
              select g.student_id, 'SPECIAL', coalesce(r.label, '특별 포인트'), coalesce(r.sort_order, 100000), count(*), sum(g.points)
                from point_grant g left join point_rule r on r.id = g.rule_id
               where g.event_id = :id
               group by 1, 2, 3, 4
            ) x where x.student_id in (:students)
            """)
        .param("id", eventId)
        .param("from", startOf(start))
        .param("to", startOf(end.plusDays(1)))
        .param("students", studentIds)
        .query(
            (rs, i) ->
                new Line(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getInt(4),
                    rs.getInt(5),
                    rs.getInt(6)))
        .list();
  }

  /** 일별 적립: 출결은 수업 날짜, 과제는 제출 날짜, 특별은 부여 날짜 (한국 시간) */
  List<DayLine> daily(UUID eventId, LocalDate start, LocalDate end, Collection<UUID> studentIds) {
    if (studentIds.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            select * from (
              select x.student_id, x.day, x.kind, count(*) as cnt, sum(x.points) as pts
                from (select distinct on (a.student_id, (l.starts_at at time zone 'Asia/Seoul')::date, r.lesson_kind)
                             a.student_id, (l.starts_at at time zone 'Asia/Seoul')::date as day, r.kind, r.label, r.sort_order, r.points
                        from attendance a join lesson l on l.id = a.lesson_id
                        join point_rule r on r.event_id = :id and r.kind = 'ATTENDANCE' and r.code = a.status
                         and r.lesson_kind = coalesce(l.personal_kind, 'LESSON')
                       where l.status <> 'CANCELED' and l.starts_at >= :from and l.starts_at < :to
                       order by a.student_id, (l.starts_at at time zone 'Asia/Seoul')::date, r.lesson_kind, r.points desc, r.sort_order) x
               group by 1, 2, 3
              union all
              select d.student_id, d.day, r.kind, count(*), sum(r.points)
                from (select distinct c.student_id, (c.checked_at at time zone 'Asia/Seoul')::date as day
                        from checkin_log c where c.direction = 'IN' and c.checked_at >= :from and c.checked_at < :to) d
                join point_rule r on r.event_id = :id and r.kind = 'ATTENDANCE' and r.code = 'CHECKIN'
               where not exists (
                       select 1 from attendance a join lesson l on l.id = a.lesson_id
                         join point_rule lr on lr.event_id = :id and lr.kind = 'ATTENDANCE' and lr.code = a.status
                          and lr.lesson_kind = coalesce(l.personal_kind, 'LESSON')
                        where a.student_id = d.student_id and l.status <> 'CANCELED'
                          and l.starts_at >= (d.day::timestamp at time zone 'Asia/Seoul')
                          and l.starts_at < ((d.day + 1)::timestamp at time zone 'Asia/Seoul'))
               group by 1, 2, 3
              union all
              select d.student_id, d.day, r.kind, count(*), sum(case when d.first_in is not null and d.last_out is not null and d.last_out > d.first_in
                            then least(r.max_points, (floor(extract(epoch from d.last_out - d.first_in) / 60))::int * r.points)
                            else r.min_points end)
                from (select c.student_id, (c.checked_at at time zone 'Asia/Seoul')::date as day,
                             min(c.checked_at) filter (where c.direction = 'IN') as first_in,
                             max(c.checked_at) filter (where c.direction = 'OUT') as last_out
                        from checkin_log c where c.checked_at >= :from and c.checked_at < :to
                       group by 1, 2) d
                join point_rule r on r.event_id = :id and r.kind = 'ATTENDANCE' and r.code = 'STAY_MINUTES'
               group by 1, 2, 3
              union all
              select sub.student_id, (coalesce(sub.submitted_at, sub.updated_at) at time zone 'Asia/Seoul')::date, r.kind, count(*), sum(r.points)
                from assignment_submission sub
                join point_rule r on r.event_id = :id and r.kind = 'ASSIGNMENT' and r.code = 'ASSIGNMENT_SUBMITTED'
               where sub.status in ('SUBMITTED', 'COMPLETED')
                 and coalesce(sub.submitted_at, sub.updated_at) >= :from and coalesce(sub.submitted_at, sub.updated_at) < :to
               group by 1, 2, 3
              union all
              select wa.student_id, (wa.submitted_at at time zone 'Asia/Seoul')::date, r.kind, count(*), sum(r.points)
                from worksheet_assignment wa
                join point_rule r on r.event_id = :id and r.kind = 'ASSIGNMENT' and r.code = 'WORKSHEET_SUBMITTED'
               where wa.status in ('SUBMITTED', 'GRADED') and wa.submitted_at >= :from and wa.submitted_at < :to
               group by 1, 2, 3
              union all
              select g.student_id, (g.granted_at at time zone 'Asia/Seoul')::date, 'SPECIAL', count(*), sum(g.points)
                from point_grant g where g.event_id = :id
               group by 1, 2, 3
            ) x where x.student_id in (:students)
            order by day
            """)
        .param("id", eventId)
        .param("from", startOf(start))
        .param("to", startOf(end.plusDays(1)))
        .param("students", studentIds)
        .query(
            (rs, i) ->
                new DayLine(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, LocalDate.class),
                    rs.getString(3),
                    rs.getInt(4),
                    rs.getInt(5)))
        .list();
  }

  List<Reward> rewards(UUID eventId) {
    return jdbc.sql(
            "select min_points, max_points, gift from point_reward where event_id = ? order by min_points, gift")
        .param(eventId)
        .query(
            (rs, i) ->
                new Reward(rs.getInt(1), (Integer) rs.getObject(2, Integer.class), rs.getString(3)))
        .list();
  }

  /** 점수에 맞는 선물 구간 (여러 구간에 걸치면 시작 점수가 가장 높은 구간) */
  static Reward rewardFor(List<Reward> rewards, int points) {
    return rewards.stream()
        .filter(r -> points >= r.minPoints() && (r.maxPoints() == null || points <= r.maxPoints()))
        .max(Comparator.comparingInt(Reward::minPoints))
        .orElse(null);
  }

  /** 아직 닿지 않은 가장 가까운 선물 구간 */
  static Reward nextReward(List<Reward> rewards, int points) {
    return rewards.stream()
        .filter(r -> r.minPoints() > points)
        .min(Comparator.comparingInt(Reward::minPoints))
        .orElse(null);
  }

  /** 학생별 합계 */
  static Map<UUID, Integer> totals(List<Line> lines) {
    Map<UUID, Integer> totals = new LinkedHashMap<>();
    lines.forEach(l -> totals.merge(l.studentId(), l.points(), Integer::sum));
    return totals;
  }

  /** 하원 시 표시: 오늘이 기간 안이고 '출결화면 표기'를 켠 이벤트 중 이 학생이 대상인 것 */
  public List<CheckoutPoint> checkout(UUID studentId) {
    LocalDate today = LocalDate.now(KST);
    var events =
        jdbc.sql(
                """
                select e.id, e.name, e.start_date, e.end_date from point_event e
                 where e.show_on_checkout and e.start_date <= :today and e.end_date >= :today
                   and (e.target = 'ALL'
                        or exists (select 1 from point_event_student ps where ps.event_id = e.id and ps.student_id = :sid)
                        or exists (select 1 from point_grant g where g.event_id = e.id and g.student_id = :sid))
                 order by e.end_date, e.name
                """)
            .param("today", today)
            .param("sid", studentId)
            .query()
            .listOfRows();
    List<CheckoutPoint> result = new ArrayList<>();
    for (Map<String, Object> e : events) {
      UUID id = (UUID) e.get("id");
      LocalDate start = ((java.sql.Date) e.get("start_date")).toLocalDate();
      LocalDate end = ((java.sql.Date) e.get("end_date")).toLocalDate();
      List<Line> lines = lines(id, start, end, List.of(studentId));
      int points = lines.stream().mapToInt(Line::points).sum();
      int today0 =
          lines(id, today, today, List.of(studentId)).stream()
              .filter(l -> "ATTENDANCE".equals(l.kind()))
              .mapToInt(Line::points)
              .sum();
      List<Reward> rewards = rewards(id);
      Reward got = rewardFor(rewards, points);
      Reward next = nextReward(rewards, points);
      result.add(
          new CheckoutPoint(
              id,
              (String) e.get("name"),
              end,
              points,
              next != null
                  ? Integer.valueOf(next.minPoints())
                  : got != null ? got.minPoints() : null,
              got == null ? null : got.gift(),
              next == null ? null : next.gift(),
              sumOf(lines, "ATTENDANCE"),
              sumOf(lines, "ASSIGNMENT"),
              sumOf(lines, "SPECIAL"),
              today0));
    }
    return result;
  }

  /** 출결 등록 앱 'Event' 화면의 순위 한 줄 (이름은 가운데를 가린다: 김*윤) */
  public record RankRow(int rank, String name, int points) {}

  /** 출결 등록 앱 'Event' 화면의 이벤트: 기간·대상 인원 (포인트별 선물은 보이지 않는다) */
  public record KioskEvent(UUID id, String name, LocalDate startDate, LocalDate endDate, int targetCount) {}

  /** 출결 등록 앱 'Event' 화면: 표시할 이벤트들과, 그 이벤트들의 포인트를 합친 전체 순위 */
  public record KioskBoard(List<KioskEvent> events, List<RankRow> ranking) {}

  /**
   * 오늘 진행 중이고 '출결화면에 이벤트 현황 표시'를 켠 이벤트. 순위는 그 이벤트들의 포인트를 학생별로 합친 전체 순위이며, 포인트가 있는 학생만,
   * 같은 점수는 같은 등수. maxRank 등까지 (공동 등수는 모두: 공동 10위가 3명이면 12명)
   */
  public KioskBoard kiosk(int maxRank) {
    LocalDate today = LocalDate.now(KST);
    var events =
        jdbc.sql(
                """
                select id, name, start_date, end_date from point_event
                 where show_on_kiosk and start_date <= ? and end_date >= ?
                 order by end_date, name
                """)
            .params(today, today)
            .query()
            .listOfRows();
    List<KioskEvent> out = new ArrayList<>();
    Map<UUID, Integer> sum = new LinkedHashMap<>();
    for (Map<String, Object> e : events) {
      UUID id = (UUID) e.get("id");
      LocalDate start = ((java.sql.Date) e.get("start_date")).toLocalDate();
      LocalDate end = ((java.sql.Date) e.get("end_date")).toLocalDate();
      List<UUID> targets = targets(id);
      totals(lines(id, start, end, targets)).forEach((sid, pts) -> sum.merge(sid, pts, Integer::sum));
      out.add(new KioskEvent(id, (String) e.get("name"), start, end, targets.size()));
    }
    List<Map.Entry<UUID, Integer>> sorted =
        sum.entrySet().stream()
            .filter(t -> t.getValue() > 0)
            .sorted(Map.Entry.<UUID, Integer>comparingByValue().reversed())
            .toList();
    // 같은 점수는 같은 등수 (1, 2, 2, 4 …), maxRank 등까지만
    List<Integer> ranks = new ArrayList<>();
    Integer prev = null;
    for (int i = 0; i < sorted.size(); i++) {
      int pts = sorted.get(i).getValue();
      ranks.add(prev != null && pts == prev ? ranks.get(i - 1) : i + 1);
      prev = pts;
    }
    int keep = 0;
    while (keep < sorted.size() && ranks.get(keep) <= maxRank) {
      keep++;
    }
    sorted = sorted.subList(0, keep);
    Map<UUID, String> names = new LinkedHashMap<>();
    if (!sorted.isEmpty()) {
      jdbc.sql("select id, name from student where id in (:ids)")
          .param("ids", sorted.stream().map(Map.Entry::getKey).toList())
          .query()
          .listOfRows()
          .forEach(r -> names.put((UUID) r.get("id"), (String) r.get("name")));
    }
    List<RankRow> ranking = new ArrayList<>();
    for (int i = 0; i < sorted.size(); i++) {
      ranking.add(
          new RankRow(
              ranks.get(i),
              mask(names.getOrDefault(sorted.get(i).getKey(), "")),
              sorted.get(i).getValue()));
    }
    return new KioskBoard(out, ranking);
  }

  /** 이름 가운데를 가린다: 김윤 → 김*, 김지윤 → 김*윤, 남궁민수 → 남**수 */
  static String mask(String name) {
    String n = name == null ? "" : name.strip();
    int[] cps = n.codePoints().toArray();
    if (cps.length <= 1) {
      return n;
    }
    String first = new String(cps, 0, 1);
    if (cps.length == 2) {
      return first + "*";
    }
    return first + "*".repeat(cps.length - 2) + new String(cps, cps.length - 1, 1);
  }

  private static int sumOf(List<Line> lines, String kind) {
    return lines.stream().filter(l -> kind.equals(l.kind())).mapToInt(Line::points).sum();
  }

  static OffsetDateTime startOf(LocalDate day) {
    return day.atStartOfDay(KST).toOffsetDateTime();
  }
}
