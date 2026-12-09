package com.sigma.learning;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * 학습 관리 > 이벤트관리: 포인트 이벤트 (예: 크리스마스 선물).
 *
 * <ul>
 *   <li>이벤트: 이름, 기간(from~to), 대상자(재원생 전체 또는 반별로 조회해 고른 학생), 출결화면 표기(하원 시 현재 포인트 표시, 기본 N)
 *   <li>포인트 기준: 출결(상태별), 과제(과제·AI 학습지 제출 1건당), 특별(선생님이 임의로 부여하는 항목). 추가·수정할 수 있다
 *   <li>선물: 포인트 구간(이상~이하)별 선물
 *   <li>리포트: 학생별 출결·과제·특별 포인트와 합계, 받을 선물
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy/point-events")
class PointEventController {

  private static final String FEATURE = "LEARNING";
  private static final Set<String> ATTENDANCE_CODES =
      Set.of("CHECKIN", "STAY_MINUTES", "PRESENT", "LATE", "EARLY_LEAVE", "ABSENT", "EXCUSED");
  private static final Set<String> ASSIGNMENT_CODES =
      Set.of("ASSIGNMENT_SUBMITTED", "WORKSHEET_SUBMITTED");

  record EventRow(
      UUID id,
      String name,
      LocalDate startDate,
      LocalDate endDate,
      String target,
      boolean showOnCheckout,
      boolean showOnKiosk,
      int targetCount,
      int rewardCount) {}

  /**
   * lessonKind: 수업 출결 기준(등원·시간 제외)이 붙는 수업 — LESSON 본수업(반 수업 포함) / CLINIC 클리닉. 그 밖의 기준은 null.
   * 시간(분) 기준(STAY_MINUTES)은 points = 1분당 포인트, minPoints = 등원·하원 중 하나만 있는 날, maxPoints = 하루 최대
   */
  record Rule(
      UUID id,
      String kind,
      String code,
      String lessonKind,
      String label,
      int points,
      Integer minPoints,
      Integer maxPoints) {
    Rule(UUID id, String kind, String code, String lessonKind, String label, int points) {
      this(id, kind, code, lessonKind, label, points, null, null);
    }
  }

  record RewardRow(UUID id, int minPoints, Integer maxPoints, String gift) {}

  record Detail(
      UUID id,
      String name,
      LocalDate startDate,
      LocalDate endDate,
      String target,
      boolean showOnCheckout,
      boolean showOnKiosk,
      String memo,
      List<UUID> studentIds,
      List<Rule> rules,
      List<RewardRow> rewards) {}

  record RuleIn(
      UUID id,
      @NotNull @Pattern(regexp = "ATTENDANCE|ASSIGNMENT|SPECIAL", message = "포인트 종류를 선택하세요")
          String kind,
      String code,
      @Pattern(regexp = "LESSON|CLINIC", message = "본수업·클리닉 중 하나를 고르세요") String lessonKind,
      @NotBlank(message = "기준 이름을 입력하세요") @Size(max = 50) String label,
      @Min(-10000) @Max(10000) int points,
      @Min(value = 0, message = "최소 포인트는 0 이상입니다") @Max(100000) Integer minPoints,
      @Min(value = 0, message = "최대 포인트는 0 이상입니다") @Max(100000) Integer maxPoints) {}

  record RewardIn(
      @NotNull(message = "선물 구간의 시작 포인트를 입력하세요") @Min(-100000) @Max(1000000) Integer minPoints,
      @Min(-100000) @Max(1000000) Integer maxPoints,
      @NotBlank(message = "선물 이름을 입력하세요") @Size(max = 100) String gift) {}

