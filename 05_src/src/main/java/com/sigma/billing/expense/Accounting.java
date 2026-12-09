package com.sigma.billing.expense;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 회계 관리 공통: 계정과목, 세법 기준값(설정), 지출별 확인 사항, 감가상각 계산.
 *
 * <p>국세청 일반 기준을 장부 정리에 맞게 옮긴 것이다. 세액을 확정하지 않으며, 기준값은 accounting_setting에서 바꾼다. 호출하는 쪽의 트랜잭션 안에서
 * 실행해야 RLS가 적용된다.
 */
@Component
class Accounting {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 계정과목 (코드 → 이름). 간편장부 필요경비 항목에 맞춰 고정한다 — 자유 입력은 합계가 흩어진다 */
  static final Map<String, String> ACCOUNTS = new LinkedHashMap<>();

  static {
    ACCOUNTS.put("RENT", "임차료·관리비");
    ACCOUNTS.put("UTILITY", "수도광열비");
    ACCOUNTS.put("COMMUNICATION", "통신비");
    ACCOUNTS.put("BOOKS", "교재·도서비");
    ACCOUNTS.put("SUPPLIES", "소모품비");
    ACCOUNTS.put("EQUIPMENT", "비품(소액)");
    ACCOUNTS.put("RENTAL", "렌탈·구독료");
    ACCOUNTS.put("ADVERTISING", "광고선전비");
    ACCOUNTS.put("SALARY", "인건비");
    ACCOUNTS.put("SOCIAL_INSURANCE", "4대보험(사업주 부담)");
    ACCOUNTS.put("HEALTH_INSURANCE", "본인 건강보험료");
    ACCOUNTS.put("INSURANCE", "보험료");
    ACCOUNTS.put("STUDENT_WELFARE", "원생 간식·행사비");
    ACCOUNTS.put("TRAINING", "교육·연수비");
    ACCOUNTS.put("ENTERTAINMENT", "접대비(기업업무추진비)");
    ACCOUNTS.put("EVENT_GIFT", "경조사비");
    ACCOUNTS.put("FEE", "지급수수료");
    ACCOUNTS.put("INTEREST", "이자비용");
    ACCOUNTS.put("TAX_DUES", "세금과공과");
    ACCOUNTS.put("VEHICLE", "차량유지비");
    ACCOUNTS.put("REPAIR", "수선비");
    ACCOUNTS.put("OTHER", "기타");
  }

  static final Set<String> PAY_METHODS =
      Set.of("OWN_CARD", "SPOUSE_CARD", "TRANSFER", "CASH", "OTHER");
  static final Set<String> PROOF_TYPES =
      Set.of(
          "CARD",
          "CASH_RECEIPT",
          "TAX_INVOICE",
          "INVOICE",
          "SIMPLE_RECEIPT",
          "EVENT_NOTICE",
          "OTHER_DOC",
          "NONE");

  /** 적격증빙: 세금계산서·계산서·신용(체크)카드 전표·지출증빙용 현금영수증 */
  static final Set<String> QUALIFIED = Set.of("CARD", "CASH_RECEIPT", "TAX_INVOICE", "INVOICE");

  /** 접대비 한도에 들어가는 계정 (학부모·거래처 경조사비는 접대비) */
  static final Set<String> ENTERTAINMENT_ACCOUNTS = Set.of("ENTERTAINMENT", "EVENT_GIFT");

  record Setting(
      long proofThreshold,
      long eventGiftLimit,
      long assetThreshold,
      long entertainmentBase,
      int entertainmentRateBp,
      List<Integer> closedYears) {}

  private final JdbcClient jdbc;

