/**
 * 클리닉: 신청 가능 일자·시간, 책상 배치, 학부모 포털 신청, 선생님 확정·대신 신청·시간 조정, 확정 문자, 등하원 기록으로 본 참석 여부.
 *
 * <p>학원 데이터만 다루므로 앱 롤(RLS)로만 접근한다. 확정 문자는 messaging 모듈의 {@code AutoMessages}로 큐에 넣는다.
 */
package com.sigma.clinic;