  record Save(
      @NotBlank(message = "이벤트명을 입력하세요") @Size(max = 100) String name,
      @NotNull(message = "시작일을 입력하세요") LocalDate startDate,
      @NotNull(message = "종료일을 입력하세요") LocalDate endDate,
      @NotNull @Pattern(regexp = "ALL|SELECTED", message = "대상자를 선택하세요") String target,
      /** 출결화면 표기: 하원할 때 학생 본인 포인트 (비우면 N) */
      Boolean showOnCheckout,
      /** 출결화면에 이벤트 현황 표시: 출결 등록 앱 'Event' 화면 (비우면 N) */
      Boolean showOnKiosk,
      @Size(max = 500) String memo,
      @Size(max = 3000) List<@NotNull UUID> studentIds,
      @Size(max = 50) List<@Valid RuleIn> rules,
      @Size(max = 50) List<@Valid RewardIn> rewards) {
    Save withRules(List<RuleIn> newRules) {
      return new Save(
          name,
          startDate,
          endDate,
          target,
          showOnCheckout,
          showOnKiosk,
          memo,
          studentIds,
          newRules,
          rewards);
    }
  }

  record ReportRow(
      UUID studentId,
      String studentNo,
      String name,
      String grade,
      String classNames,
      int attendancePoints,
      int assignmentPoints,
      int specialPoints,
      int total,
      String gift,
      String nextGift,
      Integer nextPoints) {}

  record Report(
      UUID id,
      String name,
      LocalDate startDate,
      LocalDate endDate,
      List<RewardRow> rewards,
      List<ReportRow> students) {}

  record Grant(
      UUID id, int points, String reason, String ruleLabel, String grantedBy, Instant grantedAt) {}

  record StudentDetail(
      UUID studentId,
      String name,
      int total,
      List<PointEvents.Line> lines,
      List<Grant> grants,
      List<DayRow> daily) {}

  /** 일별 적립현황: 하루 합계 (학생 한 명이면 그 학생의 하루) */
  record DayRow(
      LocalDate day,
      int attendancePoints,
      int assignmentPoints,
      int specialPoints,
      int total,
      int students) {}

  record DayStudentRow(
      UUID studentId,
      String studentNo,
      String name,
      int attendancePoints,
      int assignmentPoints,
      int specialPoints,
      int total) {}

  record Daily(List<DayRow> days, Map<LocalDate, List<DayStudentRow>> students) {}

  record GrantIn(
      @NotEmpty(message = "포인트를 줄 학생을 고르세요") @Size(max = 3000) List<@NotNull UUID> studentIds,
      UUID ruleId,
      @NotNull(message = "포인트를 입력하세요") @Min(-10000) @Max(10000) Integer points,
      @Size(max = 100) String reason) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PointEvents points;

