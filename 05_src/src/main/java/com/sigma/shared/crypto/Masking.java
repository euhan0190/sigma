package com.sigma.shared.crypto;

import java.time.LocalDate;

/** 화면에 내려보내는 개인정보 마스킹 (API 규약 4.3). */
public final class Masking {

  private Masking() {}

  /** {@code 01012345678} → {@code 010-****-5678}. 8자리 미만은 전부 가린다. */
  public static String phone(String phone) {
    if (phone == null) {
      return null;
    }
    String digits = PiiHasher.digitsOnly(phone);
    if (digits.length() < 8) {
      return "****";
    }
    return digits.substring(0, 3)
        + "-"
        + "*".repeat(digits.length() - 7)
        + "-"
        + digits.substring(digits.length() - 4);
  }

  /** {@code 01012345678} → {@code 010-1234-5678}. 보호자 연락처처럼 그대로 보여 주는 번호용. */
  public static String phoneFormatted(String phone) {
    if (phone == null) {
      return null;
    }
    String digits = PiiHasher.digitsOnly(phone);
    if (digits.length() < 8) {
      return phone;
    }
    if (digits.startsWith("02")) {
      return "02-"
          + digits.substring(2, digits.length() - 4)
          + "-"
          + digits.substring(digits.length() - 4);
    }
    return digits.substring(0, 3)
        + "-"
        + digits.substring(3, digits.length() - 4)
        + "-"
        + digits.substring(digits.length() - 4);
  }

  /** 휴대폰 번호 뒤 4자리. 학생 검색용 {@code phone_last4} 컬럼에 저장한다. */
  public static String phoneLast4(String phone) {
    if (phone == null) {
      return null;
    }
    String digits = PiiHasher.digitsOnly(phone);
    return digits.length() < 4 ? null : digits.substring(digits.length() - 4);
  }

  /** {@code 김민준} → {@code 김*준}, {@code 이준} → {@code 이*}. */
  public static String name(String name) {
    if (name == null || name.isEmpty()) {
      return name;
    }
    int[] codePoints = name.codePoints().toArray();
    if (codePoints.length == 1) {
      return "*";
    }
    if (codePoints.length == 2) {
      return new String(codePoints, 0, 1) + "*";
    }
    return new String(codePoints, 0, 1)
        + "*".repeat(codePoints.length - 2)
        + new String(codePoints, codePoints.length - 1, 1);
  }

  /** {@code 2012-05-17} → {@code 2012-**-**}. */
  public static String birthDate(LocalDate birthDate) {
    return birthDate == null ? null : birthDate.getYear() + "-**-**";
  }
}
