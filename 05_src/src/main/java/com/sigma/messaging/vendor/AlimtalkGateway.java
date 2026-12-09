package com.sigma.messaging.vendor;

import java.util.List;

/** 대행사별 알림톡 발송 어댑터. 한 번에 최대 1,000명까지 받는다(호출자가 나눈다). */
public interface AlimtalkGateway {

  int MAX_BATCH = 1000;

  Alimtalk.Vendor vendor();

  /**
   * @param idempotencyKey 같은 키로 다시 보내면 대행사가 중복 발송을 막는다(지원하는 대행사만)
   */
  Alimtalk.Result send(
      Alimtalk.Credentials credentials,
      String templateCode,
      List<Alimtalk.Message> messages,
      String idempotencyKey);
}
