package com.trupass.core.domain.document.service;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

/** 계정 보안 안내 메일. 대기열을 거치지 않고 바로 보내, 부르는 쪽이 발송 서비스가 받았는지 알 수 있다. DB 트랜잭션 안에서 부르지 않는다. */
@Service
public class AccountMailService {
  private final UserService userService;
  private final MailClient mailClient;
  private final boolean deliversForReal;
  private final String appUrl;

  public AccountMailService(
      UserService userService, MailClient mailClient, TrupassProperties properties) {
    this.userService = userService;
    this.mailClient = mailClient;
    this.deliversForReal = properties.clients().mail() == TrupassProperties.MailClientType.SES;
    this.appUrl = properties.documents().appUrl().strip();
  }

  /** 메일이 실제로 나가는 설정인가. mock이면 false다. */
  public boolean deliversForReal() {
    return deliversForReal;
  }

  /**
   * 가입한 메일 주소로 보낸다.
   *
   * @throws GeneralException 탈퇴한 회원이면 {@code USER401_1}, 보내지 못하면 {@code DOCUMENT502_1} · {@code
   *     DOCUMENT503_1}
   */
  public void send(Long userId, String heading, List<String> lines) {
    String to =
        userService
            .findMailAddress(userId)
            .orElseThrow(() -> new GeneralException(UserErrorCode.WITHDRAWN_USER));
    StringBuilder plain = new StringBuilder(heading).append("\n\n");
    StringBuilder html =
        new StringBuilder("<!DOCTYPE html><html lang=\"ko\"><body><h2>")
            .append(escape(heading))
            .append("</h2>");
    for (String line : lines) {
      plain.append(line).append('\n');
      html.append("<p>").append(escape(line)).append("</p>");
    }
    if (!appUrl.isEmpty()) {
      plain.append("\nTrupass 열기: ").append(appUrl).append('\n');
      html.append("<p><a href=\"").append(escape(appUrl)).append("\">Trupass 열기</a></p>");
    }
    html.append("</body></html>");
    mailClient.send(
        new MailClientReqDTO.Mail(
            to, "[Trupass] " + heading, plain.toString(), html.toString(), List.of()));
  }

  private static String escape(String text) {
    return HtmlUtils.htmlEscape(text, "UTF-8");
  }
}
