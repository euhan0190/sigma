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
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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

/**
 * 회계 관리 > 고정자산·감가상각, 연간 합계표, 기준값·연도 마감.
 *
 * <p>연간 합계표는 5월 종합소득세 신고 때 간편장부·필요경비 명세에 옮겨 적을 계정과목별 합계다. 세액은 계산하지 않는다.
 */
@RestController
@RequestMapping("/api/v1/academy")
class AccountingController {

  static final Set<String> ASSET_CATEGORIES =
      Set.of("EQUIPMENT", "INTERIOR", "SIGN", "VEHICLE", "OTHER");

  record Asset(
      UUID id,
      String name,
      String category,
      LocalDate acquiredOn,
      long cost,
      int usefulYears,
      String proofType,
      LocalDate disposedOn,
      String memo,
      Accounting.YearDep thisYear,
      List<Accounting.YearDep> schedule) {}

  record AssetSave(
      @NotBlank(message = "자산 이름을 입력하세요") @Size(max = 100) String name,
      @NotBlank String category,
      @NotNull(message = "취득일을 입력하세요") LocalDate acquiredOn,
      @NotNull @Positive(message = "취득가액은 0보다 커야 합니다") Long cost,
      @NotNull @Min(1) @Max(40) Integer usefulYears,
      @NotBlank String proofType,
      LocalDate disposedOn,
      @Size(max = 500) String memo) {}

  record SettingSave(
      @NotNull @PositiveOrZero Long proofThreshold,
      @NotNull @PositiveOrZero Long eventGiftLimit,
      @NotNull @PositiveOrZero Long assetThreshold,
      @NotNull @PositiveOrZero Long entertainmentBase,
      @NotNull @Min(0) @Max(10000) Integer entertainmentRateBp) {}

  record YearClose(int year, boolean closed) {}

  record AccountTotal(String account, String label, int count, long amount, long deductible) {}

  record MonthRow(int month, long income, long expense) {}

  record FlagCount(String flag, int count, long amount) {}

  record Entertainment(long used, long limit, int months) {}

  record Summary(
      int year,
      boolean closed,
      long income,
      long expenseAmount,
      long expenseDeductible,
      long depreciation,
      long disposalLoss,
      long totalDeductible,
      List<AccountTotal> accounts,
      List<MonthRow> months,
      List<FlagCount> flags,
      Entertainment entertainment,
      List<Integer> years) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final Accounting accounting;
  private final ExpenseController expenses;

