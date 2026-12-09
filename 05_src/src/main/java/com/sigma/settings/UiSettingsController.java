package com.sigma.settings;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * 학원 설정 > UI 관리. 메뉴 배치·표시·순서·이름, 색상 테마, 글자 크기·밀도·모서리·애니메이션, 시작 화면을 학원 단위로 정한다.
 *
 * <ul>
 *   <li>조회: 학원 직원이면 누구나 (화면 모양을 정하는 값이라 권한과 무관)
 *   <li>저장·초기화: 학원 설정 권한(SETTINGS_WRITE)
 *   <li>메뉴를 숨겨도 화면 권한은 그대로다 (메뉴에서만 감춘다)
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy/settings/ui")
class UiSettingsController {

  private static final JsonMapper JSON = JsonMapper.shared();
  private static final String MENU_ID = "^M-AC-[0-9]{2}(-[0-9]{1,2})?$";

  /** UI 설정 한 벌. 값 목록은 화면 api/uiSettings.ts 와 같다 */
  record UiSettings(
      @NotNull @Pattern(regexp = "SIDE|TOP|MIXED", message = "메뉴 배치 값이 올바르지 않습니다") String layout,
      @NotNull
          @Pattern(
              regexp = "INDIGO|BLUE|TEAL|GREEN|ORANGE|ROSE|PURPLE|SLATE",
              message = "색상 테마 값이 올바르지 않습니다")
          String accent,
      @NotNull @Pattern(regexp = "USER|LIGHT|DARK", message = "기본 화면 모드 값이 올바르지 않습니다")
          String defaultMode,
      @NotNull @Pattern(regexp = "S|M|L", message = "글자 크기 값이 올바르지 않습니다") String fontSize,
      @NotNull @Pattern(regexp = "COMFORTABLE|COMPACT", message = "화면 밀도 값이 올바르지 않습니다")
          String density,
      @NotNull @Pattern(regexp = "ROUND|SOFT|SQUARE", message = "모서리 값이 올바르지 않습니다") String radius,
      boolean animations,
      @NotNull @Size(max = 100) List<@Pattern(regexp = MENU_ID) String> hiddenMenus,
      @NotNull @Size(max = 50) List<@Pattern(regexp = MENU_ID) String> menuOrder,
      @NotNull @Size(max = 100)
          Map<
                  @Pattern(regexp = MENU_ID) String,
                  @Size(min = 1, max = 20, message = "메뉴 이름은 20자 이내입니다") String>
              menuLabels,
      @NotNull @Pattern(regexp = "^/[a-z0-9/-]{0,60}$", message = "시작 화면 주소가 올바르지 않습니다")
          String startPage) {}

  /** configured=false 면 저장한 적이 없어 화면 기본값을 쓴다 */
  record View(boolean configured, UiSettings settings) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  UiSettingsController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  View get() {
    CurrentUser user = CurrentUser.require();
    if (user.tenantId() == null) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "학원 계정으로 로그인하세요.");
    }
    return load();
  }

  @PutMapping
  @Transactional
  View save(@Valid @RequestBody UiSettings r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    if (r.hiddenMenus().contains("M-AC-11") || r.hiddenMenus().contains("M-AC-11-5")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학원 설정 메뉴와 UI 관리는 숨길 수 없습니다.");
    }
    jdbc.sql(
            """
            insert into tenant_ui_setting (tenant_id, settings, updated_by) values (?, ?::jsonb, ?)
            on conflict (tenant_id) do update
               set settings = excluded.settings, updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(user.tenantId(), JSON.writeValueAsString(r), user.memberId())
        .update();
    return load();
  }

  /** 기본 UI로 되돌린다 */
  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void reset() {
    guard.write(Permission.SETTINGS_WRITE);
    jdbc.sql("delete from tenant_ui_setting").update();
  }

  private View load() {
    return jdbc.sql("select settings::text from tenant_ui_setting")
        .query(String.class)
        .optional()
        .map(json -> new View(true, JSON.readValue(json, UiSettings.class)))
        .orElse(new View(false, null));
  }
}
