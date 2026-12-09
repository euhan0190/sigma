package com.sigma.settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 요금제와 기능(plan, plan_feature)을 화면 형태로 읽는다. 요금제 테이블은 학원에 속하지 않아 RLS 대상이 아니다.
 *
 * <p>운영 콘솔(platform 모듈)도 같은 형태로 쓴다. 가입 학원 수(subscribers)는 호출하는 쪽이 채운다.
 */
@Component
public class PlanCatalog {

  /** 기능 코드 → 화면 이름 (표시 순서) */
  public static final Map<String, String> FEATURE_LABEL = new LinkedHashMap<>();

  static {
    FEATURE_LABEL.put("STUDENT_LIMIT", "재원생");
    FEATURE_LABEL.put("STAFF_LIMIT", "직원 계정");
    FEATURE_LABEL.put("CONSULTATION", "상담·입학 관리");
    FEATURE_LABEL.put("LEARNING", "학습 관리");
    FEATURE_LABEL.put("CHECKIN", "등하원 체크");
    FEATURE_LABEL.put("PAYROLL", "근무·급여");
    FEATURE_LABEL.put("MULTI_BRANCH", "다지점");
  }

  public record Feature(String code, String label, boolean enabled, Integer limit) {}

  public record Plan(
      UUID id,
      String code,
      String name,
      long monthlyPrice,
      long yearlyPrice,
      List<Feature> features,
      int subscribers) {

    public Integer limit(String code) {
      return features.stream()
          .filter(f -> f.code().equals(code))
          .findFirst()
          .map(Feature::limit)
          .orElse(null);
    }
  }

  private final JdbcClient jdbc;

  PlanCatalog(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  /** 공개 중인 요금제 (정렬 순서대로) */
  public List<Plan> plans() {
    Map<UUID, List<Feature>> features = new LinkedHashMap<>();
    jdbc.sql("select plan_id, feature_code, enabled, limit_value from plan_feature")
        .query()
        .listOfRows()
        .forEach(
            row ->
                features
                    .computeIfAbsent((UUID) row.get("plan_id"), k -> new ArrayList<>())
                    .add(
                        new Feature(
                            (String) row.get("feature_code"),
                            FEATURE_LABEL.getOrDefault(
                                (String) row.get("feature_code"), (String) row.get("feature_code")),
                            (Boolean) row.get("enabled"),
                            (Integer) row.get("limit_value"))));
    List<String> order = new ArrayList<>(FEATURE_LABEL.keySet());
    return jdbc.sql(
            "select id, code, name, monthly_price, yearly_price from plan where status = 'ACTIVE' order by sort_order")
        .query(
            (rs, i) -> {
              UUID id = rs.getObject("id", UUID.class);
              List<Feature> f = new ArrayList<>(features.getOrDefault(id, List.of()));
              f.sort(
                  (a, b) ->
                      Integer.compare(
                          order.indexOf(a.code()) < 0 ? 99 : order.indexOf(a.code()),
                          order.indexOf(b.code()) < 0 ? 99 : order.indexOf(b.code())));
              return new Plan(
                  id,
                  rs.getString("code"),
                  rs.getString("name"),
                  rs.getLong("monthly_price"),
                  rs.getLong("yearly_price"),
                  f,
                  0);
            })
        .list();
  }
}
