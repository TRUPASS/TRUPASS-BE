package com.trupass.core.domain.document.client.dto;

import java.util.List;

public final class MailClientReqDTO {
  private MailClientReqDTO() {}

  /** 메일 한 통. 보내는 주소는 구현체가 설정에서 정한다. */
  public record Mail(
      String to, String subject, String text, String html, List<Attachment> attachments) {

    /** 받는 주소와 내용이 로그에 남지 않게 한다. */
    @Override
    public String toString() {
      return "Mail[attachments=" + attachments.size() + "]";
    }
  }

  public record Attachment(String fileName, String contentType, byte[] content) {}
}
