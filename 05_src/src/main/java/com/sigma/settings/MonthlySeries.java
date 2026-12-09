package com.sigma.settings;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 최근 N개월 월별 추이 (통계·대시보드). 학원 트랜잭션 안에서 부른다. 월은 YYYY-MM, 오래된 달부터. */
@Component
class MonthlySeries {

  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 청구액(취소 제외 청구서 합계)·수납액(그 달 결제 합계) */
  record MonthlySales(String month, long billed, long paid) {}

  /** 월말 재원생, 그 달 등록·퇴원 */
  record MonthlyStudents(String month, int enrolled, int joined, int left) {}

  private final JdbcClient jdbc;

  MonthlySeries(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  List<MonthlySales> sales(int months) {
    List<MonthlySales> out = new ArrayList<>();
    YearMonth now = YearMonth.now(KST);
    for (int i = months - 1; i >= 0; i--) {
      YearMonth ym = now.minusMonths(i);
      LocalDate first = ym.atDay(1);
      LocalDate last = ym.atEndOfMonth();
      Map<String, Object> s =
          jdbc.sql(
                  """
                  select coalesce(sum(total_amount), 0) as billed,
                         coalesce((select sum(p.amount) from tuition_payment p
                                    where p.status in ('PAID', 'PARTIALLY_REFUNDED')
                                      and (p.paid_at at time zone 'Asia/Seoul')::date between ? and ?), 0) as paid
                    from invoice where status <> 'CANCELED'
                     and coalesce(billing_month, (issued_at at time zone 'Asia/Seoul')::date) between ? and ?
                  """)
              .params(first, last, first, last)
              .query()
              .singleRow();
      out.add(
          new MonthlySales(
              ym.toString(),
              ((Number) s.get("billed")).longValue(),
              ((Number) s.get("paid")).longValue()));
    }
    return out;
  }

  List<MonthlyStudents> students(int months) {
    List<MonthlyStudents> out = new ArrayList<>();
    YearMonth now = YearMonth.now(KST);
    for (int i = months - 1; i >= 0; i--) {
      YearMonth ym = now.minusMonths(i);
      LocalDate first = ym.atDay(1);
      LocalDate last = ym.atEndOfMonth();
      Map<String, Object> st =
          jdbc.sql(
                  """
                  select count(*) filter (where enrolled_on <= ? and (withdrawn_on is null or withdrawn_on > ?) and status <> 'PAUSED') as enrolled,
                         count(*) filter (where enrolled_on between ? and ?) as joined,
                         count(*) filter (where withdrawn_on between ? and ?) as left_count
                    from student
                  """)
              .params(last, last, first, last, first, last)
              .query()
              .singleRow();
      out.add(
          new MonthlyStudents(
              ym.toString(),
              ((Number) st.get("enrolled")).intValue(),
              ((Number) st.get("joined")).intValue(),
              ((Number) st.get("left_count")).intValue()));
    }
    return out;
  }
}
