package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.service.AccountMailService.Fact;
import com.trupass.core.domain.document.service.AccountMailService.Notice;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.config.TrupassProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class AccountMailServiceTest {
  static final Notice NOTICE =
      new Notice(
          "패스키 초기화를 요청했습니다",
          "아래 시각이 되면 다시 로그인해 초기화를 끝낼 수 있습니다.",
          List.of(new Fact("요청한 시각", "2026년 12월 1일 09:00")),
          "직접 요청하지 않았다면 지금 취소해 주세요.");

  @Test
  void 무슨_일인지와_시각과_직접_한_일이_아닐_때_할_일을_적는다() {
    MailText mail = service("https://fe.example").write(NOTICE);

    assertThat(mail.subject()).isEqualTo("[Trupass] 패스키 초기화를 요청했습니다");
    assertThat(mail.plain())
        .contains("아래 시각이 되면", "요청한 시각: 2026년 12월 1일 09:00", "직접 요청하지 않았다면")
        .contains("Trupass 열기: https://fe.example")
        .doesNotContain("테스트");
  }

  @Test
  void 화면_주소가_없으면_버튼을_넣지_않는다() {
    assertThat(service("").write(NOTICE).html()).doesNotContain("href");
  }

  static AccountMailService service(String appUrl) {
    TrupassProperties properties = TripDocumentWriterTest.properties(false, appUrl);
    given(properties.clients()).willReturn(mock(TrupassProperties.Clients.class));
    return new AccountMailService(mock(UserService.class), mock(MailClient.class), properties);
  }
}
