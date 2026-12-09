/**
 * 학원 AI 에이전트: 원장·직원이 묻는 말에 학원 데이터(통계·학생 기록)를 직접 찾아보고 답한다. 통계 요약과 학생별 리포트 작성 용도.
 *
 * <ul>
 *   <li>{@link com.sigma.agent.AgentTools}: AI가 부르는 조회 도구 (읽기 전용, 학원 RLS 안에서, 사용자 권한에 맞는 도구만)
 *   <li>{@link com.sigma.agent.AcademyAgentController}: {@code /api/v1/academy/ai-agent/**}
 * </ul>
 *
 * 학원이 자기 LLM API 키를 등록·선택했을 때만 쓸 수 있다(운영사 공용 키로는 돌지 않는다). 공급자마다 도구 호출 방식이 달라, JSON 응답으로 도구를 고르게 하는
 * 방식으로 네 공급자에 똑같이 동작한다.
 */
package com.sigma.agent;
