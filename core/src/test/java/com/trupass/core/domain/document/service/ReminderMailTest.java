package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ReminderMailTest {
  private final ReminderMail mail =
      new ReminderMail(TripDocumentWriterTest.properties(false, "https://fe.example"));

  @Test
  void 일주일_전에는_출발과_숙소와_취소_안내를_적고_여행자와_카드는_적지_않는다() {
    MailText text =
        mail.write(
            TripDocumentWriterTest.detail("신주쿠 호텔", null, true),
            LocalDate.parse("2026-12-11"),
            false);

    assertThat(text.subject()).isEqualTo("[Trupass] 도쿄 3박 4일 여행이 7일 남았습니다");
    for (String body : new String[] {text.plain(), text.html()}) {
      assertThat(body)
          .contains("KE 703", "7K2M9Q", "신주쿠 호텔", "2093115512")
          .contains("출발 전날까지 내 여행에서 취소할 수 있습니다")
          .contains("https://fe.example/trips/417")
          .doesNotContain("1234")
          .doesNotContain("여권")
          .doesNotContain("테스트");
    }
    assertThat(text.plain())
        .contains("2026년 12월 18일 (금) 09:10 인천 (ICN) → 2026년 12월 18일 (금) 11:35 나리타 (NRT)");
  }

  @Test
  void 하루_전에는_내일_시작된다고_쓰고_취소_안내를_뺀다() {
    MailText text =
        mail.write(
            TripDocumentWriterTest.detail("신주쿠 호텔", null, false),
            LocalDate.parse("2026-12-17"),
            false);

    assertThat(text.subject()).isEqualTo("[Trupass] 도쿄 3박 4일 여행이 내일 시작됩니다");
    assertThat(text.plain()).doesNotContain("취소할 수 있습니다");
  }

  @Test
  void 만료가_가까운_여권이_있으면_누구인지는_쓰지_않고_확인하라고_적는다() {
    MailText text =
        mail.write(
            TripDocumentWriterTest.detail("신주쿠 호텔", null, true),
            LocalDate.parse("2026-12-11"),
            true);

    assertThat(text.plain()).contains("입국일부터 6개월 안에 만료되는 여권이 있습니다");
  }
}
