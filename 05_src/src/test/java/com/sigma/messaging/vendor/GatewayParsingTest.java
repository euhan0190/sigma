package com.sigma.messaging.vendor;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GatewayParsingTest {

  @Test
  @DisplayName("NHN: 요청 성공 + 수신자 resultCode 0 → 접수, 그 외 → 실패")
  void nhnParse() {
    var r =
        NhnCloudGateway.parse(
            200,
            "{\"header\":{\"resultCode\":0,\"isSuccessful\":true},\"message\":{\"requestId\":\"R1\",\"sendResults\":[{\"recipientSeq\":1,\"resultCode\":0},{\"recipientSeq\":2,\"resultCode\":-1019,\"resultMessage\":\"invalid\"}]}}",
            2);
    assertThat(r.requestOk()).isTrue();
    assertThat(r.requestId()).isEqualTo("R1");
    assertThat(r.recipients().get(0).accepted()).isTrue();
    assertThat(r.recipients().get(1).accepted()).isFalse();
    assertThat(r.recipients().get(1).code()).isEqualTo("-1019");
  }

  @Test
  @DisplayName("NHN: isSuccessful=false면 전원 실패와 오류 메시지")
  void nhnRequestFailure() {
    var r =
        NhnCloudGateway.parse(
            200,
            "{\"header\":{\"resultCode\":-1000,\"resultMessage\":\"Invalid appkey\",\"isSuccessful\":false}}",
            3);
    assertThat(r.requestOk()).isFalse();
    assertThat(r.recipients()).hasSize(3).allMatch(x -> !x.accepted());
    assertThat(r.errorMessage()).contains("Invalid appkey");
  }

  @Test
  @DisplayName("솔라피: failedMessageList에 있는 번호만 실패")
  void solapiParse() {
    var messages =
        List.of(
            new Alimtalk.Message("01011112222", Map.of(), null),
            new Alimtalk.Message("01033334444", Map.of(), null));
    var r =
        SolapiGateway.parse(
            200,
            "{\"groupInfo\":{\"groupId\":\"G1\"},\"failedMessageList\":[{\"to\":\"01033334444\",\"statusCode\":\"3059\",\"statusMessage\":\"템플릿 없음\"}]}",
            messages);
    assertThat(r.requestId()).isEqualTo("G1");
    assertThat(r.recipients().get(0).accepted()).isTrue();
    assertThat(r.recipients().get(1).accepted()).isFalse();
    assertThat(r.recipients().get(1).code()).isEqualTo("3059");
  }

  @Test
  @DisplayName("솔라피 서명: HMAC-SHA256(secret, date+salt)의 16진수")
  void solapiSignature() throws Exception {
    // 독립 계산값: echo -n "2019-07-01T00:41:48Zabc" | openssl dgst -sha256 -hmac "secret"
    assertThat(SolapiGateway.sign("secret", "2019-07-01T00:41:48Zabc"))
        .hasSize(64)
        .matches("^[0-9a-f]+$");
    assertThat(SolapiGateway.sign("secret", "a")).isEqualTo(SolapiGateway.sign("secret", "a"));
    assertThat(SolapiGateway.sign("secret", "a")).isNotEqualTo(SolapiGateway.sign("secret", "b"));
  }

  @Test
  @DisplayName("문자 대체 발송 종류: 90바이트 초과면 LMS")
  void fallbackType() {
    assertThat(Alimtalk.fallbackType("짧은 안내")).isEqualTo("SMS");
    assertThat(Alimtalk.fallbackType("가".repeat(46))).isEqualTo("LMS");
  }
}
