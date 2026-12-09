package com.sigma.shared.security;

import java.util.EnumSet;
import java.util.Set;

/**
 * 학원 개설 시 자동으로 만드는 기본 역할과 권한 (03_contracts/01_permission-codes.md 3장).
 *
 * <p>원장은 이를 복사해 사용자 정의 역할을 만들 수 있다. OWNER는 학원당 1명이며 권한을 바꿀 수 없다.
 */
public enum SystemRole {
  OWNER("원장", "ALL", EnumSet.allOf(Permission.class)),
  MANAGER(
      "실장",
      "ALL",
      without(
          EnumSet.complementOf(
              EnumSet.of(Permission.PORTAL_READ, Permission.PORTAL_PAY, Permission.PORTAL_REQUEST)),
          Permission.STAFF_WRITE,
          Permission.ROLE_WRITE,
          Permission.PAYROLL_READ,
          Permission.BRANCH_WRITE,
          Permission.SUBSCRIPTION_MANAGE,
          Permission.DATA_EXPORT)),
  STAFF(
      "행정",
      "BRANCH",
      EnumSet.of(
          Permission.DASHBOARD_READ,
          Permission.STUDENT_READ,
          Permission.STUDENT_WRITE,
          Permission.STUDENT_PII_READ,
          Permission.CONSULT_READ,
          Permission.CONSULT_WRITE,
          Permission.CLASS_READ,
          Permission.CLASS_WRITE,
          Permission.LESSON_WRITE,
          Permission.ATTENDANCE_READ,
          Permission.ATTENDANCE_WRITE,
          Permission.BILLING_READ,
          Permission.BILLING_WRITE,
          Permission.PAYMENT_WRITE,
          Permission.MESSAGE_READ,
          Permission.MESSAGE_SEND,
          Permission.NOTICE_WRITE,
          Permission.REPORT_OPERATION)),
  TEACHER(
      "강사",
      "ASSIGNED",
      EnumSet.of(
          Permission.DASHBOARD_READ,
          Permission.STUDENT_READ,
          Permission.CONSULT_READ,
          Permission.CONSULT_WRITE,
          Permission.CLASS_READ,
          Permission.LESSON_WRITE,
          Permission.ATTENDANCE_READ,
          Permission.ATTENDANCE_WRITE,
          Permission.LEARNING_READ,
          Permission.LEARNING_WRITE,
          Permission.MESSAGE_READ,
          Permission.MESSAGE_SEND)),
  GUARDIAN(
      "학부모",
      "SELF",
      EnumSet.of(Permission.PORTAL_READ, Permission.PORTAL_PAY, Permission.PORTAL_REQUEST)),
  STUDENT("학생", "SELF", EnumSet.of(Permission.PORTAL_READ, Permission.PORTAL_REQUEST)),
  KIOSK("등하원 키오스크", "BRANCH", EnumSet.of(Permission.CHECKIN_OPERATE));

  private final String label;
  private final String dataScope;
  private final Set<Permission> permissions;

  SystemRole(String label, String dataScope, Set<Permission> permissions) {
    this.label = label;
    this.dataScope = dataScope;
    this.permissions = Set.copyOf(permissions);
  }

  public String label() {
    return label;
  }

  public String dataScope() {
    return dataScope;
  }

  public Set<Permission> permissions() {
    return permissions;
  }

  private static EnumSet<Permission> without(EnumSet<Permission> base, Permission... removed) {
    EnumSet<Permission> copy = EnumSet.copyOf(base);
    for (Permission p : removed) {
      copy.remove(p);
    }
    return copy;
  }
}
