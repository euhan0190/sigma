package com.sigma.support;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/** 테스트용 메일 발송기: 실제로 보내지 않고 내용을 모아 둔다 (가입 인증번호 확인용). */
@Component
public class CapturingMailSender extends JavaMailSenderImpl {

  private final List<SimpleMailMessage> sent = new CopyOnWriteArrayList<>();

  @Override
  public void send(SimpleMailMessage simpleMessage) {
    sent.add(simpleMessage);
  }

  @Override
  public void send(SimpleMailMessage... simpleMessages) {
    sent.addAll(List.of(simpleMessages));
  }

  /** 받는 사람에게 마지막으로 보낸 메일의 6자리 인증번호 */
  public String lastCodeFor(String email) {
    for (int i = sent.size() - 1; i >= 0; i--) {
      SimpleMailMessage m = sent.get(i);
      if (m.getTo() != null && List.of(m.getTo()).contains(email)) {
        var matcher = java.util.regex.Pattern.compile("(\\d{6})").matcher(m.getText());
        if (matcher.find()) {
          return matcher.group(1);
        }
      }
    }
    throw new IllegalStateException("메일이 없습니다: " + email);
  }
}
