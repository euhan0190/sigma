package com.sigma.billing.expense;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 회계 관리 > 지출 관리 · 카드 내역 가져오기. 지출 한 건이 간편장부 한 줄이다.
 *
 * <p>입력하는 순간 계정과목·결제수단·증빙 종류가 함께 붙고, 국세청 기준에 비춰 확인 사항(flags)을 붙여 돌려준다.
 */
@RestController
@RequestMapping("/api/v1/academy")
class ExpenseController {

  static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
  static final Map<String, String> FILE_TYPES =
      Map.of(
          "png", "image/png",
          "jpg", "image/jpeg",
          "jpeg", "image/jpeg",
          "webp", "image/webp",
          "heic", "image/heic",
          "heif", "image/heif",
          "pdf", "application/pdf");

  record FileRef(UUID id, String fileName, String contentType, long sizeBytes) {}

  record Expense(
      UUID id,
      LocalDate spentOn,
      long amount,
      String merchant,
      String account,
      String accountLabel,
      String payMethod,
      String proofType,
      int businessRatio,
      String counterparty,
      String memo,
      boolean spouseExcluded,
      String source,
      long deductible,
      List<String> flags,
      List<FileRef> files,
      Instant createdAt) {}

  record Save(
      @NotNull(message = "날짜를 입력하세요") LocalDate spentOn,
      @NotNull @Positive(message = "금액은 0보다 커야 합니다") Long amount,
      @NotBlank(message = "거래처(가맹점)를 입력하세요") @Size(max = 100) String merchant,
      @NotBlank String account,
      @NotBlank String payMethod,
      @NotBlank String proofType,
      @Min(1) @Max(100) Integer businessRatio,
      @Size(max = 100) String counterparty,
      @Size(max = 500) String memo,
      Boolean spouseExcluded) {}

  record ImportRow(
      @NotNull LocalDate spentOn,
      @NotNull @Positive Long amount,
      @NotBlank @Size(max = 100) String merchant,
      @NotBlank String account,
      @NotBlank String payMethod,
      @NotBlank String proofType,
      @Size(max = 500) String memo,
      @Size(max = 200) String importKey) {}

  record ImportRequest(@NotNull @Size(max = 2000) List<@Valid ImportRow> rows, boolean learn) {}

  record ImportResult(int created, int skipped) {}

  record Rule(String merchantKey, String account) {}

  record SpouseExcluded(List<UUID> ids, boolean excluded) {}

  record StoredFile(String fileName, String contentType, byte[] data) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final Accounting accounting;

