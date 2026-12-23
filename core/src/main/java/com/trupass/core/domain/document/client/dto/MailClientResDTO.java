package com.trupass.core.domain.document.client.dto;

public final class MailClientResDTO {
  private MailClientResDTO() {}

  /**
   * 발송 서비스가 메일을 받았다.
   *
   * @param messageId 발송 서비스가 준 번호. 콘솔에서 이 메일을 찾을 때 쓴다
   * @param delivered 실제로 보냈는가. mock이면 false
   */
  public record Accepted(String messageId, boolean delivered) {}
}
