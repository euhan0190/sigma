package com.sigma.messaging.vendor;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 설정된 대행사로 문자를 보낸다. */
@Component
public class SmsSender {

  private final Map<Alimtalk.Vendor, SmsGateway> gateways;

  SmsSender(List<SmsGateway> gateways) {
    this.gateways =
        gateways.stream().collect(Collectors.toMap(SmsGateway::vendor, Function.identity()));
  }

  public Alimtalk.Result send(Sms.Credentials credentials, List<Sms.Message> messages) {
    SmsGateway gateway = gateways.get(credentials.vendor());
    if (gateway == null) {
      return Alimtalk.Result.failed(messages.size(), "지원하지 않는 대행사입니다: " + credentials.vendor());
    }
    return gateway.sendSms(credentials, messages);
  }
}
