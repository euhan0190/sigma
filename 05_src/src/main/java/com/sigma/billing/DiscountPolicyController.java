package com.sigma.billing;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DataIntegrityViolationException;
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
 * 할인 정책 (FR-AC-060).
 *
 * <ul>
 *   <li>자동 할인(SIBLING·LONG_TERM·MULTI_CLASS): 켜져 있으면 월 일괄 청구 때 조건에 맞는 학생에게 적용된다
 *   <li>임의 할인(MANUAL): 자동 적용되지 않고, 학생별 수강료의 '개별 할인'을 정할 때 고르는 기준으로 쓴다
 *   <li>적용 학생 수는 이번 달 청구서 항목의 할인 기록(discount_detail.policies)으로 센다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy/discount-policies")
class DiscountPolicyController {

  record Policy(
      UUID id,
      String name,
      String kind,
      String type,
      long value,
      boolean active,
      int appliedCount) {}

  record Save(
      @NotBlank(message = "할인 이름을 입력하세요") @Size(max = 50) String name,
      @NotNull @Pattern(regexp = "SIBLING|LONG_TERM|MULTI_CLASS|MANUAL", message = "할인 종류를 선택하세요")
          String kind,
      @NotNull @Pattern(regexp = "RATE|AMOUNT", message = "정률·정액을 선택하세요") String type,
      @NotNull @Positive(message = "할인 값은 0보다 커야 합니다") Long value) {}

  record Active(boolean active) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  DiscountPolicyController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  List<Policy> list() {
    guard.read(Permission.BILLING_READ);
    LocalDate month = YearMonth.now(Months.KST).atDay(1);
    return jdbc.sql(
            """
            select p.id, p.name, p.kind, p.discount_type, p.discount_value, p.active,
                   (select count(distinct i.student_id) from invoice i join invoice_item it on it.invoice_id = i.id
                     where i.billing_month = ? and i.status <> 'CANCELED'
                       and it.discount_detail -> 'policies' @> jsonb_build_array(p.name)) as applied
              from discount_policy p
             order by case p.kind when 'MANUAL' then 1 else 0 end, p.created_at
            """)
        .param(month)
        .query(
            (rs, i) ->
                new Policy(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getLong(5),
                    rs.getBoolean(6),
                    rs.getInt(7)))
        .list();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Policy create(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    validate(r);
    UUID id =
        jdbc.sql(
                """
                insert into discount_policy (tenant_id, name, kind, discount_type, discount_value)
                values (?, ?, ?, ?, ?) returning id
                """)
            .params(user.tenantId(), r.name().strip(), r.kind(), r.type(), r.value())
            .query(UUID.class)
            .single();
    return find(id);
  }

  @PutMapping("/{id}")
  @Transactional
  Policy update(@PathVariable UUID id, @Valid @RequestBody Save r) {
    guard.write(Permission.BILLING_WRITE);
    validate(r);
    int n =
        jdbc.sql(
                "update discount_policy set name = ?, kind = ?, discount_type = ?, discount_value = ? where id = ?")
            .params(r.name().strip(), r.kind(), r.type(), r.value(), id)
            .update();
    if (n == 0) {
      throw notFound();
    }
    return find(id);
  }

  /** 켜기·끄기. 다음 월 일괄 청구부터 반영된다 (이미 발행된 청구서는 그대로) */
  @PutMapping("/{id}/active")
  @Transactional
  Policy setActive(@PathVariable UUID id, @RequestBody Active r) {
    guard.write(Permission.BILLING_WRITE);
    if (jdbc.sql("update discount_policy set active = ? where id = ?")
            .params(r.active(), id)
            .update()
        == 0) {
      throw notFound();
    }
    return find(id);
  }

  /** 삭제. 학생에게 직접 연결된 정책은 지울 수 없다(끄기로 대신) */
  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.BILLING_WRITE);
    try {
      if (jdbc.sql("delete from discount_policy where id = ?").param(id).update() == 0) {
        throw notFound();
      }
    } catch (DataIntegrityViolationException ex) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, "학생에게 적용된 할인 정책은 삭제할 수 없습니다. 끄기로 처리하세요.");
    }
  }

  private void validate(Save r) {
    if ("RATE".equals(r.type()) && r.value() > 100) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "정률 할인은 100% 이하입니다.");
    }
  }

  private Policy find(UUID id) {
    return list().stream()
        .filter(p -> p.id().equals(id))
        .findFirst()
        .orElseThrow(DiscountPolicyController::notFound);
  }

  private static BusinessException notFound() {
    return new BusinessException(ErrorCode.NOT_FOUND, "할인 정책을 찾을 수 없습니다.");
  }
}
