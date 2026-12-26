package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.document.service.AutoPaymentMailService.Money;
import com.trupass.core.domain.document.service.MailSheet.Tone;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.support.AutoPaymentFixtures;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.web.util.HtmlUtils;

class MailSheetTest {
  /** Gmail은 본문이 102KB를 넘으면 뒤를 자른다. */
  private static final int GMAIL_CLIP = 102 * 1024;

  private static final Path PREVIEW = Path.of("build", "mail-preview");

  /** 모양은 테스트를 돌린 뒤 {@code core/build/mail-preview}의 파일을 브라우저로 열어 본다. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("mails")
  void 메일마다_그림을_담고_메일_앱이_지우거나_막는_것을_쓰지_않는다(String name, MailText text) throws IOException {
    MailClientReqDTO.Mail mail = text.to("to@example.com", List.of());

    List<String> used =
        Pattern.compile("src=\"([^\"]+)\"")
            .matcher(mail.html())
            .results()
            .map(result -> result.group(1))
            .toList();
    assertThat(used)
        .isNotEmpty()
        .containsExactlyElementsOf(
            mail.images().stream().map(image -> "cid:" + image.contentId()).toList());
    assertThat(mail.html()).doesNotContain("<style", "<script", "url(", "display:flex");
    assertThat(mail.html().getBytes(StandardCharsets.UTF_8)).hasSizeLessThan(GMAIL_CLIP);

    preview(name, mail);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("mails")
  void 글에_적은_낱말은_HTML에도_모두_있다(String name, MailText text) {
    String html = HtmlUtils.htmlUnescape(text.html());

    assertThat(text.plain().split("(: |, |\\s)+"))
        .allSatisfy(word -> assertThat(html).contains(word));
  }

  @Test
  void 글에서는_항목과_안내와_버튼_사이를_띄운다() {
    MailSheet sheet = new MailSheet(Tone.GOOD, "표식", "제목", "첫 문장");
    sheet.row("이름", "값", "설명");
    sheet.total("합계", "1,000원");
    sheet.note("안내");
    sheet.warning("주의");
    sheet.button("열기", "https://fe.example/a?b=1&c=2");
    sheet.button("주소가 없는 버튼", null);

    MailText mail = sheet.toText(true);

    assertThat(mail.subject()).isEqualTo("[Trupass] (테스트) 제목");
    assertThat(mail.plain())
        .isEqualTo(
            """
            제목

            첫 문장
            테스트 문서입니다. 실제 결제 · 예약이 아니므로 탑승 · 투숙 · 증빙에 쓸 수 없습니다.

            이름: 값, 설명
            합계: 1,000원

            안내
            주의

            열기: https://fe.example/a?b=1&c=2
            """);
    assertThat(mail.html())
        .contains("표식", "href=\"https://fe.example/a?b=1&amp;c=2\"")
        .doesNotContain("주소가 없는 버튼");
  }

  @Test
  void 항공편은_공항마다_시각과_날짜를_함께_적는다() {
    MailSheet sheet = new MailSheet(Tone.GOOD, "표식", "제목", "첫 문장");
    sheet.flight(
        new MailSheet.Flight(
            "가는 편",
            "대한항공 KE 703",
            "ICN",
            LocalDateTime.parse("2026-12-18T23:10"),
            "NRT",
            LocalDateTime.parse("2026-12-19T01:35")));

    MailText mail = sheet.toText(false);

    assertThat(mail.plain())
        .contains("2026년 12월 18일 (금) 23:10 인천 (ICN) → 2026년 12월 19일 (토) 01:35 나리타 (NRT)");
    assertThat(mail.html().replaceAll("<[^>]+>", " ").replaceAll("\\s+", " "))
        .contains("23:10 인천 (ICN) 12월 18일 (금) → 01:35 나리타 (NRT) 12월 19일 (토)");
  }

  static Stream<Arguments> mails() {
    ConfirmationMail confirmation =
        new ConfirmationMail(TripDocumentWriterTest.properties(true, "https://fe.example"));
    ReminderMail reminder =
        new ReminderMail(TripDocumentWriterTest.properties(true, "https://fe.example"));
    AutoPaymentMailService autoPayment =
        new AutoPaymentMailService(
            mock(UserService.class),
            mock(MailClient.class),
            TripDocumentWriterTest.properties(true, "https://fe.example"));
    AccountMailService account = AccountMailServiceTest.service("https://fe.example");
    var booked =
        TripDocumentWriterTest.detail("도쿄 로컬 감성 숙소 도보 5분 역세권 [ 인기 매물, 단독 사용 ]", null, true);
    return Stream.of(
        Arguments.of("예약 확정", confirmation.write(booked)),
        Arguments.of("예약 취소", confirmation.write(TripDocumentWriterTest.cancelled())),
        Arguments.of("출발 7일 전", reminder.write(booked, LocalDate.parse("2026-12-11"), true)),
        Arguments.of("내일 출발", reminder.write(booked, LocalDate.parse("2026-12-17"), false)),
        Arguments.of(
            "자동 결제 안내",
            autoPayment.write(
                AutoPaymentMailServiceTest.notice(AutoPaymentFixtures.tokyo(12, 2), 500_000L))),
        Arguments.of("결제하지 못함", autoPayment.write(notPaid(Money.NOT_CHARGED))),
        Arguments.of("모두 환불", autoPayment.write(notPaid(Money.REFUNDED))),
        Arguments.of("확인 중", autoPayment.write(notPaid(Money.UNDER_REVIEW))),
        Arguments.of("계정 보안", account.write(AccountMailServiceTest.NOTICE)));
  }

  private static AutoPaymentMailService.NotPaid notPaid(Money money) {
    return AutoPaymentMailServiceTest.notPaid(money, true);
  }

  private static void preview(String name, MailClientReqDTO.Mail mail) throws IOException {
    Files.createDirectories(PREVIEW);
    for (MailClientReqDTO.InlineImage image : mail.images()) {
      Files.write(PREVIEW.resolve(image.fileName()), image.content());
    }
    String html =
        Pattern.compile("cid:([\\w-]+)")
            .matcher(mail.html())
            .replaceAll((MatchResult found) -> fileName(mail, found.group(1)));
    Files.writeString(PREVIEW.resolve(name + ".html"), html);
    Files.writeString(PREVIEW.resolve(name + ".txt"), mail.text());
  }

  private static String fileName(MailClientReqDTO.Mail mail, String contentId) {
    return mail.images().stream()
        .filter(image -> image.contentId().equals(contentId))
        .map(MailClientReqDTO.InlineImage::fileName)
        .findFirst()
        .orElseThrow();
  }
}
