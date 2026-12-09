package com.sigma.support;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 테스트 전용 엔드포인트. 요청 → 인증 → 테넌트 컨텍스트 → DB 경로와 오류 응답 형식을 검증한다. */
@RestController
@RequestMapping("/api/v1/academy/_probe")
class ProbeController {

  record TenantProbe(String contextTenant, String dbTenant) {}

  record NameRequest(@NotBlank(message = "이름은 필수입니다") String name) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;

  ProbeController(DataSource dataSource, PlatformTransactionManager transactionManager) {
    this.jdbc = JdbcClient.create(dataSource);
    this.transaction = new TransactionTemplate(transactionManager);
  }

  @GetMapping("/tenant")
  TenantProbe tenant() {
    String dbTenant =
        transaction.execute(
            status ->
                jdbc.sql("select nullif(current_setting('app.tenant_id', true), '')")
                    .query(String.class)
                    .optional()
                    .orElse(null));
    return new TenantProbe(TenantContext.current().map(UUID::toString).orElse(null), dbTenant);
  }

  @GetMapping("/business-error")
  void businessError() {
    throw new BusinessException(
        ErrorCode.STUDENT_LIMIT_EXCEEDED, "현재 요금제(Basic)의 재원생 한도 50명을 초과합니다.");
  }

  @PostMapping("/validation")
  void validation(@Valid @RequestBody NameRequest request) {}

  @PostMapping("/duplicate-student")
  void duplicateStudent(@RequestParam UUID branchId) {
    transaction.executeWithoutResult(
        status -> {
          for (int i = 0; i < 2; i++) {
            jdbc.sql(
                    "insert into student (tenant_id, branch_id, student_no, name) values (?, ?, 'DUP', '중복')")
                .params(TenantContext.require(), branchId)
                .update();
          }
        });
  }

  @GetMapping("/crash")
  void crash() {
    throw new IllegalStateException("내부 비밀 정보가 담긴 메시지");
  }
}
