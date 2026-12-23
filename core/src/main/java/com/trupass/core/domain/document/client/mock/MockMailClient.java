package com.trupass.core.domain.document.client.mock;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 메일을 보내지 않는다. 받는 주소와 내용은 로그에 남기지 않는다. 첨부 문서는 내려받기 API로 볼 수 있다. */
public class MockMailClient implements MailClient {
  private static final Logger log = LoggerFactory.getLogger(MockMailClient.class);

  @Override
  public MailClientResDTO.Accepted send(MailClientReqDTO.Mail mail) {
    String messageId = "mock-" + UUID.randomUUID();
    log.info("mock mail, not sent: id={} attachments={}", messageId, mail.attachments().size());
    return new MailClientResDTO.Accepted(messageId, false);
  }
}
