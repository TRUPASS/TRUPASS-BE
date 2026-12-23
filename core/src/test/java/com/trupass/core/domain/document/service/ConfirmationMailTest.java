package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ConfirmationMailTest {

  @Test
  void 여행_요약과_내_여행_링크를_적고_여행자와_카드는_적지_않는다() {
    ConfirmationMail.Text mail =
        new ConfirmationMail(TripDocumentWriterTest.properties(false, "https://fe.example"))
            .write(TripDocumentWriterTest.detail("신주쿠 호텔", null, true));

    assertThat(mail.subject()).isEqualTo("[Trupass] 도쿄 3박 4일 예약이 확정됐습니다");
    for (String body : new String[] {mail.plain(), mail.html()}) {
      assertThat(body)
          .contains("TP-20261130-0417", "7K2M9Q", "2093115512", "500,000원")
          .contains("2026년 12월 18일 (금) ~ 2026년 12월 21일 (월)")
          .contains("https://fe.example/trips/417")
          .doesNotContain("1234")
          .doesNotContain("테스트");
    }
  }

  @Test
  void 취소한_여행이면_취소됐다고_쓰고_환불_금액과_수수료를_적는다() {
    ConfirmationMail.Text mail =
        new ConfirmationMail(TripDocumentWriterTest.properties(false, ""))
            .write(TripDocumentWriterTest.cancelled());

    assertThat(mail.subject()).isEqualTo("[Trupass] 도쿄 3박 4일 예약이 취소됐습니다");
    assertThat(mail.plain())
        .contains("환불 금액: 470,000원", "취소 수수료: 30,000원", "영수증을 PDF로 첨부했습니다")
        .doesNotContain("확정");
  }

  @Test
  void 숙소_이름은_HTML로_해석되지_않게_바꾼다() {
    ConfirmationMail.Text mail =
        new ConfirmationMail(TripDocumentWriterTest.properties(true, ""))
            .write(TripDocumentWriterTest.detail("<script>x</script> & Co", null, true));

    assertThat(mail.html())
        .doesNotContain("<script>")
        .contains("&lt;script&gt;x&lt;/script&gt; &amp; Co")
        .doesNotContain("href");
    assertThat(mail.plain()).contains("<script>x</script> & Co");
    assertThat(mail.subject()).startsWith("[Trupass] (테스트) ");
    assertThat(mail.plain()).contains("테스트 문서입니다");
  }
}
