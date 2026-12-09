package com.sigma.code;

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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 > 공통코드: 코드 그룹(header)과 코드(detail) 관리, 화면용 코드 목록 조회.
 *
 * <p>시스템 그룹은 업무 로직·DB 제약과 묶인 값이라 코드 추가·삭제·사용 중지를 막고 이름·순서·속성만 고칠 수 있다.
 */
@RestController
class CommonCodeController {

  private static final String SETTINGS = "/api/v1/academy/settings/code-groups";

  /** 화면용: 사용 중인 코드만 */
  record LookupCode(String code, String name, String attr1, String attr2) {}

  record LookupGroup(String groupCode, String name, List<LookupCode> codes) {}

  record Group(
      String groupCode,
      String name,
      String description,
      boolean system,
      int sortOrder,
      boolean enabled,
      int codeCount) {}

  record Code(
      String code,
      String name,
      int sortOrder,
      boolean enabled,
      String attr1,
      String attr2,
      String description) {}

  record GroupCreate(
      @NotBlank(message = "그룹 코드를 입력하세요")
          @Pattern(
              regexp = "^[A-Z][A-Z0-9_]{1,39}$",
              message = "그룹 코드는 영문 대문자로 시작하고 영문 대문자·숫자·밑줄(_)로 2~40자입니다")
          String groupCode,
      @NotBlank(message = "그룹 이름을 입력하세요") @Size(max = 50) String name,
      @Size(max = 200) String description,
      Integer sortOrder,
      Boolean enabled) {}

  record GroupUpdate(
      @NotBlank(message = "그룹 이름을 입력하세요") @Size(max = 50) String name,
      @Size(max = 200) String description,
      @NotNull Integer sortOrder,
      @NotNull Boolean enabled) {}

  record CodeSave(
      @NotBlank(message = "코드를 입력하세요") @Size(max = 30, message = "코드는 30자까지입니다") String code,
      @NotBlank(message = "코드 이름을 입력하세요") @Size(max = 50, message = "코드 이름은 50자까지입니다") String name,
      @NotNull Integer sortOrder,
      @NotNull Boolean enabled,
      @Size(max = 50) String attr1,
      @Size(max = 50) String attr2,
      @Size(max = 200) String description) {}

  record CodesSave(@NotNull @Valid @Size(max = 500) List<CodeSave> codes) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  CommonCodeController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  // ------------------------------------------------------------------
  // 화면용 조회 (학원 구성원 누구나)
  // ------------------------------------------------------------------

  @GetMapping("/api/v1/academy/codes")
  @Transactional(readOnly = true)
  List<LookupGroup> lookup() {
    CurrentUser.require().requireTenant();
    Map<String, LookupGroup> groups = new LinkedHashMap<>();
    jdbc.sql(
            """
            select g.group_code, g.name as group_name, c.code, c.name, c.attr1, c.attr2
              from common_code_group g
              left join common_code c on c.tenant_id = g.tenant_id and c.group_code = g.group_code and c.enabled
             where g.enabled
             order by g.sort_order, g.group_code, c.sort_order, c.code
            """)
        .query(
            rs -> {
              String groupName = rs.getString("group_name");
              LookupGroup group =
                  groups.computeIfAbsent(
                      rs.getString("group_code"),
                      k -> new LookupGroup(k, groupName, new ArrayList<>()));
              if (rs.getString("code") != null) {
                group
                    .codes()
                    .add(
                        new LookupCode(
                            rs.getString("code"),
                            rs.getString("name"),
                            rs.getString("attr1"),
                            rs.getString("attr2")));
              }
            });
    return List.copyOf(groups.values());
  }

  // ------------------------------------------------------------------
  // 그룹(header)
  // ------------------------------------------------------------------

  @GetMapping(SETTINGS)
  @Transactional(readOnly = true)
  List<Group> groups() {
    guard.read(Permission.SETTINGS_WRITE);
    return jdbc.sql(
            """
            select g.group_code, g.name, g.description, g.is_system, g.sort_order, g.enabled,
                   (select count(*) from common_code c where c.tenant_id = g.tenant_id and c.group_code = g.group_code) as code_count
              from common_code_group g
             order by g.sort_order, g.group_code
            """)
        .query(CommonCodeController::group)
        .list();
  }