  Accounting(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  Setting setting() {
    return jdbc.sql(
            """
            select proof_threshold, event_gift_limit, asset_threshold, entertainment_base,
                   entertainment_rate_bp, closed_years from accounting_setting
            """)
        .query(
            (rs, i) -> {
              Integer[] years = (Integer[]) rs.getArray(6).getArray();
              return new Setting(
                  rs.getLong(1),
                  rs.getLong(2),
                  rs.getLong(3),
                  rs.getLong(4),
                  rs.getInt(5),
                  List.of(years));
            })
        .optional()
        .orElse(new Setting(30_000, 200_000, 1_000_000, 36_000_000, 30, List.of()));
  }

  /** 신고를 마쳐 잠근 연도의 지출은 고칠 수 없다 */
  void requireOpen(LocalDate... dates) {
    List<Integer> closed = setting().closedYears();
    for (LocalDate d : dates) {
      if (d != null && closed.contains(d.getYear())) {
        throw new BusinessException(
            ErrorCode.INVALID_STATE,
            d.getYear() + "년은 마감한 연도라 고칠 수 없습니다. 연간 합계표 > 기준·마감에서 마감을 풀고 고치세요.");
      }
    }
  }

  static void validateCodes(String account, String payMethod, String proofType) {
    if (!ACCOUNTS.containsKey(account)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "계정과목을 선택하세요.");
    }
    if (!PAY_METHODS.contains(payMethod)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "결제수단을 선택하세요.");
    }
    if (!PROOF_TYPES.contains(proofType)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "증빙 종류를 선택하세요.");
    }
  }

  /**
   * 지출 한 건의 확인 사항.
   *
   * <ul>
   *   <li>NOT_DEDUCTIBLE: 경비로 인정되지 않을 가능성이 큼 (접대비 3만 원 초과 적격증빙 없음, 경조사비 한도 초과)
   *   <li>PENALTY: 3만 원 초과인데 적격증빙 없음 — 경비는 되지만 2% 증빙불비가산세 (소규모사업자 면제)
   *   <li>EVENT_NO_NOTICE: 경조사비인데 청첩장·부고 증빙이 없음
   *   <li>ASSET: 100만 원 초과 비품 — 고정자산으로 등록해 감가상각
   *   <li>SPOUSE: 배우자 카드 — 배우자 연말정산 카드 공제에서 빼야 함 (이중공제 방지)
   *   <li>ENT_SPOUSE: 접대비를 본인 명의가 아닌 카드로 결제
   *   <li>NO_FILE: 홈택스에 자동으로 남지 않는 증빙인데 파일이 없음
   *   <li>RATIO: 사업 사용 비율로 일부만 경비
   * </ul>
   */
  static List<String> flags(
      Setting s,
      String account,
      long amount,
      String payMethod,
      String proofType,
      int ratio,
      boolean spouseExcluded,
      int fileCount) {
    List<String> f = new ArrayList<>();
    boolean qualified = QUALIFIED.contains(proofType);
    if ("EVENT_GIFT".equals(account)) {
      if (!qualified && amount > s.eventGiftLimit()) {
        f.add("NOT_DEDUCTIBLE");
      }
      if (!qualified && !"EVENT_NOTICE".equals(proofType)) {
        f.add("EVENT_NO_NOTICE");
      }
    } else if (!qualified && amount > s.proofThreshold()) {
      f.add("ENTERTAINMENT".equals(account) ? "NOT_DEDUCTIBLE" : "PENALTY");
    }
    if ("EQUIPMENT".equals(account) && amount > s.assetThreshold()) {
      f.add("ASSET");
    }
    if ("SPOUSE_CARD".equals(payMethod)) {
      if (!spouseExcluded) {
        f.add("SPOUSE");
      }
      if (ENTERTAINMENT_ACCOUNTS.contains(account)) {
        f.add("ENT_SPOUSE");
      }
    }
    boolean autoKept =
        ("OWN_CARD".equals(payMethod) && "CARD".equals(proofType))
            || "CASH_RECEIPT".equals(proofType)
            || "TAX_INVOICE".equals(proofType)
            || "INVOICE".equals(proofType);
    if (fileCount == 0 && !autoKept) {
      f.add("NO_FILE");
    }
    if (ratio < 100) {
      f.add("RATIO");
    }
    return f;
  }

  /** 경비로 넣을 금액: 사업 사용 비율만큼, 불인정 가능성이 큰 건은 0 */
  static long deductible(long amount, int ratio, List<String> flags) {
    if (flags.contains("NOT_DEDUCTIBLE")) {
      return 0;
    }
    return amount * ratio / 100;
  }

  // ---------------------------------------------------------------------
  // 감가상각 (정액법, 취득 월부터 월할, 잔존가액 0)
  // ---------------------------------------------------------------------
  record YearDep(
      int year, long depreciation, long disposalLoss, long accumulated, long bookValue) {}

  /** 해당 월(취득 월 = 0번째)까지의 누적 상각액. 마지막 달에 끝전을 맞춘다 */
  private static long accumulatedThrough(long cost, int totalMonths, int monthIndex) {
    if (monthIndex < 0) {
      return 0;
    }
    int m = Math.min(monthIndex + 1, totalMonths);
    return cost * m / totalMonths;
  }

  private static int monthIndex(LocalDate acquired, YearMonth ym) {
    YearMonth a = YearMonth.from(acquired);
    return (ym.getYear() - a.getYear()) * 12 + ym.getMonthValue() - a.getMonthValue();
  }

  /** 한 해의 상각비. 폐기·철거한 해에는 남은 장부가액을 처분손실로 그해 비용에 넣는다 */
  static YearDep yearDep(long cost, int years, LocalDate acquired, LocalDate disposed, int year) {
    int total = years * 12;
    YearMonth end = YearMonth.of(year, 12);
    YearMonth startPrev = YearMonth.of(year - 1, 12);
    if (disposed != null && disposed.getYear() < year) {
      return new YearDep(year, 0, 0, cost, 0);
    }
    if (acquired.getYear() > year) {
      return new YearDep(year, 0, 0, 0, cost);
    }
    YearMonth last =
        disposed != null && disposed.getYear() == year ? YearMonth.from(disposed) : end;
    long before = accumulatedThrough(cost, total, monthIndex(acquired, startPrev));
    long through = accumulatedThrough(cost, total, monthIndex(acquired, last));
    long dep = through - before;
    long loss = 0;
    if (disposed != null && disposed.getYear() == year) {
      loss = cost - through;
      through = cost;
    }
    return new YearDep(year, dep, loss, through, cost - through);
  }

  static List<YearDep> schedule(long cost, int years, LocalDate acquired, LocalDate disposed) {
    List<YearDep> list = new ArrayList<>();
    int lastYear =
        disposed != null
            ? disposed.getYear()
            : YearMonth.from(acquired).plusMonths((long) years * 12 - 1).getYear();
    for (int y = acquired.getYear(); y <= lastYear; y++) {
      list.add(yearDep(cost, years, acquired, disposed, y));
    }
    return list;
  }

  static String accountLabel(String code) {
    return ACCOUNTS.getOrDefault(code, code);
  }
}
