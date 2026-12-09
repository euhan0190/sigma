/**
 * 메시지 발송: 카카오 알림톡 (FR-AC-070~072, FR-PA-017, FR-PA-026).
 *
 * <ul>
 *   <li>{@code vendor}: 대행사 API 어댑터 (NHN Cloud, 솔라피)
 *   <li>{@code platform}: 운영 콘솔 — 대행사 키, 학원별 채널, 포인트 충전 (RLS 우회)
 *   <li>{@code dispatch}: 발송 큐 처리기 (RLS 우회, 여러 학원 처리)
 *   <li>{@code academy}: 학원 API — 템플릿, 발송 요청, 이력 (RLS 적용)
 * </ul>
 */
package com.sigma.messaging;
