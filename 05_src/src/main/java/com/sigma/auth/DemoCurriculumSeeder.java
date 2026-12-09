package com.sigma.auth;

import com.sigma.shared.db.PlatformDb;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 로컬 데모 학원의 수학 과목에 학년별 교과과정 단원(2022 개정 교육과정 단원명 기준)을 넣는다 ({@code
 * sigma.bootstrap.demo.enabled=true}일 때만).
 *
 * <p>수학 과목에 단원이 하나도 없을 때만 넣으므로 이미 데모 데이터가 있는 DB에서도 한 번만 실행된다.
 */
@Component
@Order(120) // 데모 수업 데이터(DemoAcademySeeder, 과목 생성) 다음
class DemoCurriculumSeeder implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(DemoCurriculumSeeder.class);

  /** 학년 → 단원 (이름, 학습 내용) */
  static final Map<String, List<String[]>> MATH = new LinkedHashMap<>();

  static {
    MATH.put(
        "초1",
        List.of(
            u("9까지의 수", "수 세기, 수의 순서, 크기 비교"),
            u("여러 가지 모양", "□, △, ○ 모양 찾기"),
            u("덧셈과 뺄셈(1)", "모으기와 가르기, 한 자리 수의 덧셈과 뺄셈"),
            u("비교하기", "길이·무게·넓이·들이 비교"),
            u("50까지의 수", "10개씩 묶음과 낱개"),
            u("100까지의 수", "몇십, 수의 순서, 짝수와 홀수"),
            u("시계 보기와 규칙 찾기", "몇 시, 몇 시 30분, 규칙 찾기")));
    MATH.put(
        "초2",
        List.of(
            u("세 자리 수", "백, 몇백, 자릿값"),
            u("여러 가지 도형", "삼각형, 사각형, 원, 쌓기나무"),
            u("덧셈과 뺄셈", "받아올림·받아내림이 있는 두 자리 수 계산"),
            u("길이 재기", "cm, 자로 재기, 어림하기"),
            u("분류하기", "기준에 따라 분류하고 세기"),
            u("곱셈과 곱셈구구", "몇의 몇 배, 2~9단 곱셈구구"),
            u("시각과 시간", "몇 시 몇 분, 1시간, 하루, 달력"),
            u("표와 그래프", "표와 그래프로 나타내기")));
    MATH.put(
        "초3",
        List.of(
            u("덧셈과 뺄셈", "세 자리 수의 덧셈과 뺄셈"),
            u("평면도형", "선분·반직선·직선, 각, 직각삼각형, 직사각형, 정사각형"),
            u("나눗셈", "똑같이 나누기, 곱셈과 나눗셈의 관계"),
            u("곱셈", "(두 자리 수)×(한 자리 수), (두 자리 수)×(두 자리 수)"),
            u("길이와 시간", "mm, km, 초, 시간의 덧셈과 뺄셈"),
            u("분수와 소수", "분수, 단위분수, 소수 한 자리"),
            u("원", "원의 중심·반지름·지름"),
            u("들이와 무게", "L, mL, kg, g")));
    MATH.put(
        "초4",
        List.of(
            u("큰 수", "만, 억, 조, 자릿값과 크기 비교"),
            u("각도", "각의 크기, 삼각형·사각형의 각의 합"),
            u("곱셈과 나눗셈", "(세 자리 수)×(두 자리 수), (세 자리 수)÷(두 자리 수)"),
            u("평면도형의 이동", "밀기, 뒤집기, 돌리기"),
            u("막대그래프", "막대그래프 읽고 나타내기"),
            u("규칙 찾기", "수·계산식의 배열에서 규칙"),
            u("분수의 덧셈과 뺄셈", "분모가 같은 분수의 덧셈과 뺄셈"),
            u("삼각형과 사각형", "이등변·정삼각형, 수직과 평행, 사다리꼴·평행사변형·마름모")));
    MATH.put(
        "초5",
        List.of(
            u("자연수의 혼합 계산", "덧셈·뺄셈·곱셈·나눗셈과 괄호의 계산 순서"),
            u("약수와 배수", "최대공약수, 최소공배수"),
            u("규칙과 대응", "두 양 사이의 대응 관계를 식으로 나타내기"),
            u("약분과 통분", "크기가 같은 분수, 분수의 크기 비교"),
            u("분수의 덧셈과 뺄셈", "분모가 다른 분수의 계산"),
            u("다각형의 둘레와 넓이", "직사각형·평행사변형·삼각형·사다리꼴·마름모의 넓이"),
            u("수의 범위와 어림하기", "이상·이하·초과·미만, 올림·버림·반올림"),
            u("분수·소수의 곱셈", "분수의 곱셈, 소수의 곱셈")));
    MATH.put(
        "초6",
        List.of(
            u("분수의 나눗셈", "(분수)÷(자연수), (분수)÷(분수)"),
            u("각기둥과 각뿔", "구성 요소와 전개도"),
            u("소수의 나눗셈", "(소수)÷(자연수), (소수)÷(소수)"),
            u("비와 비율", "비, 비율, 백분율"),
            u("여러 가지 그래프", "띠그래프, 원그래프"),
            u("직육면체의 부피와 겉넓이", "cm³, m³, 겉넓이"),
            u("비례식과 비례배분", "비의 성질, 비례식, 비례배분"),
            u("원의 넓이", "원주율, 원의 넓이")));
    MATH.put(
        "중1",
        List.of(
            u("소인수분해", "거듭제곱, 소인수분해, 최대공약수와 최소공배수"),
            u("정수와 유리수", "정수와 유리수의 대소 관계와 사칙계산"),
            u("문자의 사용과 식의 계산", "문자식, 일차식의 계산"),
            u("일차방정식", "등식의 성질, 일차방정식의 풀이와 활용"),
            u("좌표평면과 그래프", "순서쌍과 좌표, 정비례와 반비례"),
            u("기본 도형과 작도", "점·선·면, 위치 관계, 삼각형의 작도와 합동"),
            u("평면도형과 입체도형", "다각형, 원과 부채꼴, 다면체와 회전체, 겉넓이와 부피"),
            u("자료의 정리와 해석", "줄기와 잎 그림, 도수분포표, 히스토그램, 상대도수")));
    MATH.put(
        "중2",
        List.of(
            u("유리수와 순환소수", "유한소수, 순환소수를 분수로 나타내기"),
            u("식의 계산", "지수법칙, 단항식·다항식의 계산"),
            u("일차부등식", "부등식의 성질, 일차부등식의 풀이와 활용"),
            u("연립일차방정식", "가감법·대입법, 활용"),
            u("일차함수와 그래프", "기울기, 절편, 일차함수와 일차방정식의 관계"),
            u("삼각형과 사각형의 성질", "이등변삼각형, 외심·내심, 평행사변형"),
            u("도형의 닮음과 피타고라스 정리", "닮음 조건, 평행선과 선분의 길이 비, 피타고라스 정리"),
            u("확률", "경우의 수, 확률의 뜻과 계산")));
    MATH.put(
        "중3",
        List.of(
            u("제곱근과 실수", "제곱근, 무리수, 근호를 포함한 식의 계산"),
            u("다항식의 곱셈과 인수분해", "곱셈 공식, 인수분해 공식"),
            u("이차방정식", "인수분해·근의 공식을 이용한 풀이, 활용"),
            u("이차함수와 그래프", "y=ax²+bx+c의 그래프, 꼭짓점과 축"),
            u("삼각비", "sin·cos·tan, 삼각비의 활용"),
            u("원의 성질", "원과 현, 접선, 원주각"),
            u("대푯값과 산포도", "평균·중앙값·최빈값, 분산과 표준편차"),
            u("상관관계", "산점도와 상관관계")));
    MATH.put(
        "고1",
        List.of(
            u("다항식의 연산", "다항식의 덧셈·뺄셈·곱셈·나눗셈"),
            u("항등식과 나머지정리", "미정계수법, 나머지정리, 인수정리"),
            u("인수분해", "인수분해 공식의 활용"),
            u("복소수와 이차방정식", "복소수, 판별식, 근과 계수의 관계"),
            u("이차방정식과 이차함수", "이차함수의 최대·최소, 그래프와 직선의 위치 관계"),
            u("여러 가지 방정식과 부등식", "삼차·사차방정식, 연립이차방정식, 이차부등식"),
            u("경우의 수", "합·곱의 법칙, 순열과 조합"),
            u("행렬", "행렬의 뜻과 연산")));
    MATH.put(
        "고2",
        List.of(
            u("지수와 로그", "거듭제곱근, 지수의 확장, 로그의 성질"),
            u("지수함수와 로그함수", "그래프, 방정식과 부등식"),
            u("삼각함수", "호도법, 삼각함수의 그래프, 사인·코사인 법칙"),
            u("수열", "등차수열, 등비수열, 수열의 합, 수학적 귀납법"),
            u("함수의 극한과 연속", "극한값, 연속함수의 성질"),
            u("미분", "미분계수, 도함수, 도함수의 활용"),
            u("적분", "부정적분, 정적분, 넓이")));
    MATH.put(
        "고3",
        List.of(
            u("수열의 극한", "수열의 극한, 급수"),
            u("여러 가지 미분법", "지수·로그·삼각함수의 미분, 합성함수·매개변수·음함수 미분"),
            u("여러 가지 적분법", "치환적분, 부분적분, 정적분의 활용"),
            u("순열과 조합", "중복순열, 같은 것이 있는 순열, 이항정리"),
            u("확률", "조건부확률, 독립시행"),
            u("통계", "확률분포, 이항분포, 정규분포, 통계적 추정"),
            u("이차곡선과 벡터", "포물선·타원·쌍곡선, 평면벡터")));
  }

  private static String[] u(String title, String description) {
    return new String[] {title, description};
  }

  private final PlatformDb db;
  private final boolean demoEnabled;

  DemoCurriculumSeeder(
      PlatformDb db, @Value("${sigma.bootstrap.demo.enabled:false}") boolean demoEnabled) {
    this.db = db;
    this.demoEnabled = demoEnabled;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!demoEnabled) {
      return;
    }
    Optional<UUID[]> math =
        db.jdbc()
            .sql(
                """
                select array[s.tenant_id, s.id] from subject s
                  join tenant_member m on m.tenant_id = s.tenant_id join user_account u on u.id = m.user_id
                 where u.login_id = 'owner' and s.name = '수학' limit 1
                """)
            .query((rs, i) -> (UUID[]) rs.getArray(1).getArray())
            .optional();
    if (math.isEmpty()) {
      return;
    }
    UUID tenantId = math.get()[0];
    UUID subjectId = math.get()[1];
    boolean has =
        db.jdbc()
            .sql("select exists (select 1 from curriculum_unit where subject_id = ?)")
            .param(subjectId)
            .query(Boolean.class)
            .single();
    if (has) {
      return;
    }
    db.transaction()
        .executeWithoutResult(
            status ->
                MATH.forEach(
                    (grade, units) -> {
                      int order = 1;
                      for (String[] unit : units) {
                        db.jdbc()
                            .sql(
                                "insert into curriculum_unit (tenant_id, subject_id, grade, sort_order, title, description) values (?, ?, ?, ?, ?, ?)")
                            .params(tenantId, subjectId, grade, order++, unit[0], unit[1])
                            .update();
                      }
                    }));
    log.info("[로컬] 데모 학원 수학 과목에 학년별 교과과정 단원을 넣었습니다.");
  }
}