  ExpenseController(DataSource dataSource, AccessGuard guard, Accounting accounting) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.accounting = accounting;
  }

  /** 기간 지출 목록 (기본: 올해) */
  @GetMapping("/expenses")
  @Transactional(readOnly = true)
  List<Expense> list(
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to) {
    guard.read(Permission.BILLING_READ);
    int year = LocalDate.now(Accounting.KST).getYear();
    return query(
        from == null ? LocalDate.of(year, 1, 1) : from,
        to == null ? LocalDate.of(year, 12, 31) : to,
        null);
  }

  List<Expense> query(LocalDate from, LocalDate to, UUID id) {
    Accounting.Setting s = accounting.setting();
    Map<UUID, List<FileRef>> files = new HashMap<>();
    jdbc.sql(
            """
            select f.expense_id, f.id, f.file_name, f.content_type, f.size_bytes
              from expense_file f join expense e on e.id = f.expense_id
             where (cast(? as uuid) is null or e.id = ?)
               and (cast(? as uuid) is not null or e.spent_on between ? and ?)
             order by f.created_at
            """)
        .params(id, id, id, from, to)
        .query(
            (rs, i) ->
                files
                    .computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                    .add(
                        new FileRef(
                            rs.getObject(2, UUID.class),
                            rs.getString(3),
                            rs.getString(4),
                            rs.getLong(5))))
        .list();
    return jdbc.sql(
            """
            select id, spent_on, amount, merchant, account, pay_method, proof_type, business_ratio,
                   counterparty, memo, spouse_excluded, source, created_at
              from expense
             where (cast(? as uuid) is null or id = ?)
               and (cast(? as uuid) is not null or spent_on between ? and ?)
             order by spent_on desc, created_at desc
            """)
        .params(id, id, id, from, to)
        .query(
            (rs, i) -> {
              UUID eid = rs.getObject(1, UUID.class);
              List<FileRef> fs = files.getOrDefault(eid, List.of());
              String account = rs.getString(5);
              long amount = rs.getLong(3);
              int ratio = rs.getInt(8);
              List<String> flags =
                  Accounting.flags(
                      s,
                      account,
                      amount,
                      rs.getString(6),
                      rs.getString(7),
                      ratio,
                      rs.getBoolean(11),
                      fs.size());
              return new Expense(
                  eid,
                  rs.getObject(2, LocalDate.class),
                  amount,
                  rs.getString(4),
                  account,
                  Accounting.accountLabel(account),
                  rs.getString(6),
                  rs.getString(7),
                  ratio,
                  rs.getString(9),
                  rs.getString(10),
                  rs.getBoolean(11),
                  rs.getString(12),
                  Accounting.deductible(amount, ratio, flags),
                  flags,
                  fs,
                  rs.getTimestamp(13).toInstant());
            })
        .list();
  }

  private Expense find(UUID id) {
    return query(null, null, id).stream()
        .findFirst()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "지출을 찾을 수 없습니다."));
  }

  @PostMapping("/expenses")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Expense create(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    Accounting.validateCodes(r.account(), r.payMethod(), r.proofType());
    accounting.requireOpen(r.spentOn());
    UUID id =
        jdbc.sql(
                """
                insert into expense (tenant_id, spent_on, amount, merchant, account, pay_method, proof_type,
                                     business_ratio, counterparty, memo, spouse_excluded, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                r.spentOn(),
                r.amount(),
                r.merchant().strip(),
                r.account(),
                r.payMethod(),
                r.proofType(),
                r.businessRatio() == null ? 100 : r.businessRatio(),
                blank(r.counterparty()),
                blank(r.memo()),
                Boolean.TRUE.equals(r.spouseExcluded()),
                user.memberId())
            .query(UUID.class)
            .single();
    return find(id);
  }

  @PutMapping("/expenses/{id}")
  @Transactional
  Expense update(@PathVariable UUID id, @Valid @RequestBody Save r) {
    guard.write(Permission.BILLING_WRITE);
    Accounting.validateCodes(r.account(), r.payMethod(), r.proofType());
    accounting.requireOpen(find(id).spentOn(), r.spentOn());
    jdbc.sql(
            """
            update expense set spent_on = ?, amount = ?, merchant = ?, account = ?, pay_method = ?, proof_type = ?,
                   business_ratio = ?, counterparty = ?, memo = ?, spouse_excluded = ?
             where id = ?
            """)
        .params(
            r.spentOn(),
            r.amount(),
            r.merchant().strip(),
            r.account(),
            r.payMethod(),
            r.proofType(),
            r.businessRatio() == null ? 100 : r.businessRatio(),
            blank(r.counterparty()),
            blank(r.memo()),
            Boolean.TRUE.equals(r.spouseExcluded()),
            id)
        .update();
    return find(id);
  }

  @DeleteMapping("/expenses/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.BILLING_WRITE);
    accounting.requireOpen(find(id).spentOn());
    jdbc.sql("delete from expense where id = ?").param(id).update();
  }

  /** 배우자 카드 결제분: 배우자 연말정산 카드 공제에서 뺐는지 한꺼번에 표시 */
  @PutMapping("/expenses/spouse-excluded")
  @Transactional
  int setSpouseExcluded(@RequestBody SpouseExcluded r) {
    guard.write(Permission.BILLING_WRITE);
    if (r.ids() == null || r.ids().isEmpty()) {
      return 0;
    }
    return jdbc.sql("update expense set spouse_excluded = ? where id = any(?)")
        .params(r.excluded(), r.ids().toArray(UUID[]::new))
        .update();
  }

  // ---------------------------------------------------------------------
  // 증빙 파일
  // ---------------------------------------------------------------------
  @PostMapping(value = "/expenses/{id}/files", consumes = "multipart/form-data")
  @Transactional
  Expense upload(@PathVariable UUID id, @RequestPart("files") List<MultipartFile> files) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    find(id);
    if (files == null || files.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "올릴 파일을 고르세요.");
    }
    if (files.size() > 10) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "한 번에 10개까지 올릴 수 있습니다.");
    }
    for (MultipartFile f : files) {
      String type = contentType(f);
      jdbc.sql(
              """
              insert into expense_file (tenant_id, expense_id, file_name, content_type, size_bytes, data, created_by)
              values (?, ?, ?, ?, ?, ?, ?)
              """)
          .params(
              user.tenantId(),
              id,
              f.getOriginalFilename() == null ? "file" : f.getOriginalFilename(),
              type,
              f.getSize(),
              bytes(f),
              user.memberId())
          .update();
    }
    return find(id);
  }

  @GetMapping("/expense-files/{fileId}")
  @Transactional(readOnly = true)
  ResponseEntity<byte[]> file(@PathVariable UUID fileId) {
    guard.read(Permission.BILLING_READ);
    StoredFile f =
        jdbc.sql("select file_name, content_type, data from expense_file where id = ?")
            .param(fileId)
            .query((rs, i) -> new StoredFile(rs.getString(1), rs.getString(2), rs.getBytes(3)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "증빙 파일을 찾을 수 없습니다."));
    boolean inline =
        f.contentType().startsWith("image/") || f.contentType().equals("application/pdf");
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(f.contentType()))
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CACHE_CONTROL, "private, max-age=300")
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(f.fileName(), StandardCharsets.UTF_8)
                .build()
                .toString())
        .body(f.data());
  }

  @DeleteMapping("/expense-files/{fileId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteFile(@PathVariable UUID fileId) {
    guard.write(Permission.BILLING_WRITE);
    LocalDate spentOn =
        jdbc.sql(
                "select e.spent_on from expense_file f join expense e on e.id = f.expense_id where f.id = ?")
            .param(fileId)
            .query(LocalDate.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "증빙 파일을 찾을 수 없습니다."));
    accounting.requireOpen(spentOn);
    jdbc.sql("delete from expense_file where id = ?").param(fileId).update();
  }

  // ---------------------------------------------------------------------
  // 카드 내역 가져오기
  // ---------------------------------------------------------------------
  /** 가맹점 → 계정과목 학습 목록 (가져오기 화면의 자동 분류에 쓴다) */
  @GetMapping("/expense-rules")
  @Transactional(readOnly = true)
  List<Rule> rules() {
    guard.read(Permission.BILLING_READ);
    return jdbc.sql("select merchant_key, account from expense_merchant_rule order by merchant_key")
        .query((rs, i) -> new Rule(rs.getString(1), rs.getString(2)))
        .list();
  }

  /** 고른 카드 내역을 한꺼번에 등록. 같은 가져오기 키는 건너뛴다(다시 올려도 중복 없음) */
  @PostMapping("/expenses/import")
  @Transactional
  ImportResult importRows(@Valid @RequestBody ImportRequest r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    int created = 0;
    for (ImportRow row : r.rows()) {
      Accounting.validateCodes(row.account(), row.payMethod(), row.proofType());
      accounting.requireOpen(row.spentOn());
      created +=
          jdbc.sql(
                  """
                  insert into expense (tenant_id, spent_on, amount, merchant, account, pay_method, proof_type,
                                       memo, source, import_key, created_by)
                  values (?, ?, ?, ?, ?, ?, ?, ?, 'IMPORT', ?, ?)
                  on conflict (tenant_id, import_key) where import_key is not null do nothing
                  """)
              .params(
                  user.tenantId(),
                  row.spentOn(),
                  row.amount(),
                  row.merchant().strip(),
                  row.account(),
                  row.payMethod(),
                  row.proofType(),
                  blank(row.memo()),
                  blank(row.importKey()),
                  user.memberId())
              .update();
      if (r.learn()) {
        jdbc.sql(
                """
                insert into expense_merchant_rule (tenant_id, merchant_key, account) values (?, ?, ?)
                on conflict (tenant_id, merchant_key) do update set account = excluded.account
                """)
            .params(user.tenantId(), merchantKey(row.merchant()), row.account())
            .update();
      }
    }
    return new ImportResult(created, r.rows().size() - created);
  }

  /** 가맹점 비교용 키: 공백·괄호 지점명 제거, 소문자 */
  static String merchantKey(String merchant) {
    String m = merchant.toLowerCase(Locale.ROOT).replaceAll("\\(.*?\\)", "").replaceAll("\\s+", "");
    return m.length() > 40 ? m.substring(0, 40) : m;
  }

  private static String contentType(MultipartFile file) {
    String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
    int dot = name.lastIndexOf('.');
    String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    String type = FILE_TYPES.get(ext);
    if (type == null) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "증빙은 사진(jpg·png·webp·heic)이나 PDF 파일만 올릴 수 있습니다.");
    }
    if (file.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "빈 파일입니다.");
    }
    if (file.getSize() > MAX_FILE_BYTES) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "파일은 10MB 이하만 올릴 수 있습니다.");
    }
    return type;
  }

  private static byte[] bytes(MultipartFile file) {
    try {
      return file.getBytes();
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
