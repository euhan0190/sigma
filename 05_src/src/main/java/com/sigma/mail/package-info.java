/**
 * 메일 발송 (운영 콘솔 &gt; 연동 설정 &gt; 메일 발송).
 *
 * <ul>
 *   <li>공용 계정: 가입 인증번호 메일. {@code mail_setting} 한 줄
 *   <li>학원별 계정: 학원 이름으로 나가는 메일. {@code tenant_mail_setting}, 없으면 공용 계정으로 폴백
 *   <li>{@code platform}: 운영 콘솔 API — 계정 저장, 테스트 발송 (RLS 우회)
 * </ul>
 *
 * SMTP 비밀번호는 암호화해 보관하고 화면에는 끝 4자리만 보여준다. Gmail은 2단계 인증 후 발급한 '앱 비밀번호'를 써야 한다.
 */
package com.sigma.mail;
