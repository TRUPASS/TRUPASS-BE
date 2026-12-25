package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.service.AutoPaymentMailService.Money;
import com.trupass.core.domain.document.service.AutoPaymentMailService.NotPaid;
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

  @Test
  void 결제하지_못했으면_까닭과_돈이_빠졌는지와_직접_결제_링크를_적는다() {
    MailText mail = service(false).write(notPaid(Money.NOT_CHARGED, true));

    assertThat(mail.subject()).isEqualTo("[Trupass] AI 자동 결제를 하지 못했습니다");
    assertThat(mail.plain())
        .contains("주문: 대한항공 항공권 · 신주쿠 호텔 2박", "확정 금액: 512,000원")
        .contains("이유: 같은 날짜에 이미 확정된 여행이 있습니다.", "카드에서 돈이 빠지지 않았습니다.")
        .contains("자동으로 다시 결제하지 않습니다.")
        .contains("조합 보고 직접 결제하기: https://fe.example/results?searchId=12&versionNo=1");
  }

  @Test
  void 환불했으면_환불을_적고_운영자가_확인하는_중이면_다시_결제하지_말라고_적는다() {
    assertThat(service(false).write(notPaid(Money.REFUNDED, true)).plain())
        .contains("결제한 금액은 모두 환불했습니다.", "직접 결제하기")
        .doesNotContain("빠지지 않았습니다");

    MailText review = service(false).write(notPaid(Money.UNDER_REVIEW, true));
    assertThat(review.subject()).isEqualTo("[Trupass] AI 자동 결제를 확인하고 있습니다");
    assertThat(review.plain())
        .contains("운영자가 확인하고 있습니다.", "다시 결제하지 마세요.")
        .contains("진행 상태 보기: https://fe.example/pay/processing?checkoutId=88")
        .doesNotContain("직접 결제하기");
  }

  @Test
  void 검색이_실패했으면_금액_없이_다시_검색하는_링크를_적는다() {
    MailText mail =
        service(false)
            .write(
                new NotPaid(
                    12L, 1, null, null, null, null, "검색을 끝내지 못했습니다.", Money.NOT_CHARGED, false));
    assertThat(mail.plain())
        .contains("다시 검색하기: https://fe.example/search")
        .doesNotContain("확정 금액", "null");
  }

  private static NotPaid notPaid(Money money, boolean hasCombination) {
    return new NotPaid(
        12L,
        1,
        88L,
        "대한항공 항공권 · 신주쿠 호텔 2박",
        512_000L,
        "KRW",
        "같은 날짜에 이미 확정된 여행이 있습니다.",
        money,
        hasCombination);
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
