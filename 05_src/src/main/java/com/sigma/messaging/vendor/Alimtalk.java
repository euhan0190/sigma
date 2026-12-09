package com.sigma.messaging.vendor;

import java.util.List;
import java.util.Map;

/** 알림톡 발송 요청·결과 (대행사 공통). */
public final class Alimtalk {

  private Alimtalk() {}

  public enum Vendor {
    NHN_CLOUD,
    SOLAPI,
    ALIGO
  }

  /**
   * 대행사 접속 정보.
   *
   * @param apiKey NHN: 앱키 / 솔라피: API Key / 알리고: 아이디(userid)
   * @param apiSecret NHN: Secret Key / 솔라피: API Secret / 알리고: API Key
   * @param senderKey NHN: 발신 프로필 키(senderKey) / 솔라피: pfId / 알리고: 발신 프로필 키(senderkey)
   * @param smsSenderNumber 알림톡 실패 시 문자 대체 발송 발신번호 (사전 등록 번호)
   */
  public record Credentials(
      Vendor vendor,
      String apiKey,
      String apiSecret,
      String senderKey,
      String smsSenderNumber,
      boolean smsFallback) {}

  /**
   * 수신자 1명.
   *
   * @param phone 숫자만 (01012345678)
   * @param variables 템플릿 변수 이름 → 값 (이름에 #{} 없이)
   * @param fallbackText 문자 대체 발송 내용 (변수 치환 완료본)
   */
  public record Message(String phone, Map<String, String> variables, String fallbackText) {}

  public record RecipientResult(int index, boolean accepted, String code, String message) {}

  /**
   * 대행사 접수 결과. accepted는 대행사가 접수했다는 뜻이며, 실제 카카오톡 도달 여부는 대행사 결과 조회로 확인한다.
   *
   * @param requestId 대행사 요청 ID (NHN: requestId / 솔라피: groupId)
   */
  public record Result(
      boolean requestOk, String requestId, List<RecipientResult> recipients, String errorMessage) {

    public static Result failed(int count, String error) {
      return new Result(
          false,
          null,
          java.util.stream.IntStream.range(0, count)
              .mapToObj(i -> new RecipientResult(i, false, "REQUEST_FAILED", error))
              .toList(),
          error);
    }
  }

  /** 문자 대체 발송 종류: 90바이트(EUC-KR 기준 한글 45자) 초과면 LMS */
  public static String fallbackType(String text) {
    int bytes = 0;
    for (char c : text.toCharArray()) {
      bytes += c > 127 ? 2 : 1;
    }
    return bytes > 90 ? "LMS" : "SMS";
  }
}
