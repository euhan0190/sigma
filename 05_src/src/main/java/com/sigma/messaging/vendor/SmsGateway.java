package com.sigma.messaging.vendor;

import java.util.List;

/** 대행사별 문자 발송 어댑터. */
public interface SmsGateway {

  Alimtalk.Vendor vendor();

  Alimtalk.Result sendSms(Sms.Credentials credentials, List<Sms.Message> messages);
}
