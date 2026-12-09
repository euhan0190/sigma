/**
 * AI(LLM) 연동: 공급자 설정(운영 콘솔), 학원별 사용량 한도·과금, 다른 모듈이 쓰는 호출 창구.
 *
 * <ul>
 *   <li>{@link com.sigma.ai.LlmGateway}: 학원 기능(AI 문제 생성 등)이 부르는 공개 API. 한도 확인 → 지금 쓰는 공급자 호출 → 사용량
 *       기록
 *   <li>운영 콘솔 API: {@code /api/v1/platform/integrations/llm/**} (최고 관리자만, SecurityConfig)
 * </ul>
 *
 * 공급자 설정·사용 기록·한도는 여러 학원을 가로지르는 플랫폼 데이터라 RLS를 우회하는 플랫폼 롤로 다룬다. API 키는 암호화해 보관하고 화면에는 끝 4자리만 보여준다.
 */
package com.sigma.ai;
