package com.sigma.dashboard;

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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 대시보드 바로가기. 학원마다 대시보드 상단에 보여 줄 바로가기와 순서·표시 이름을 정한다.
 *
 * <ul>
 *   <li>바로가기 종류(code)와 이동할 화면은 화면의 카탈로그가 정한다. 서버는 코드 형식·중복·개수만 검사한다
 *   <li>한 번도 설정하지 않은 학원은 {@code configured=false}로 응답하고 화면이 기본 바로가기를 보여 준다
 *   <li>설정 후 모두 지우면 {@code configured=true}, 빈 목록 → 바로가기를 숨긴다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class DashboardShortcutController {

  static final int MAX_SHORTCUTS = 12;

  record Shortcut(
      @NotBlank(message = "바로가기를 선택하세요")
          @Pattern(regexp = "^[A-Z0-9][A-Z0-9_-]{0,39}$", message = "바로가기 코드 형식이 아닙니다")
          String code,
      @Size(max = 20, message = "표시 이름은 20자 이내입니다") String label) {}

  record View(boolean configured, List<Shortcut> shortcuts) {}

  record Save(
      @NotNull @Size(max = MAX_SHORTCUTS, message = "바로가기는 " + MAX_SHORTCUTS + "개까지 등록할 수 있습니다")
          List<@Valid Shortcut> shortcuts) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  DashboardShortcutController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  /** 대시보드가 쓰는 바로가기 (대시보드를 볼 수 있으면 조회 가능) */
  @GetMapping("/dashboard/shortcuts")
  @Transactional(readOnly = true)
  View get() {
    guard.read(Permission.DASHBOARD_READ);
    return load();
  }

  /** 학원 설정 > 대시보드 바로가기 저장 (목록 전체를 순서대로 바꾼다) */
  @PutMapping("/settings/dashboard-shortcuts")
  @Transactional
  View save(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    Set<String> codes = new HashSet<>();
    for (Shortcut s : r.shortcuts()) {
      if (!codes.add(s.code())) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "같은 바로가기를 두 번 넣었습니다.");
      }
    }
    jdbc.sql(
            """
            insert into tenant_dashboard_setting (tenant_id, updated_by) values (?, ?)
            on conflict (tenant_id) do update set updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(user.tenantId(), user.memberId())
        .update();
    jdbc.sql("delete from dashboard_shortcut").update();
    for (int i = 0; i < r.shortcuts().size(); i++) {
      Shortcut s = r.shortcuts().get(i);
      String label = s.label() == null || s.label().isBlank() ? null : s.label().strip();
      jdbc.sql(
              "insert into dashboard_shortcut (tenant_id, code, label, sort_order) values (?, ?, ?, ?)")
          .params(user.tenantId(), s.code(), label, i)
          .update();
    }
    return load();
  }

  /** 기본 바로가기로 되돌린다 */
  @DeleteMapping("/settings/dashboard-shortcuts")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void reset() {
    guard.write(Permission.SETTINGS_WRITE);
    jdbc.sql("delete from tenant_dashboard_setting").update();
  }

  private View load() {
    boolean configured =
        jdbc.sql("select exists (select 1 from tenant_dashboard_setting)")
            .query(Boolean.class)
            .single();
    List<Shortcut> shortcuts =
        jdbc.sql("select code, label from dashboard_shortcut order by sort_order")
            .query((rs, i) -> new Shortcut(rs.getString(1), rs.getString(2)))
            .list();
    return new View(configured, shortcuts);
  }
}
