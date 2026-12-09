package com.sigma.messaging.vendor;

/** 문자(SMS·LMS) 발송 요청 (대행사 공통). 결과는 알림톡과 같은 {@link Alimtalk.Result}로 돌려준다. */
public final class Sms {

  private Sms() {}

  /**
   * @param apiKey NHN: SMS 앱키 / 솔라피: API Key / 알리고: 아이디(user_id)
   * @param apiSecret NHN: SMS Secret Key / 솔라피: API Secret / 알리고: API Key
   * @param senderNumber 사전 등록한 발신번호 (숫자만)
   */
  public record Credentials(
      Alimtalk.Vendor vendor, String apiKey, String apiSecret, String senderNumber) {}

  /**
   * @param phone 숫자만 (01012345678)
   * @param text 보낼 내용. 90바이트를 넘으면 LMS로 보낸다
   */
  public record Message(String phone, String text) {}

  /** LMS 제목 (대행사가 요구할 때만 쓴다) */
  static String lmsTitle(String text) {
    String firstLine = text.strip().lines().findFirst().orElse("알림");
    return firstLine.length() > 20 ? firstLine.substring(0, 20) : firstLine;
  }
}
