package com.sigma.lesson;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 학원 일정 (월별 일정표): 방학·휴원, 시험기간, 특강·행사, 업무 메모. */
@RestController
@RequestMapping("/api/v1/academy/events")
class AcademyEventController {

  private static final int MAX_DAYS = 400;

  record EventRow(
      UUID id,
      LocalDate startsOn,
      LocalDate endsOn,
      String title,
      String category,
      String target,
      String memo) {}

  record SaveEvent(
      @NotNull(message = "날짜를 입력하세요") LocalDate startsOn,
      LocalDate endsOn,
      @NotBlank(message = "일정 이름을 입력하세요") @Size(max = 100) String title,
      @Pattern(regexp = "HOLIDAY|CLOSED|EXAM|EVENT|TASK|ETC") String category,
      @Size(max = 50) String target,
      @Size(max = 1000) String memo) {}

  record Bulk(boolean skipDuplicates, @NotEmpty @Size(max = 500) List<@Valid SaveEvent> events) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  AcademyEventController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  /** 기간과 겹치는 일정 */
  @GetMapping
  @Transactional(readOnly = true)
  List<EventRow> list(@RequestParam LocalDate from, @RequestParam LocalDate to) {
    guard.read(Permission.CLASS_READ);
    if (to.isBefore(from) || from.plusDays(MAX_DAYS).isBefore(to)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "조회 기간이 올바르지 않습니다.");
    }
    return jdbc.sql(
            """
            select id, starts_on, ends_on, title, category, target, memo from academy_event
             where starts_on <= ? and ends_on >= ? order by starts_on, ends_on desc, title
            """)
        .params(to, from)
        .query(
            (rs, i) ->
                new EventRow(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, LocalDate.class),
                    rs.getObject(3, LocalDate.class),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7)))
        .list();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID create(@Valid @RequestBody SaveEvent r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    return insert(user, r);
  }

  /** 엑셀 일정표에서 한꺼번에 등록. skipDuplicates 이면 같은 날·같은 이름 일정은 건너뛴다 */
  @PostMapping("/bulk")
  @Transactional
  Map<String, Integer> bulk(@Valid @RequestBody Bulk r) {
    CurrentUser user = guard.write(Permission.CLASS_WRITE);
    int created = 0;
    int skipped = 0;
    for (SaveEvent e : r.events()) {
      if (r.skipDuplicates()
          && jdbc.sql(
                  "select exists (select 1 from academy_event where starts_on = ? and title = ?)")
              .params(e.startsOn(), e.title().strip())
              .query(Boolean.class)
              .single()) {
        skipped++;
        continue;
      }
      insert(user, e);
      created++;
    }
    return Map.of("created", created, "skipped", skipped);
  }

  @PutMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void update(@PathVariable UUID id, @Valid @RequestBody SaveEvent r) {
    guard.write(Permission.CLASS_WRITE);
    LocalDate endsOn = endsOn(r);
    int n =
        jdbc.sql(
                """
                update academy_event set starts_on = ?, ends_on = ?, title = ?, category = ?, target = ?, memo = ?,
                       updated_at = now()
                 where id = ?
                """)
            .params(
                r.startsOn(),
                endsOn,
                r.title().strip(),
                r.category() != null ? r.category() : "EVENT",
                blankToNull(r.target()),
                blankToNull(r.memo()),
                id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "일정을 찾을 수 없습니다.");
    }
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.CLASS_WRITE);
    if (jdbc.sql("delete from academy_event where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "일정을 찾을 수 없습니다.");
    }
  }

  private UUID insert(CurrentUser user, SaveEvent r) {
    return jdbc.sql(
            """
            insert into academy_event (tenant_id, starts_on, ends_on, title, category, target, memo, created_by)
            values (?, ?, ?, ?, ?, ?, ?, ?) returning id
            """)
        .params(
            user.tenantId(),
            r.startsOn(),
            endsOn(r),
            r.title().strip(),
            r.category() != null ? r.category() : "EVENT",
            blankToNull(r.target()),
            blankToNull(r.memo()),
            user.userId())
        .query(UUID.class)
        .single();
  }

  private static LocalDate endsOn(SaveEvent r) {
    LocalDate end = r.endsOn() != null ? r.endsOn() : r.startsOn();
    if (end.isBefore(r.startsOn())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "끝나는 날이 시작일보다 빠릅니다.");
    }
    if (r.startsOn().plusDays(MAX_DAYS).isBefore(end)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "일정 기간이 너무 깁니다.");
    }
    return end;
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