  @PostMapping(SETTINGS)
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Group createGroup(@Valid @RequestBody GroupCreate r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    if (findGroup(r.groupCode()) != null) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 있는 그룹 코드입니다: " + r.groupCode());
    }
    int sortOrder =
        r.sortOrder() != null
            ? r.sortOrder()
            : jdbc.sql("select coalesce(max(sort_order), 0) + 10 from common_code_group")
                .query(Integer.class)
                .single();
    jdbc.sql(
            """
            insert into common_code_group (tenant_id, group_code, name, description, is_system, sort_order, enabled, updated_by)
            values (?, ?, ?, ?, false, ?, ?, ?)
            """)
        .params(
            user.tenantId(),
            r.groupCode(),
            r.name().strip(),
            blankToNull(r.description()),
            sortOrder,
            r.enabled() == null || r.enabled(),
            user.userId())
        .update();
    return findGroup(r.groupCode());
  }

  @PutMapping(SETTINGS + "/{groupCode}")
  @Transactional
  Group updateGroup(@PathVariable String groupCode, @Valid @RequestBody GroupUpdate r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    Group group = requireGroup(groupCode);
    if (group.system() && !r.enabled()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "시스템 그룹은 사용 중지할 수 없습니다.");
    }
    jdbc.sql(
            "update common_code_group set name = ?, description = ?, sort_order = ?, enabled = ?, updated_by = ? where group_code = ?")
        .params(
            r.name().strip(),
            blankToNull(r.description()),
            r.sortOrder(),
            r.enabled(),
            user.userId(),
            groupCode)
        .update();
    return findGroup(groupCode);
  }

  @DeleteMapping(SETTINGS + "/{groupCode}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteGroup(@PathVariable String groupCode) {
    guard.write(Permission.SETTINGS_WRITE);
    if (requireGroup(groupCode).system()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "시스템 그룹은 삭제할 수 없습니다.");
    }
    jdbc.sql("delete from common_code_group where group_code = ?").param(groupCode).update();
  }

  // ------------------------------------------------------------------
  // 코드(detail): 그룹의 코드 목록을 한 번에 저장한다 (빠진 코드는 삭제)
  // ------------------------------------------------------------------

  @GetMapping(SETTINGS + "/{groupCode}/codes")
  @Transactional(readOnly = true)
  List<Code> codes(@PathVariable String groupCode) {
    guard.read(Permission.SETTINGS_WRITE);
    requireGroup(groupCode);
    return loadCodes(groupCode);
  }

  @PutMapping(SETTINGS + "/{groupCode}/codes")
  @Transactional
  List<Code> saveCodes(@PathVariable String groupCode, @Valid @RequestBody CodesSave r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    Group group = requireGroup(groupCode);
    Set<String> seen = new HashSet<>();
    for (CodeSave c : r.codes()) {
      if (!seen.add(c.code().strip())) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "코드가 중복됩니다: " + c.code().strip());
      }
    }
    if (group.system()) {
      Set<String> existing = new HashSet<>(loadCodes(groupCode).stream().map(Code::code).toList());
      if (!existing.equals(seen)) {
        throw new BusinessException(
            ErrorCode.INVALID_STATE, "시스템 그룹은 코드를 추가하거나 삭제할 수 없습니다. 이름·순서·속성만 고칠 수 있습니다.");
      }
      if (r.codes().stream().anyMatch(c -> !c.enabled())) {
        throw new BusinessException(ErrorCode.INVALID_STATE, "시스템 그룹의 코드는 사용 중지할 수 없습니다.");
      }
    }

    jdbc.sql("delete from common_code where group_code = ? and not (code = any (?))")
        .params(groupCode, seen.toArray(String[]::new))
        .update();
    UUID tenantId = user.tenantId();
    for (CodeSave c : r.codes()) {
      jdbc.sql(
              """
              insert into common_code (tenant_id, group_code, code, name, sort_order, enabled, attr1, attr2, description, updated_by)
              values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
              on conflict (tenant_id, group_code, code) do update
                 set name = excluded.name, sort_order = excluded.sort_order, enabled = excluded.enabled,
                     attr1 = excluded.attr1, attr2 = excluded.attr2, description = excluded.description,
                     updated_by = excluded.updated_by
              """)
          .params(
              tenantId,
              groupCode,
              c.code().strip(),
              c.name().strip(),
              c.sortOrder(),
              c.enabled(),
              blankToNull(c.attr1()),
              blankToNull(c.attr2()),
              blankToNull(c.description()),
              user.userId())
          .update();
    }
    return loadCodes(groupCode);
  }

  // ------------------------------------------------------------------

  private List<Code> loadCodes(String groupCode) {
    return jdbc.sql(
            """
            select code, name, sort_order, enabled, attr1, attr2, description
              from common_code where group_code = ? order by sort_order, code
            """)
        .param(groupCode)
        .query(
            (rs, i) ->
                new Code(
                    rs.getString("code"),
                    rs.getString("name"),
                    rs.getInt("sort_order"),
                    rs.getBoolean("enabled"),
                    rs.getString("attr1"),
                    rs.getString("attr2"),
                    rs.getString("description")))
        .list();
  }

  private Group findGroup(String groupCode) {
    return jdbc.sql(
            """
            select g.group_code, g.name, g.description, g.is_system, g.sort_order, g.enabled,
                   (select count(*) from common_code c where c.tenant_id = g.tenant_id and c.group_code = g.group_code) as code_count
              from common_code_group g where g.group_code = ?
            """)
        .param(groupCode)
        .query(CommonCodeController::group)
        .optional()
        .orElse(null);
  }

  private Group requireGroup(String groupCode) {
    Group group = findGroup(groupCode);
    if (group == null) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "코드 그룹을 찾을 수 없습니다: " + groupCode);
    }
    return group;
  }

  private static Group group(ResultSet rs, int i) throws SQLException {
    return new Group(
        rs.getString("group_code"),
        rs.getString("name"),
        rs.getString("description"),
        rs.getBoolean("is_system"),
        rs.getInt("sort_order"),
        rs.getBoolean("enabled"),
        rs.getInt("code_count"));
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }
}
