package com.sigma.billing;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/** 청구 월 변환. API는 "YYYY-MM", DB는 그 달 1일(date)로 다룬다. */
final class Months {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  private Months() {}

  static YearMonth parse(String value, String label) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return YearMonth.parse(value.strip());
    } catch (DateTimeParseException ex) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "은 YYYY-MM 형식입니다.");
    }
  }

  static LocalDate toDate(YearMonth month) {
    return month == null ? null : month.atDay(1);
  }

  static String format(LocalDate date) {
    return date == null ? null : YearMonth.from(date).toString();
  }
}