  AccountingController(
      DataSource dataSource, AccessGuard guard, Accounting accounting, ExpenseController expenses) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.accounting = accounting;
    this.expenses = expenses;
  }

  // ---------------------------------------------------------------------
  // 고정자산
  // ---------------------------------------------------------------------
  @GetMapping("/fixed-assets")
  @Transactional(readOnly = true)
  List<Asset> assets(@RequestParam(required = false) Integer year) {
    guard.read(Permission.BILLING_READ);
    return assetList(year == null ? LocalDate.now(Accounting.KST).getYear() : year, null);
  }

  private List<Asset> assetList(int year, UUID id) {
    return jdbc.sql(
            """
            select id, name, category, acquired_on, cost, useful_years, proof_type, disposed_on, memo
              from fixed_asset where (cast(? as uuid) is null or id = ?)
             order by acquired_on desc, created_at desc
            """)
        .params(id, id)
        .query(
            (rs, i) -> {
              LocalDate acquired = rs.getObject(4, LocalDate.class);
              LocalDate disposed = rs.getObject(8, LocalDate.class);
              long cost = rs.getLong(5);
              int years = rs.getInt(6);
              return new Asset(
                  rs.getObject(1, UUID.class),
                  rs.getString(2),
                  rs.getString(3),
                  acquired,
                  cost,
                  years,
                  rs.getString(7),
                  disposed,
                  rs.getString(9),
                  Accounting.yearDep(cost, years, acquired, disposed, year),
                  Accounting.schedule(cost, years, acquired, disposed));
            })
        .list();
  }

  @PostMapping("/fixed-assets")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Asset createAsset(@Valid @RequestBody AssetSave r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    validate(r);
    accounting.requireOpen(r.acquiredOn(), r.disposedOn());
    UUID id =
        jdbc.sql(
                """
                insert into fixed_asset (tenant_id, name, category, acquired_on, cost, useful_years, proof_type, disposed_on, memo)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                user.tenantId(),
                r.name().strip(),
                r.category(),
                r.acquiredOn(),
                r.cost(),
                r.usefulYears(),
                r.proofType(),
                r.disposedOn(),
                blank(r.memo()))
            .query(UUID.class)
            .single();
    return findAsset(id);
  }

  @PutMapping("/fixed-assets/{id}")
  @Transactional
  Asset updateAsset(@PathVariable UUID id, @Valid @RequestBody AssetSave r) {
    guard.write(Permission.BILLING_WRITE);
    validate(r);
    Asset old = findAsset(id);
    accounting.requireOpen(old.acquiredOn(), r.acquiredOn(), old.disposedOn(), r.disposedOn());
    jdbc.sql(
            """
            update fixed_asset set name = ?, category = ?, acquired_on = ?, cost = ?, useful_years = ?,
                   proof_type = ?, disposed_on = ?, memo = ? where id = ?
            """)
        .params(
            r.name().strip(),
            r.category(),
            r.acquiredOn(),
            r.cost(),
            r.usefulYears(),
            r.proofType(),
            r.disposedOn(),
            blank(r.memo()),
            id)
        .update();
    return findAsset(id);
  }

  @DeleteMapping("/fixed-assets/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteAsset(@PathVariable UUID id) {
    guard.write(Permission.BILLING_WRITE);
    accounting.requireOpen(findAsset(id).acquiredOn());
    jdbc.sql("delete from fixed_asset where id = ?").param(id).update();
  }

  private void validate(AssetSave r) {
    if (!ASSET_CATEGORIES.contains(r.category())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "자산 종류를 선택하세요.");
    }
    if (!Accounting.PROOF_TYPES.contains(r.proofType()) || "EVENT_NOTICE".equals(r.proofType())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "증빙 종류를 선택하세요.");
    }
    if (r.disposedOn() != null && r.disposedOn().isBefore(r.acquiredOn())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "폐기일은 취득일 이후여야 합니다.");
    }
  }

  private Asset findAsset(UUID id) {
    return assetList(LocalDate.now(Accounting.KST).getYear(), id).stream()
        .findFirst()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "고정자산을 찾을 수 없습니다."));
  }

  // ---------------------------------------------------------------------
  // 연간 합계표
  // ---------------------------------------------------------------------
  /**
   * @param months 접대비 기본 한도를 나눌 영업 개월 수 (개업 첫해 등). 기본 12
   */
  @GetMapping("/accounting/summary")
  @Transactional(readOnly = true)
  Summary summary(@RequestParam int year, @RequestParam(required = false) Integer months) {
    guard.read(Permission.BILLING_READ);
    int m = months == null ? 12 : Math.max(1, Math.min(12, months));
    Accounting.Setting s = accounting.setting();

    // 수입: 수강료 결제(환불 차감), 결제일 기준
    long[] monthIncome = new long[13];
    jdbc.sql(
            """
            select extract(month from paid_at at time zone 'Asia/Seoul')::int, sum(amount - refunded_amount)
              from tuition_payment
             where status in ('PAID','PARTIALLY_REFUNDED','REFUNDED') and paid_at is not null
               and extract(year from paid_at at time zone 'Asia/Seoul') = ?
             group by 1
            """)
        .param(year)
        .query(
            (rs, i) -> {
              monthIncome[rs.getInt(1)] = rs.getLong(2);
              return null;
            })
        .list();
    long income = 0;
    for (long v : monthIncome) {
      income += v;
    }

    List<ExpenseController.Expense> list =
        expenses.query(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), null);
    Map<String, long[]> byAccount = new LinkedHashMap<>();
    for (String code : Accounting.ACCOUNTS.keySet()) {
      byAccount.put(code, new long[3]);
    }
    Map<String, long[]> byFlag = new LinkedHashMap<>();
    long[] monthExpense = new long[13];
    long amount = 0;
    long deductible = 0;
    long entUsed = 0;
    for (ExpenseController.Expense e : list) {
      long[] a = byAccount.computeIfAbsent(e.account(), k -> new long[3]);
      a[0]++;
      a[1] += e.amount();
      a[2] += e.deductible();
      amount += e.amount();
      deductible += e.deductible();
      monthExpense[e.spentOn().getMonthValue()] += e.deductible();
      if (Accounting.ENTERTAINMENT_ACCOUNTS.contains(e.account())) {
        entUsed += e.deductible();
      }
      for (String f : e.flags()) {
        long[] c = byFlag.computeIfAbsent(f, k -> new long[2]);
        c[0]++;
        c[1] += e.amount();
      }
    }

    long dep = 0;
    long loss = 0;
    for (Asset a : assetList(year, null)) {
      dep += a.thisYear().depreciation();
      loss += a.thisYear().disposalLoss();
    }
    long[] depAcc = {dep + loss};
    // 감가상각비는 월별 손익에 12개월로 나눠 보인다
    for (int i = 1; i <= 12; i++) {
      monthExpense[i] += depAcc[0] / 12 + (i == 12 ? depAcc[0] % 12 : 0);
    }

    List<AccountTotal> accounts = new ArrayList<>();
    byAccount.forEach(
        (code, v) ->
            accounts.add(
                new AccountTotal(code, Accounting.accountLabel(code), (int) v[0], v[1], v[2])));
    List<MonthRow> monthRows = new ArrayList<>();
    for (int i = 1; i <= 12; i++) {
      monthRows.add(new MonthRow(i, monthIncome[i], monthExpense[i]));
    }
    List<FlagCount> flags = new ArrayList<>();
    byFlag.forEach((f, v) -> flags.add(new FlagCount(f, (int) v[0], v[1])));

    long entLimit = s.entertainmentBase() * m / 12 + income * s.entertainmentRateBp() / 10_000;

    Set<Integer> years = new TreeSet<>();
    years.add(LocalDate.now(Accounting.KST).getYear());
    years.add(year);
    jdbc.sql("select distinct extract(year from spent_on)::int from expense")
        .query(Integer.class)
        .list()
        .forEach(years::add);

    return new Summary(
        year,
        s.closedYears().contains(year),
        income,
        amount,
        deductible,
        dep,
        loss,
        deductible + dep + loss,
        accounts,
        monthRows,
        flags,
        new Entertainment(entUsed, entLimit, m),
        new ArrayList<>(years).reversed());
  }

  // ---------------------------------------------------------------------
  // 기준값·연도 마감
  // ---------------------------------------------------------------------
  @GetMapping("/accounting/settings")
  @Transactional(readOnly = true)
  Accounting.Setting setting() {
    guard.read(Permission.BILLING_READ);
    return accounting.setting();
  }

  @PutMapping("/accounting/settings")
  @Transactional
  Accounting.Setting saveSetting(@Valid @RequestBody SettingSave r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    jdbc.sql(
            """
            insert into accounting_setting (tenant_id, proof_threshold, event_gift_limit, asset_threshold,
                                            entertainment_base, entertainment_rate_bp)
            values (?, ?, ?, ?, ?, ?)
            on conflict (tenant_id) do update set proof_threshold = excluded.proof_threshold,
                   event_gift_limit = excluded.event_gift_limit, asset_threshold = excluded.asset_threshold,
                   entertainment_base = excluded.entertainment_base,
                   entertainment_rate_bp = excluded.entertainment_rate_bp
            """)
        .params(
            user.tenantId(),
            r.proofThreshold(),
            r.eventGiftLimit(),
            r.assetThreshold(),
            r.entertainmentBase(),
            r.entertainmentRateBp())
        .update();
    return accounting.setting();
  }

  /** 신고를 마친 연도 잠금·풀기 */
  @PutMapping("/accounting/settings/closed-years")
  @Transactional
  Accounting.Setting closeYear(@RequestBody YearClose r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    jdbc.sql(
            """
            insert into accounting_setting (tenant_id, closed_years) values (?, case when ? then array[?::int] else '{}'::int[] end)
            on conflict (tenant_id) do update set closed_years =
              case when ? then (select array_agg(distinct y order by y) from unnest(accounting_setting.closed_years || ?::int) y)
                   else array_remove(accounting_setting.closed_years, ?::int) end
            """)
        .params(user.tenantId(), r.closed(), r.year(), r.closed(), r.year(), r.year())
        .update();
    return accounting.setting();
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
