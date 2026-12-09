/**
 * 수납: 학생별 수강료, 반 기본 수강료 (FR-AC-060). 청구·결제는 이후 단계에서 추가한다.
 *
 * <p>학원 데이터만 다루므로 앱 롤(RLS)로만 접근한다. 다른 모듈은 {@link com.sigma.billing.StudentTuitions}로 학생 수강료를
 * 등록한다(학생 등록 시 함께 등록).
 */
package com.sigma.billing;
