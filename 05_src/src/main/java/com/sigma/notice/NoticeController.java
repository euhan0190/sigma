package com.sigma.notice;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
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

/** 공지사항 (FR-AC-073). 전체 또는 반(여러 개) 대상, 상단 고정. 학부모·학생 포털에 게시된다. */
@RestController
@RequestMapping("/api/v1/academy/notices")
class NoticeController {

  record NoticeRow(
      UUID id,
      String title,
      String content,
      String target,
      List<UUID> classGroupIds,
      List<String> classNames,
      boolean pinned,
      Instant publishedAt,
      UUID authorId,
      String author,
      int views) {}

  record SaveNotice(
      @NotBlank(message = "제목을 입력하세요") @Size(max = 100) String title,
      @NotBlank(message = "내용을 입력하세요") @Size(max = 5000) String content,
      @NotNull @Pattern(regexp = "ALL|CLASS") String target,
      List<UUID> classGroupIds,
      boolean pinned) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  NoticeController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  List<NoticeRow> list() {
    guard.read(Permission.MESSAGE_READ);
    Map<UUID, List<UUID>> targetIds = new LinkedHashMap<>();
    Map<UUID, List<String>> targetNames = new LinkedHashMap<>();
    jdbc.sql(
            "select t.notice_id, t.class_group_id, cg.name from notice_target t join class_group cg on cg.id = t.class_group_id order by cg.name")
        .query()
        .listOfRows()
        .forEach(
            row -> {
              UUID notice = (UUID) row.get("notice_id");
              targetIds
                  .computeIfAbsent(notice, k -> new ArrayList<>())
                  .add((UUID) row.get("class_group_id"));
              targetNames
                  .computeIfAbsent(notice, k -> new ArrayList<>())
                  .add((String) row.get("name"));
            });
    return jdbc.sql(
            """
            select n.id, n.title, n.content, n.target_type, n.is_pinned, coalesce(n.published_at, n.created_at) as published_at,
                   n.author_id, m.display_name, n.view_count
              from notice n left join tenant_member m on m.id = n.author_id
             order by n.is_pinned desc, coalesce(n.published_at, n.created_at) desc
            """)
        .query(
            (rs, i) -> {
              UUID id = rs.getObject("id", UUID.class);
              return new NoticeRow(
                  id,
                  rs.getString("title"),
                  rs.getString("content"),
                  rs.getString("target_type"),
                  targetIds.getOrDefault(id, List.of()),
                  targetNames.getOrDefault(id, List.of()),
                  rs.getBoolean("is_pinned"),
                  rs.getTimestamp("published_at") instanceof Timestamp ts ? ts.toInstant() : null,
                  rs.getObject("author_id", UUID.class),
                  rs.getString("display_name") == null ? "-" : rs.getString("display_name"),
                  rs.getInt("view_count"));
            })
        .list();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  UUID create(@Valid @RequestBody SaveNotice r) {
    CurrentUser user = guard.write(Permission.NOTICE_WRITE);
    validateTargets(r);
    UUID id =
        jdbc.sql(
                """
                insert into notice (tenant_id, title, content, target_type, is_pinned, published_at, author_id)
                values (?, ?, ?, ?, ?, now(), ?) returning id
                """)
            .params(
                user.tenantId(),
                r.title().strip(),
                r.content().strip(),
                r.target(),
                r.pinned(),
                user.memberId())
            .query(UUID.class)
            .single();
    saveTargets(user.tenantId(), id, r);
    return id;
  }

  @PutMapping("/{id}")
  @Transactional
  void update(@PathVariable UUID id, @Valid @RequestBody SaveNotice r) {
    CurrentUser user = guard.write(Permission.NOTICE_WRITE);
    validateTargets(r);
    int n =
        jdbc.sql(
                "update notice set title = ?, content = ?, target_type = ?, is_pinned = ?, updated_at = now() where id = ?")
            .params(r.title().strip(), r.content().strip(), r.target(), r.pinned(), id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "공지를 찾을 수 없습니다.");
    }
    jdbc.sql("delete from notice_target where notice_id = ?").param(id).update();
    saveTargets(user.tenantId(), id, r);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.NOTICE_WRITE);
    jdbc.sql("delete from notice_target where notice_id = ?").param(id).update();
    if (jdbc.sql("delete from notice where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "공지를 찾을 수 없습니다.");
    }
  }

  private static void validateTargets(SaveNotice r) {
    if ("CLASS".equals(r.target()) && (r.classGroupIds() == null || r.classGroupIds().isEmpty())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "공지할 반을 하나 이상 고르세요.");
    }
  }

  private void saveTargets(UUID tenantId, UUID noticeId, SaveNotice r) {
    if (!"CLASS".equals(r.target())) {
      return;
    }
    for (UUID cg : r.classGroupIds().stream().distinct().toList()) {
      jdbc.sql("insert into notice_target (tenant_id, notice_id, class_group_id) values (?, ?, ?)")
          .params(tenantId, noticeId, cg)
          .update();
    }
  }
}
