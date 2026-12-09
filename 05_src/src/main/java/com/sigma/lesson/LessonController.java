package com.sigma.lesson;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 수업 회차·출결 (FR-AC-033, 040, 043).
 *
 * <ul>
 *   <li>회차 조회 시 그 기간의 정규 회차가 없으면 주간 시간표로 만든다({@link LessonCalendar})
 *   <li>강사·강의실이 같은 시간에 겹치면 conflict로 표시한다(경고만, 저장은 막지 않음)
 *   <li>출석률 = (출석 + 지각 + 조퇴) / 체크한 출결
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class LessonController {

  /** 개인 회차(반 없음)를 묶어 부르는 이름 */
  static final String PERSONAL = "본수업";

  static final String CLINIC = "클리닉";

  private static final List<String> STATUSES =
      List.of("PRESENT", "LATE", "ABSENT", "EXCUSED", "EARLY_LEAVE");

  record SheetRow(
      UUID studentId, String name, String grade, String status, String memo, double rate) {}

  record Record(
      @NotNull UUID studentId,
      @NotNull @Pattern(regexp = "PRESENT|LATE|ABSENT|EARLY_LEAVE|EXCUSED") String status,
      @Size(max = 200) String memo) {}

  record SaveSheet(@NotNull @Valid List<Record> records) {}

  record Breakdown(
      int PRESENT, int LATE, int ABSENT, int EXCUSED, int EARLY_LEAVE, int UNCHECKED) {}

  record ClassRates(String className, List<Double> rates) {}

  record LowStudent(
      UUID id, String name, String grade, String className, double rate, int absent) {}

  record Stats(
      List<String> weeks,
      List<ClassRates> byClass,
      List<LowStudent> lowStudents,
      Breakdown breakdown,
      double overallRate) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final LessonQueries queries;

  LessonController(DataSource dataSource, AccessGuard guard, LessonQueries queries) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.queries = queries;
  }

  /** date 하루 또는 from~to(포함) 기간의 회차 */
  @GetMapping("/lessons")
  @Transactional
  List<LessonQueries.LessonView> lessons(
      @RequestParam(required = false) LocalDate date,
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to) {
    guard.read(Permission.CLASS_READ);
    LocalDate start = date != null ? date : from;
    LocalDate end = date != null ? date : to;
    if (start == null || end == null || end.isBefore(start) || end.isAfter(start.plusDays(42))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "date 또는 from·to(최대 6주)를 지정하세요.");
    }
    return queries.between(start, end);
  }

  record BoardStudent(UUID studentId, String name, String grade, String status) {}

  record BoardLesson(LessonQueries.LessonView lesson, List<BoardStudent> students) {}

  record DayBoard(LocalDate date, List<BoardLesson> lessons) {}

  /**
   * 대시보드 '시간대별 수업·출석 현황': 하루의 회차와 회차별 학생·출결 상태 (status null = 미체크). 학생은 회차 대상(재원생) + 출결이
   * 기록된 학생
   */
  @GetMapping("/lessons/board")
  @Transactional
  DayBoard board(@RequestParam LocalDate date) {
    guard.read(Permission.CLASS_READ);
    List<LessonQueries.LessonView> lessons =
        queries.between(date, date).stream().filter(l -> !"CANCELED".equals(l.state())).toList();
    Map<UUID, List<BoardStudent>> byLesson = new LinkedHashMap<>();
    if (!lessons.isEmpty()) {
      UUID[] ids = lessons.stream().map(LessonQueries.LessonView::id).toArray(UUID[]::new);
      jdbc.sql(
              """
              select x.lesson_id, st.id, st.name, st.grade, a.status
                from (select lr.lesson_id, lr.student_id from lesson_roster lr
                        join student s on s.id = lr.student_id and s.status = 'ENROLLED'
                       where lr.lesson_id = any (?)
                      union
                      select a.lesson_id, a.student_id from attendance a where a.lesson_id = any (?)) x
                join student st on st.id = x.student_id
                left join attendance a on a.lesson_id = x.lesson_id and a.student_id = x.student_id
               order by st.name
              """)
          .params(ids, ids)
          .query()
          .listOfRows()
          .forEach(
              r ->
                  byLesson
                      .computeIfAbsent((UUID) r.get("lesson_id"), k -> new ArrayList<>())
                      .add(
                          new BoardStudent(
                              (UUID) r.get("id"),
                              (String) r.get("name"),
                              (String) r.get("grade"),
                              (String) r.get("status"))));
    }
    return new DayBoard(
        date,
        lessons.stream()
            .map(l -> new BoardLesson(l, byLesson.getOrDefault(l.id(), List.of())))
            .toList());
  }

  // =====================================================================
  // 회차 출결부
  // =====================================================================
  @GetMapping("/lessons/{id}/attendance")
  @Transactional(readOnly = true)
  List<SheetRow> sheet(@PathVariable UUID id) {
    guard.read(Permission.ATTENDANCE_READ);
    requireLesson(id);
    return jdbc.sql(
            """
            select st.id, st.name, st.grade, a.status, a.memo,
                   (select case when count(*) = 0 then 100
                                else 100.0 * count(*) filter (where x.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')) / count(*) end
                      from attendance x where x.student_id = st.id) as rate
              from student st
              left join attendance a on a.lesson_id = ? and a.student_id = st.id
             where (st.status = 'ENROLLED' and exists (select 1 from lesson_roster lr where lr.lesson_id = ? and lr.student_id = st.id))
                or a.id is not null
             order by st.name
            """)
        .params(id, id)
        .query(
            (rs, i) ->
                new SheetRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("grade") == null ? "" : rs.getString("grade"),
                    rs.getString("status"),
                    rs.getString("memo") == null ? "" : rs.getString("memo"),
                    Math.round(rs.getDouble("rate") * 10) / 10.0))
        .list();
  }

  @PutMapping("/lessons/{id}/attendance")
  @Transactional
  void saveSheet(@PathVariable UUID id, @Valid @RequestBody SaveSheet r) {
    CurrentUser user = guard.write(Permission.ATTENDANCE_WRITE);
    requireLesson(id);
    for (Record rec : r.records()) {
      jdbc.sql(
              """
              insert into attendance (tenant_id, lesson_id, student_id, status, memo, checked_by)
              values (?, ?, ?, ?, ?, ?)
              on conflict (lesson_id, student_id) do update
                 set status = excluded.status, memo = excluded.memo, checked_by = excluded.checked_by,
                     checked_at = now(), updated_at = now()
              """)
          .params(
              user.tenantId(),
              id,
              rec.studentId(),
              rec.status(),
              rec.memo() == null || rec.memo().isBlank() ? null : rec.memo().strip(),
              user.memberId())
          .update();
    }
  }

  // =====================================================================
  // 출결 현황 (최근 8주·30일)
  // =====================================================================
  @GetMapping("/attendance/stats")
  @Transactional(readOnly = true)
  Stats stats() {
    guard.read(Permission.ATTENDANCE_READ);
    LocalDate today = LessonCalendar.today();
    LocalDate firstWeek =
        today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(7);
    List<String> weeks = new ArrayList<>();
    for (int w = 0; w < 8; w++) {
      LocalDate d = firstWeek.plusWeeks(w);
      weeks.add(d.getMonthValue() + "/" + d.getDayOfMonth());
    }
    // 반 × 주: 지난 회차 중 체크한 출결 기준 출석률
    Map<String, Double[]> byClass = new LinkedHashMap<>();
    for (String name :
        jdbc.sql("select name from class_group where status = 'ACTIVE' order by name")
            .query(String.class)
            .list()) {
      byClass.put(name, new Double[8]);
    }
    jdbc.sql(
            """
            select coalesce(cg.name, case l.personal_kind when 'CLINIC' then ? else ? end) as name, floor(((l.starts_at at time zone 'Asia/Seoul')::date - ?::date) / 7) as wk,
                   count(*) as total, count(*) filter (where a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')) as attended
              from attendance a join lesson l on l.id = a.lesson_id left join class_group cg on cg.id = l.class_group_id
             where (cg.status = 'ACTIVE' or l.class_group_id is null) and l.starts_at >= ? and l.starts_at < ?
             group by 1, 2
            """)
        .params(
            CLINIC,
            PERSONAL,
            firstWeek,
            LessonCalendar.startOf(firstWeek),
            LessonCalendar.startOf(today.plusDays(1)))
        .query()
        .listOfRows()
        .forEach(
            row -> {
              String name = (String) row.get("name");
              Double[] rates =
                  PERSONAL.equals(name) || CLINIC.equals(name)
                      ? byClass.computeIfAbsent(name, k -> new Double[8])
                      : byClass.get(name);
              int wk = ((Number) row.get("wk")).intValue();
              if (rates != null && wk >= 0 && wk < 8) {
                long total = ((Number) row.get("total")).longValue();
                long attended = ((Number) row.get("attended")).longValue();
                rates[wk] = total == 0 ? null : Math.round(1000.0 * attended / total) / 10.0;
              }
            });
    List<ClassRates> classRates =
        byClass.entrySet().stream()
            .map(e -> new ClassRates(e.getKey(), Arrays.asList(e.getValue())))
            .toList();

    // 최근 30일 구성
    var from30 = LessonCalendar.startOf(today.minusDays(30));
    var until = LessonCalendar.startOf(today.plusDays(1));
    Map<String, Integer> counts = new LinkedHashMap<>();
    STATUSES.forEach(s -> counts.put(s, 0));
    jdbc.sql(
            """
            select a.status, count(*) as n from attendance a join lesson l on l.id = a.lesson_id
             where l.starts_at >= ? and l.starts_at < ? group by a.status
            """)
        .params(from30, until)
        .query()
        .listOfRows()
        .forEach(row -> counts.put((String) row.get("status"), ((Number) row.get("n")).intValue()));
    int unchecked =
        jdbc.sql(
                """
                select coalesce(sum(greatest(0,
                         (select count(*) from lesson_roster lr join student st on st.id = lr.student_id
                           where lr.lesson_id = l.id and st.status = 'ENROLLED')
                         - (select count(*) from attendance a where a.lesson_id = l.id))), 0)
                  from lesson l where l.status <> 'CANCELED' and l.starts_at >= ? and l.ends_at <= now()
                """)
            .param(from30)
            .query(Integer.class)
            .single();
    Breakdown breakdown =
        new Breakdown(
            counts.get("PRESENT"),
            counts.get("LATE"),
            counts.get("ABSENT"),
            counts.get("EXCUSED"),
            counts.get("EARLY_LEAVE"),
            unchecked);
    int checked = counts.values().stream().mapToInt(Integer::intValue).sum();
    double overall =
        checked == 0
            ? 0
            : Math.round(
                    1000.0
                        * (breakdown.PRESENT() + breakdown.LATE() + breakdown.EARLY_LEAVE())
                        / checked)
                / 10.0;

    // 결석이 있는 학생 (30일 출석률 낮은 순 8명)
    List<LowStudent> low =
        jdbc.sql(
                """
                select st.id, st.name, st.grade,
                       (select cg.name from enrollment e join class_group cg on cg.id = e.class_group_id
                         where e.student_id = st.id and e.end_date is null order by cg.name limit 1) as class_name,
                       count(*) as total,
                       count(*) filter (where a.status = 'ABSENT') as absent,
                       count(*) filter (where a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')) as attended
                  from attendance a join lesson l on l.id = a.lesson_id join student st on st.id = a.student_id
                 where st.status = 'ENROLLED' and l.starts_at >= ? and l.starts_at < ?
                 group by st.id, st.name, st.grade
                having count(*) filter (where a.status = 'ABSENT') > 0
                 order by 1.0 * count(*) filter (where a.status in ('PRESENT', 'LATE', 'EARLY_LEAVE')) / count(*), st.name
                 limit 8
                """)
            .params(from30, until)
            .query(
                (rs, i) ->
                    new LowStudent(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("grade") == null ? "" : rs.getString("grade"),
                        rs.getString("class_name") == null ? "-" : rs.getString("class_name"),
                        Math.round(1000.0 * rs.getInt("attended") / rs.getInt("total")) / 10.0,
                        rs.getInt("absent")))
            .list();
    return new Stats(weeks, classRates, low, breakdown, overall);
  }

  private void requireLesson(UUID id) {
    if (!jdbc.sql("select exists (select 1 from lesson where id = ?)")
        .param(id)
        .query(Boolean.class)
        .single()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "수업 회차를 찾을 수 없습니다.");
    }
  }
}
