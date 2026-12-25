package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.support.AutoPaymentFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class AutoPaymentMailServiceTest {
  private static final SelectedTrip TOKYO = AutoPaymentFixtures.tokyo(12, 2);

  @Test
  void 조합_안내에_일정과_금액과_카드와_멈추기_링크를_적는다() {
    MailText mail = service(false).write(notice(TOKYO, null));

    assertThat(mail.subject()).isEqualTo("[Trupass] 도쿄 여행 2박 3일 조합을 3분 뒤 자동 결제합니다");
    assertThat(mail.plain())
        .contains("이 메일을 보내고 3분 뒤 자동으로 결제합니다.")
        .contains("가는 편: 대한항공 KE 703, 2026년 12월 18일 (금) 09:10")
        .contains("오는 편: 대한항공 KE 704")
        .contains("숙소: 신주쿠 호텔, 2026년 12월 18일 (금) ~ 2026년 12월 20일 (일) (2박)")
        .contains("인원: 2명", "결제 금액: 512,000원", "결제 카드: 목업카드 (끝 4자리 1234)")
        .contains("자동 결제 멈추기: https://fe.example/auto-payment/stop#token=tok-1")
        .doesNotContain("검색에서 본 금액", "테스트");
    assertThat(mail.html())
        .contains("href=\"https://fe.example/auto-payment/stop#token=tok-1\"")
        .contains("href=\"https://fe.example/results?searchId=12&amp;versionNo=1\"");
  }

  @Test
  void 견적이_검색_금액과_다르면_두_금액을_모두_적는다() {
    assertThat(service(true).write(notice(TOKYO, 500_000L)).plain())
        .contains("결제 금액: 512,000원", "검색에서 본 금액은 500,000원이었습니다.")
        .contains("테스트 문서입니다");
  }

  @Test
  void 편도이고_도시를_몰라도_쓰고_숙소_이름은_HTML로_해석되지_않게_바꾼다() {
    SearchResDTO.CombinationStay stay =
        new SearchResDTO.CombinationStay(20L, "<b>A</b> & B", null, 2, false, null, null, null);
    SelectedTrip oneWay =
        new SelectedTrip(
            TOKYO.combination().withStay(stay),
            901L,
            null,
            null,
            false,
            TOKYO.outbound(),
            null,
            TOKYO.checkIn(),
            TOKYO.checkOut(),
            TOKYO.flightOffer(),
            TOKYO.stayOffer());
    MailText mail = service(false).write(notice(oneWay, null));

    assertThat(mail.subject()).isEqualTo("[Trupass] 여행 2박 3일 조합을 3분 뒤 자동 결제합니다");
    assertThat(mail.plain()).doesNotContain("오는 편");
    assertThat(mail.html()).contains("&lt;b&gt;A&lt;/b&gt; &amp; B").doesNotContain("<b>");
  }

  private static AutoPaymentMailService service(boolean testNotice) {
    return new AutoPaymentMailService(
        mock(UserService.class),
        mock(MailClient.class),
        TripDocumentWriterTest.properties(testNotice, "https://fe.example"));
  }

  private static AutoPaymentMailService.Notice notice(
      SelectedTrip trip, @Nullable Long searchedAmount) {
    return new AutoPaymentMailService.Notice(
        12L, 1, trip, 512_000, searchedAmount, "KRW", "목업카드", "1234", "tok-1");
  }
}
