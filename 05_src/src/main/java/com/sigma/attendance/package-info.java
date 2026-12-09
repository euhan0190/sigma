/**
 * 출결: 등하원(출결 등록 앱 키패드), 등하원 알림 설정, 수업 출결 자동 반영 (FR-AC-040~043, 102).
 *
 * <p>학원 데이터만 다루므로 앱 롤(RLS)로만 접근한다. 보호자 알림은 messaging 모듈의 {@code AutoMessages}로 큐에 넣는다.
 */
package com.sigma.attendance;
