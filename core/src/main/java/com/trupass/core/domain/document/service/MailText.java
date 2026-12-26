package com.trupass.core.domain.document.service;

import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 메일 한 통의 제목과 본문. 같은 내용을 글과 HTML로 담는다. {@link MailSheet}로 만든다. */
record MailText(String subject, String plain, String html) {

  /** 보낼 메일. HTML 본문이 쓰는 그림을 함께 담는다. */
  MailClientReqDTO.Mail to(String address, List<MailClientReqDTO.Attachment> attachments) {
    return new MailClientReqDTO.Mail(
        address, subject, plain, html, List.of(MailSheet.HEADER), attachments);
  }

  /** 내 여행 상세 주소. 화면 주소를 설정하지 않았으면 null. */
  static @Nullable String tripLink(String appUrl, Long tripId) {
    return appUrl.isEmpty() ? null : appUrl + "/trips/" + tripId;
  }
}
