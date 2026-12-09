/**
 * 메인 홈페이지(서비스 소개) 고객 문의: 공개 요금제·메일 문의·문의게시판·실시간 채팅, 운영 콘솔 응대.
 *
 * <ul>
 *   <li>공개 API: {@code /api/v1/public/site/**} (로그인 불필요, IP별 요청 제한, 숨김 필드로 스팸 차단)
 *   <li>운영 콘솔 API: {@code /api/v1/platform/inquiries/**} (운영자)
 * </ul>
 *
 * 학원 데이터가 아닌 운영사 데이터라 RLS를 우회하는 플랫폼 롤로 다룬다. 방문자 IP·채팅 토큰은 해시로만, 게시판 비밀번호는 BCrypt로 저장한다.
 */
package com.sigma.site;
