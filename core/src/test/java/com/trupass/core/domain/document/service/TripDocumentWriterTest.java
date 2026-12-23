package com.trupass.core.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedItem;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTraveler;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTrip;
import com.trupass.core.domain.document.entity.enums.DocumentType;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.config.TrupassProperties;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class TripDocumentWriterTest {
  private static final List<DocumentType> ALL = List.of(DocumentType.values());
  private static final List<BookedTraveler> TRAVELERS =
      List.of(
          new BookedTraveler("홍길동", "HONG", "GILDONG"), new BookedTraveler(null, "KIM", "YUNA"));

  private final TripDocumentWriter writer = new TripDocumentWriter(properties(true, ""));

  @Test
  void 영수증에는_결제_내역과_합계를_한국_시간으로_적는다() throws Exception {
    String text = text(writer.write(detail("신주쿠 호텔", "도쿄도", true), TRAVELERS, only("RECEIPT")));

    assertThat(text)
        .contains("결제 영수증", "TP-20261130-0417", "도쿄 3박 4일")
        .contains("2026년 12월 1일 (화) 00:00")
        .contains("목업카드 **** 1234")
        .contains("300,000원", "200,000원", "500,000원")
        .doesNotContain("HONG");
  }

  @Test
  void 취소한_여행의_영수증에는_수수료와_환불_금액을_적는다() throws Exception {
    String text = text(writer.write(cancelled(), TRAVELERS, only("RECEIPT")));

    assertThat(text)
        .contains("합계", "500,000원")
        .contains("취소 · 환불", "2026년 12월 3일 (목) 10:00 (한국 시간)")
        .contains("항공 수수료", "30,000원", "숙소 수수료", "0원")
        .contains("환불 금액", "470,000원", "남은 결제");
  }

  @Test
  void 항공_확정서에는_예약번호와_구간과_탑승객을_적는다() throws Exception {
    String text = text(writer.write(detail("신주쿠 호텔", null, true), TRAVELERS, only("FLIGHT")));

    assertThat(text)
        .contains("항공 예약 확정서", "7K2M9Q", "대한항공", "이코노미")
        .contains("인천 (ICN)", "2026년 12월 18일 (금) 09:10", "2시간 25분 · 직항")
        .contains("오는 편", "KE 704")
        .contains("HONG / GILDONG (홍길동)", "KIM / YUNA")
        .contains("탑승권이 아닙니다");
  }

  @Test
  void 편도면_오는_편을_적지_않는다() throws Exception {
    String text = text(writer.write(detail("신주쿠 호텔", null, false), TRAVELERS, only("FLIGHT")));

    assertThat(text).contains("가는 편").doesNotContain("오는 편");
  }

  @Test
  void 숙소_확정서에는_예약번호와_날짜와_투숙객을_적고_모르는_칸은_뺀다() throws Exception {
    String text = text(writer.write(detail("신주쿠 호텔", null, true), TRAVELERS, only("STAY")));

    assertThat(text)
        .contains("숙소 예약 확정서", "2093115512", "신주쿠 호텔", "3박 · 2명", "포함")
        .contains("2026년 12월 18일 (금)", "2026년 12월 21일 (월)")
        .doesNotContain("주소")
        .doesNotContain("객실");
  }

  @Test
  void 한_파일에_담으면_문서마다_새_장에서_시작한다() throws Exception {
    byte[] pdf = writer.write(detail("신주쿠 호텔", null, true), TRAVELERS, ALL);

    try (PDDocument document = Loader.loadPDF(pdf)) {
      assertThat(document.getNumberOfPages()).isEqualTo(3);
    }
    assertThat(pdf.length).as("쓴 글자만 넣어 메일로 보낼 만한 크기다").isLessThan(300_000);
  }

  @Test
  void 테스트_안내는_장마다_적고_설정으로_끈다() throws Exception {
    BookedDetail detail = detail("신주쿠 호텔", null, true);

    assertThat(text(writer.write(detail, TRAVELERS, ALL)).split("테스트 문서입니다", -1)).hasSize(4);
    assertThat(text(new TripDocumentWriter(properties(false, "")).write(detail, TRAVELERS, ALL)))
        .doesNotContain("테스트 문서입니다");
  }

  @Test
  void 글꼴에_없는_글자가_있어도_만든다() throws Exception {
    String text =
        text(
            writer.write(
                detail("Hôtel Đà Nẵng 🏨 สยาม\n\t", "1 Phạm Văn Đồng", true),
                TRAVELERS,
                only("STAY")));

    assertThat(text).contains("tel").contains("Nang").contains("Pham Van");
  }

  @Test
  void 값이_길거나_여행자가_많으면_줄과_장을_넘긴다() throws Exception {
    String longName = "아주긴호텔이름".repeat(25);
    List<BookedTraveler> many =
        Collections.nCopies(40, new BookedTraveler("홍길동", "HONG", "GILDONG"));

    byte[] pdf = writer.write(detail(longName, null, true), many, only("STAY"));

    try (PDDocument document = Loader.loadPDF(pdf)) {
      assertThat(document.getNumberOfPages()).isGreaterThan(1);
    }
    String text = text(pdf);
    assertThat(text.replaceAll("\\s", "")).contains(longName);
    assertThat(text).contains("투숙객 40");
  }

  static TrupassProperties properties(boolean testNotice, String appUrl) {
    TrupassProperties properties = mock(TrupassProperties.class);
    given(properties.documents())
        .willReturn(new TrupassProperties.Documents(testNotice, appUrl, null));
    return properties;
  }

  static BookedDetail detail(String hotel, @Nullable String address, boolean roundTrip) {
    Checkout checkout = mock(Checkout.class);
    given(checkout.getId()).willReturn(417L);
    given(checkout.orderNo()).willReturn("TP-20261130-0417");
    given(checkout.getTotalAmount()).willReturn(500_000L);
    given(checkout.getCurrency()).willReturn("KRW");
    CheckoutTrip trip =
        new CheckoutTrip(
            417L,
            1L,
            2L,
            "TYO",
            "도쿄",
            false,
            3,
            2,
            "대한항공",
            "ECONOMY",
            leg("KE 703", "ICN", "NRT", "2026-12-18T09:10", "2026-12-18T11:35", 145),
            roundTrip
                ? leg("KE 704", "NRT", "ICN", "2026-12-21T18:20", "2026-12-21T20:55", 155)
                : null,
            new CheckoutTrip.Stay(
                hotel,
                null,
                address,
                null,
                null,
                true,
                LocalDate.parse("2026-12-18"),
                LocalDate.parse("2026-12-21")),
            "목업카드",
            "1234");
    return new BookedDetail(
        new BookedTrip(checkout, trip),
        List.of(
            new BookedItem(
                OfferCategory.FLIGHT, "대한항공 KE703 · KE704 (2명)", 300_000, "7K2M9Q", null),
            new BookedItem(OfferCategory.STAY, "신주쿠 호텔 3박", 200_000, "2093115512", null)),
        Instant.parse("2026-11-30T15:00:05Z"));
  }

  /** 항공 수수료 3만 원을 떼고 취소한 여행. */
  static BookedDetail cancelled() {
    BookedDetail detail = detail("신주쿠 호텔", null, true);
    Checkout checkout = detail.booked().checkout();
    given(checkout.getStatus()).willReturn(CheckoutStatus.CANCELLED);
    given(checkout.getRefundedAmount()).willReturn(470_000L);
    given(checkout.getCancelledAt()).willReturn(Instant.parse("2026-12-03T01:00:00Z"));
    return new BookedDetail(
        detail.booked(),
        List.of(
            new BookedItem(OfferCategory.FLIGHT, "항공", 300_000, "7K2M9Q", 270_000L),
            new BookedItem(OfferCategory.STAY, "숙소", 200_000, "2093115512", 200_000L)),
        detail.paidAt());
  }

  private static CheckoutTrip.Leg leg(
      String no, String from, String to, String departing, String arriving, int minutes) {
    return new CheckoutTrip.Leg(
        no, from, to, LocalDateTime.parse(departing), LocalDateTime.parse(arriving), minutes, 0);
  }

  private static List<DocumentType> only(String type) {
    return List.of(DocumentType.valueOf(type));
  }

  private static String text(byte[] pdf) throws IOException {
    try (PDDocument document = Loader.loadPDF(pdf)) {
      return new PDFTextStripper().getText(document);
    }
  }
}
