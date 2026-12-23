package com.trupass.core.domain.document.client;

import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;

/**
 * 메일 발송.
 *
 * <p>구현체: {@code trupass.clients.mail=mock}(보내지 않고 로그만 남긴다) | {@code ses}(Amazon SES). 연결은 {@code
 * global/config/ClientConfig}에서만 한다.
 */
public interface MailClient {

  /**
   * 메일 한 통을 보낸다. 발송 서비스가 받으면 끝이고, 받은편지함에 닿았는지는 알지 못한다. 멱등이 아니라서 두 번 부르면 두 통이 간다.
   *
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 이 메일을 거절하면 {@code
   *     DOCUMENT502_1}(다시 보내도 같다), 닿지 못했거나 지금 보낼 수 없으면 {@code DOCUMENT503_1}
   */
  MailClientResDTO.Accepted send(MailClientReqDTO.Mail mail);
}