  PointEventController(DataSource dataSource, AccessGuard guard, PointEvents points) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.points = points;
  }

  // =====================================================================
  // 이벤트
  // =====================================================================
  @GetMapping
  @Transactional(readOnly = true)
  List<EventRow> list() {
    guard.read(Permission.LEARNING_READ);
    return jdbc.sql(
            """
            select e.id, e.name, e.start_date, e.end_date, e.target, e.show_on_checkout, e.show_on_kiosk,
                   case when e.target = 'ALL' then (select count(*) from student where status = 'ENROLLED')
                        else (select count(*) from point_event_student ps where ps.event_id = e.id) end as target_count,
                   (select count(*) from point_reward r where r.event_id = e.id) as reward_count
              from point_event e order by e.end_date desc, e.created_at desc
            """)
        .query(
            (rs, i) ->
                new EventRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getObject("start_date", LocalDate.class),
                    rs.getObject("end_date", LocalDate.class),
                    rs.getString("target"),
                    rs.getBoolean("show_on_checkout"),
                    rs.getBoolean("show_on_kiosk"),
                    rs.getInt("target_count"),
                    rs.getInt("reward_count")))
        .list();
  }

  /** 새 이벤트의 기본 포인트 기준 (화면에서 고친 뒤 저장한다) */
  @GetMapping("/default-rules")
  @Transactional(readOnly = true)
  List<Rule> defaultRules() {
    guard.read(Permission.LEARNING_READ);
    return List.of(
        new Rule(null, "ATTENDANCE", "CHECKIN", null, "등원", 10),
        new Rule(null, "ATTENDANCE", "PRESENT", "LESSON", "본수업 출석", 10),
        new Rule(null, "ATTENDANCE", "LATE", "LESSON", "본수업 지각", 5),
        new Rule(null, "ATTENDANCE", "EARLY_LEAVE", "LESSON", "본수업 조퇴", 5),
        new Rule(null, "ATTENDANCE", "ABSENT", "LESSON", "본수업 결석", 0),
        new Rule(null, "ATTENDANCE", "PRESENT", "CLINIC", "클리닉 출석", 10),
        new Rule(null, "ATTENDANCE", "LATE", "CLINIC", "클리닉 지각", 5),
        new Rule(null, "ATTENDANCE", "EARLY_LEAVE", "CLINIC", "클리닉 조퇴", 5),
        new Rule(null, "ATTENDANCE", "ABSENT", "CLINIC", "클리닉 결석", 0),
        new Rule(null, "ASSIGNMENT", "ASSIGNMENT_SUBMITTED", null, "과제 제출", 10),
        new Rule(null, "ASSIGNMENT", "WORKSHEET_SUBMITTED", null, "AI 학습지 제출", 10),
        new Rule(null, "SPECIAL", null, null, "수업 태도 우수", 5),
        new Rule(null, "SPECIAL", null, null, "칭찬", 3));
  }

  @GetMapping("/{id}")
  @Transactional(readOnly = true)
  Detail get(@PathVariable UUID id) {
    guard.read(Permission.LEARNING_READ);
    return detail(id);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID create(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    validate(r);
    UUID id =
        jdbc.sql(
                """
                insert into point_event (tenant_id, name, start_date, end_date, target, show_on_checkout, show_on_kiosk,
                                         memo, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                r.name().strip(),
                r.startDate(),
                r.endDate(),
                r.target(),
                Boolean.TRUE.equals(r.showOnCheckout()),
                Boolean.TRUE.equals(r.showOnKiosk()),
                blankToNull(r.memo()),
                user.memberId())
            .query(UUID.class)
            .single();
    List<RuleIn> rules =
        r.rules() != null
            ? r.rules()
            : defaultRules().stream()
                .map(d -> new RuleIn(
                        null,
                        d.kind(),
                        d.code(),
                        d.lessonKind(),
                        d.label(),
                        d.points(),
                        d.minPoints(),
                        d.maxPoints()))
                .toList();
    saveChildren(user, id, r.withRules(rules));
    return id;
  }

  @PutMapping("/{id}")
  @Transactional
  Detail update(@PathVariable UUID id, @Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    validate(r);
    int n =
        jdbc.sql(
                """
                update point_event set name = ?, start_date = ?, end_date = ?, target = ?, show_on_checkout = ?,
                       show_on_kiosk = ?, memo = ?, updated_at = now() where id = ?
                """)
            .params(
                r.name().strip(),
                r.startDate(),
                r.endDate(),
                r.target(),
                Boolean.TRUE.equals(r.showOnCheckout()),
                Boolean.TRUE.equals(r.showOnKiosk()),
                blankToNull(r.memo()),
                id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    saveChildren(user, id, r);
    return detail(id);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    if (jdbc.sql("delete from point_event where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }

  // =====================================================================
  // 리포트
  // =====================================================================
  @GetMapping("/{id}/report")
  @Transactional(readOnly = true)
  Report report(@PathVariable UUID id) {
    guard.read(Permission.LEARNING_READ);
    Detail ev = detail(id);
    List<UUID> targets = points.targets(id);
    List<PointEvents.Line> lines = points.lines(id, ev.startDate(), ev.endDate(), targets);
    List<PointEvents.Reward> rewards = points.rewards(id);
    Map<UUID, int[]> sums = new LinkedHashMap<>();
    for (PointEvents.Line l : lines) {
      int[] s = sums.computeIfAbsent(l.studentId(), k -> new int[3]);
      s["ATTENDANCE".equals(l.kind()) ? 0 : "ASSIGNMENT".equals(l.kind()) ? 1 : 2] += l.points();
    }
    List<ReportRow> rows = new ArrayList<>();
    if (!targets.isEmpty()) {
      jdbc.sql(
              """
              select s.id, s.student_no, s.name, s.grade,
                     (select string_agg(cg.name, ', ' order by cg.name) from enrollment e join class_group cg on cg.id = e.class_group_id
                       where e.student_id = s.id and (e.end_date is null or e.end_date >= current_date)) as class_names
                from student s where s.id in (:ids)
              """)
          .param("ids", targets)
          .query()
          .listOfRows()
          .forEach(
              s -> {
                int[] v = sums.getOrDefault((UUID) s.get("id"), new int[3]);
                int total = v[0] + v[1] + v[2];
                PointEvents.Reward got = PointEvents.rewardFor(rewards, total);
                PointEvents.Reward next = PointEvents.nextReward(rewards, total);
                rows.add(
                    new ReportRow(
                        (UUID) s.get("id"),
                        (String) s.get("student_no"),
                        (String) s.get("name"),
                        (String) s.get("grade"),
                        (String) s.get("class_names"),
                        v[0],
                        v[1],
                        v[2],
                        total,
                        got == null ? null : got.gift(),
                        next == null ? null : next.gift(),
                        next == null ? null : next.minPoints()));
              });
    }
    rows.sort(
        Comparator.comparingInt(ReportRow::total)
            .reversed()
            .thenComparing(ReportRow::name, Comparator.nullsLast(Comparator.naturalOrder())));
    return new Report(id, ev.name(), ev.startDate(), ev.endDate(), ev.rewards(), rows);
  }

  /** 학생 한 명의 포인트 내역 (기준별 건수·점수 + 특별 포인트 부여 내역) */
  @GetMapping("/{id}/students/{studentId}")
  @Transactional(readOnly = true)
  StudentDetail studentDetail(@PathVariable UUID id, @PathVariable UUID studentId) {
    guard.read(Permission.LEARNING_READ);
    Detail ev = detail(id);
    String name =
        jdbc.sql("select name from student where id = ?")
            .param(studentId)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    List<PointEvents.Line> lines =
        new ArrayList<>(points.lines(id, ev.startDate(), ev.endDate(), List.of(studentId)));
    lines.sort(
        Comparator.comparingInt((PointEvents.Line l) -> kindOrder(l.kind()))
            .thenComparingInt(PointEvents.Line::sort));
    return new StudentDetail(
        studentId,
        name,
        lines.stream().mapToInt(PointEvents.Line::points).sum(),
        lines,
        grants(id, studentId),
        dayRows(points.daily(id, ev.startDate(), ev.endDate(), List.of(studentId))));
  }

  /** 일별 적립현황: 날짜별 합계와 그날 적립한 학생별 내역 (최근 날짜부터) */
  @GetMapping("/{id}/daily")
  @Transactional(readOnly = true)
  Daily daily(@PathVariable UUID id) {
    guard.read(Permission.LEARNING_READ);
    Detail ev = detail(id);
    List<PointEvents.DayLine> lines =
        points.daily(id, ev.startDate(), ev.endDate(), points.targets(id));
    Map<UUID, String[]> names = new LinkedHashMap<>();
    Set<UUID> ids = new HashSet<>();
    lines.forEach(l -> ids.add(l.studentId()));
    if (!ids.isEmpty()) {
      jdbc.sql("select id, student_no, name from student where id in (:ids)")
          .param("ids", ids)
          .query(
              (rs, i) ->
                  names.put(
                      rs.getObject(1, UUID.class), new String[] {rs.getString(2), rs.getString(3)}))
          .list();
    }
    Map<LocalDate, Map<UUID, int[]>> byDay = new java.util.TreeMap<>(Comparator.reverseOrder());
    for (PointEvents.DayLine l : lines) {
      int[] v =
          byDay
              .computeIfAbsent(l.day(), k -> new LinkedHashMap<>())
              .computeIfAbsent(l.studentId(), k -> new int[3]);
      v[kindOrder(l.kind())] += l.points();
    }
    Map<LocalDate, List<DayStudentRow>> students = new LinkedHashMap<>();
    byDay.forEach(
        (day, m) -> {
          List<DayStudentRow> rows = new ArrayList<>();
          m.forEach(
              (sid, v) -> {
                String[] n = names.getOrDefault(sid, new String[] {"", ""});
                rows.add(new DayStudentRow(sid, n[0], n[1], v[0], v[1], v[2], v[0] + v[1] + v[2]));
              });
          rows.sort(
              Comparator.comparingInt(DayStudentRow::total)
                  .reversed()
                  .thenComparing(DayStudentRow::name));
          students.put(day, rows);
        });
    return new Daily(dayRows(lines), students);
  }

  // =====================================================================
  // 특별 포인트
  // =====================================================================
  @PostMapping("/{id}/grants")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Map<String, Integer> grant(@PathVariable UUID id, @Valid @RequestBody GrantIn r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    detail(id);
    String reason = blankToNull(r.reason());
    if (r.ruleId() != null) {
      String label =
          jdbc.sql(
                  "select label from point_rule where id = ? and event_id = ? and kind = 'SPECIAL'")
              .params(r.ruleId(), id)
              .query(String.class)
              .optional()
              .orElseThrow(
                  () -> new BusinessException(ErrorCode.VALIDATION_FAILED, "특별 포인트 기준을 다시 선택하세요."));
      reason = reason == null ? label : reason;
    }
    if (reason == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "부여 사유를 입력하세요.");
    }
    int n = 0;
    for (UUID sid : new HashSet<>(r.studentIds())) {
      n +=
          jdbc.sql(
                  """
                  insert into point_grant (tenant_id, event_id, student_id, rule_id, points, reason, granted_by)
                  select ?, ?, s.id, ?, ?, ?, ? from student s where s.id = ?
                  """)
              .params(user.tenantId(), id, r.ruleId(), r.points(), reason, user.memberId(), sid)
              .update();
    }
    return Map.of("granted", n);
  }

  @DeleteMapping("/{id}/grants/{grantId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteGrant(@PathVariable UUID id, @PathVariable UUID grantId) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    if (jdbc.sql("delete from point_grant where id = ? and event_id = ?")
            .params(grantId, id)
            .update()
        == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }

  // =====================================================================
  private Detail detail(UUID id) {
    Map<String, Object> e =
        jdbc.sql("select * from point_event where id = ?").param(id).query().listOfRows().stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "이벤트를 찾을 수 없습니다."));
    List<UUID> studentIds =
        jdbc.sql("select student_id from point_event_student where event_id = ?")
            .param(id)
            .query(UUID.class)
            .list();
    List<Rule> rules =
        jdbc.sql(
                """
                select id, kind, code, lesson_kind, label, points, min_points, max_points from point_rule where event_id = ?
                 order by case kind when 'ATTENDANCE' then 0 when 'ASSIGNMENT' then 1 else 2 end,
                          case lesson_kind when 'LESSON' then 1 when 'CLINIC' then 2 else 0 end, sort_order, label
                """)
            .param(id)
            .query(
                (rs, i) ->
                    new Rule(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getInt(6),
                        rs.getObject(7, Integer.class),
                        rs.getObject(8, Integer.class)))
            .list();
    List<RewardRow> rewards =
        jdbc.sql(
                "select id, min_points, max_points, gift from point_reward where event_id = ? order by min_points, gift")
            .param(id)
            .query(
                (rs, i) ->
                    new RewardRow(
                        rs.getObject(1, UUID.class),
                        rs.getInt(2),
                        rs.getObject(3, Integer.class),
                        rs.getString(4)))
            .list();
    return new Detail(
        id,
        (String) e.get("name"),
        ((java.sql.Date) e.get("start_date")).toLocalDate(),
        ((java.sql.Date) e.get("end_date")).toLocalDate(),
        (String) e.get("target"),
        (Boolean) e.get("show_on_checkout"),
        (Boolean) e.get("show_on_kiosk"),
        (String) e.get("memo"),
        studentIds,
        rules,
        rewards);
  }

  private List<Grant> grants(UUID eventId, UUID studentId) {
    return jdbc.sql(
            """
            select g.id, g.points, g.reason, r.label, tm.display_name, g.granted_at
              from point_grant g left join point_rule r on r.id = g.rule_id
              left join tenant_member tm on tm.id = g.granted_by
             where g.event_id = ? and g.student_id = ? order by g.granted_at desc
            """)
        .params(eventId, studentId)
        .query(
            (rs, i) ->
                new Grant(
                    rs.getObject(1, UUID.class),
                    rs.getInt(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getTimestamp(6) instanceof Timestamp ts ? ts.toInstant() : null))
        .list();
  }

  private void validate(Save r) {
    if (r.endDate().isBefore(r.startDate())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "종료일은 시작일보다 빠를 수 없습니다.");
    }
    if ("SELECTED".equals(r.target()) && (r.studentIds() == null || r.studentIds().isEmpty())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "대상 학생을 고르세요.");
    }
    if (r.rules() != null) {
      Set<String> seen = new HashSet<>();
      for (RuleIn rule : r.rules()) {
        switch (rule.kind()) {
          case "ATTENDANCE" -> {
            if (rule.code() == null || !ATTENDANCE_CODES.contains(rule.code())) {
              throw new BusinessException(ErrorCode.VALIDATION_FAILED, "출결 포인트의 출결 상태를 선택하세요.");
            }
            if ("STAY_MINUTES".equals(rule.code())) {
              if (rule.minPoints() == null || rule.maxPoints() == null) {
                throw new BusinessException(
                    ErrorCode.VALIDATION_FAILED, "시간(분) 포인트의 최소·최대 포인트를 입력하세요.");
              }
              if (rule.maxPoints() < rule.minPoints()) {
                throw new BusinessException(
                    ErrorCode.VALIDATION_FAILED, "시간(분) 포인트의 최대 포인트가 최소 포인트보다 작습니다.");
              }
              if (rule.points() < 0) {
                throw new BusinessException(
                    ErrorCode.VALIDATION_FAILED, "시간(분) 포인트의 1분당 포인트는 0 이상입니다.");
              }
            }
          }
          case "ASSIGNMENT" -> {
            if (rule.code() == null || !ASSIGNMENT_CODES.contains(rule.code())) {
              throw new BusinessException(ErrorCode.VALIDATION_FAILED, "과제 포인트의 대상을 선택하세요.");
            }
          }
          default -> {}
        }
        if (rule.code() != null
            && !"SPECIAL".equals(rule.kind())
            && !seen.add(rule.kind() + ":" + rule.code() + ":" + lessonKindOf(rule))) {
          throw new BusinessException(
              ErrorCode.VALIDATION_FAILED, "'" + rule.label() + "' 기준이 중복되었습니다. 하나만 남기세요.");
        }
      }
    }
    if (r.rewards() != null) {
      for (RewardIn w : r.rewards()) {
        if (w.maxPoints() != null && w.maxPoints() < w.minPoints()) {
          throw new BusinessException(
              ErrorCode.VALIDATION_FAILED, "'" + w.gift() + "' 선물 구간의 끝 포인트가 시작보다 작습니다.");
        }
      }
    }
  }

  /** 대상 학생·기준·선물을 저장한다. 기준은 id로 고치고(특별 포인트 내역의 연결 유지) 빠진 것은 지운다 */
  private void saveChildren(CurrentUser user, UUID id, Save r) {
    jdbc.sql("delete from point_event_student where event_id = ?").param(id).update();
    if ("SELECTED".equals(r.target())) {
      for (UUID sid : new HashSet<>(r.studentIds())) {
        jdbc.sql(
                """
                insert into point_event_student (tenant_id, event_id, student_id)
                select ?, ?, s.id from student s where s.id = ?
                """)
            .params(user.tenantId(), id, sid)
            .update();
      }
    }
    if (r.rules() != null) {
      List<UUID> keep = r.rules().stream().map(RuleIn::id).filter(x -> x != null).toList();
      if (keep.isEmpty()) {
        jdbc.sql("delete from point_rule where event_id = :id").param("id", id).update();
      } else {
        jdbc.sql("delete from point_rule where event_id = :id and id not in (:keep)")
            .param("id", id)
            .param("keep", keep)
            .update();
      }
      int sort = 0;
      for (RuleIn rule : r.rules()) {
        String code = "SPECIAL".equals(rule.kind()) ? null : rule.code();
        String lessonKind = lessonKindOf(rule);
        boolean stay = "STAY_MINUTES".equals(code) && "ATTENDANCE".equals(rule.kind());
        Integer minPts = stay ? rule.minPoints() : null;
        Integer maxPts = stay ? rule.maxPoints() : null;
        int updated =
            rule.id() == null
                ? 0
                : jdbc.sql(
                        """
                        update point_rule set kind = ?, code = ?, lesson_kind = ?, label = ?, points = ?, min_points = ?,
                               max_points = ?, sort_order = ? where id = ? and event_id = ?
                        """)
                    .params(
                        rule.kind(),
                        code,
                        lessonKind,
                        rule.label().strip(),
                        rule.points(),
                        minPts,
                        maxPts,
                        sort,
                        rule.id(),
                        id)
                    .update();
        if (updated == 0) {
          jdbc.sql(
                  """
                  insert into point_rule (tenant_id, event_id, kind, code, lesson_kind, label, points, min_points,
                                          max_points, sort_order)
                  values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                  """)
              .params(
                  user.tenantId(),
                  id,
                  rule.kind(),
                  code,
                  lessonKind,
                  rule.label().strip(),
                  rule.points(),
                  minPts,
                  maxPts,
                  sort)
              .update();
        }
        sort++;
      }
    }
    if (r.rewards() != null) {
      jdbc.sql("delete from point_reward where event_id = ?").param(id).update();
      for (RewardIn w : r.rewards()) {
        jdbc.sql(
                "insert into point_reward (tenant_id, event_id, min_points, max_points, gift) values (?, ?, ?, ?, ?)")
            .params(user.tenantId(), id, w.minPoints(), w.maxPoints(), w.gift().strip())
            .update();
      }
    }
  }

  /** 날짜별 합계 (최근 날짜부터) */
  private static List<DayRow> dayRows(List<PointEvents.DayLine> lines) {
    Map<LocalDate, int[]> sums = new java.util.TreeMap<>(Comparator.reverseOrder());
    Map<LocalDate, Set<UUID>> who = new LinkedHashMap<>();
    for (PointEvents.DayLine l : lines) {
      sums.computeIfAbsent(l.day(), k -> new int[3])[kindOrder(l.kind())] += l.points();
      who.computeIfAbsent(l.day(), k -> new HashSet<>()).add(l.studentId());
    }
    List<DayRow> rows = new ArrayList<>();
    sums.forEach(
        (day, v) ->
            rows.add(new DayRow(day, v[0], v[1], v[2], v[0] + v[1] + v[2], who.get(day).size())));
    return rows;
  }

  /** 수업 출결 기준(등원 제외)은 본수업·클리닉 중 하나 (보내지 않으면 본수업), 그 밖의 기준은 null */
  private static String lessonKindOf(RuleIn rule) {
    if (!"ATTENDANCE".equals(rule.kind())
        || "CHECKIN".equals(rule.code())
        || "STAY_MINUTES".equals(rule.code())) {
      return null;
    }
    return "CLINIC".equals(rule.lessonKind()) ? "CLINIC" : "LESSON";
  }

  private static int kindOrder(String kind) {
    return switch (kind) {
      case "ATTENDANCE" -> 0;
      case "ASSIGNMENT" -> 1;
      default -> 2;
    };
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
