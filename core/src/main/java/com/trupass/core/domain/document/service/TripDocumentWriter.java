package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedItem;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTraveler;
import com.trupass.core.domain.document.entity.enums.DocumentType;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.search.service.AirportNames;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * 여행 문서를 PDF로 만든다. 저장하지 않고 부를 때마다 주문에 복사해 둔 값으로 다시 만든다(취소하기 전까지 내용이 같다). 취소한 여행의 영수증에는 환불 내역을 함께
 * 적는다. 여권 정보와 생년월일은 적지 않는다.
 */
@Component
class TripDocumentWriter {
  static final String TEST_NOTICE = "테스트 문서입니다. 실제 결제 · 예약이 아니므로 탑승 · 투숙 · 증빙에 쓸 수 없습니다.";

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("yyyy년 M월 d일 (E)", Locale.KOREAN);
  private static final DateTimeFormatter DATE_TIME =
      DateTimeFormatter.ofPattern("yyyy년 M월 d일 (E) HH:mm", Locale.KOREAN);

  private final boolean testNotice;

  TripDocumentWriter(TrupassProperties properties) {
    this.testNotice = properties.documents().testNotice();
  }

  /** {@code types}를 순서대로 한 파일에 담는다. 문서마다 새 장에서 시작한다. */
  byte[] write(BookedDetail detail, List<BookedTraveler> travelers, List<DocumentType> types) {
    Checkout checkout = detail.booked().checkout();
    try (PdfSheet sheet = new PdfSheet("Trupass " + checkout.orderNo())) {
      for (DocumentType type : types) {
        sheet.page(type.title());
        if (testNotice) {
          sheet.warning(TEST_NOTICE);
        }
        sheet.row("주문번호", checkout.orderNo());
        sheet.row("여행", detail.booked().trip().title());
        switch (type) {
          case RECEIPT -> receipt(sheet, detail);
          case FLIGHT -> flight(sheet, detail, travelers);
          case STAY -> stay(sheet, detail, travelers);
        }
      }
      return sheet.toBytes();
    }
  }

  private static void receipt(PdfSheet sheet, BookedDetail detail) {
    Checkout checkout = detail.booked().checkout();
    CheckoutTrip trip = detail.booked().trip();
    Instant paidAt = detail.paidAt();
    sheet.row("결제일시", paidAt == null ? "-" : DATE_TIME.format(paidAt.atZone(SEOUL)) + " (한국 시간)");
    sheet.row("결제수단", trip.getCardCompany() + " **** " + trip.getCardLast4());
    sheet.section("결제 내역");
    for (BookedItem item : detail.items()) {
      sheet.row(
          label(item.category()),
          money(item.amount(), checkout.getCurrency()) + "  " + item.title());
    }
    sheet.rule();
    sheet.strongRow("합계", money(checkout.getTotalAmount(), checkout.getCurrency()));
    if (detail.booked().cancelled()) {
      long refunded = checkout.getRefundedAmount();
      sheet.section("취소 · 환불");
      sheet.row("취소일시", DATE_TIME.format(checkout.getCancelledAt().atZone(SEOUL)) + " (한국 시간)");
      for (BookedItem item : detail.items()) {
        long itemRefund = item.refundedAmount() == null ? 0 : item.refundedAmount();
        sheet.row(
            label(item.category()) + " 수수료",
            money(item.amount() - itemRefund, checkout.getCurrency()));
      }
      sheet.rule();
      sheet.strongRow("환불 금액", money(refunded, checkout.getCurrency()));
      sheet.row("남은 결제", money(checkout.getTotalAmount() - refunded, checkout.getCurrency()));
    }
    sheet.section("안내");
    sheet.note("Trupass 주문의 결제 내역을 확인하는 문서입니다. 세금계산서 · 현금영수증 · 카드 매출전표를 대신하지 않습니다.");
  }

  private static void flight(PdfSheet sheet, BookedDetail detail, List<BookedTraveler> travelers) {
    CheckoutTrip trip = detail.booked().trip();
    sheet.strongRow("예약번호", bookingNo(detail, OfferCategory.FLIGHT));
    sheet.row("항공사", trip.getAirlineName());
    sheet.row("좌석 등급", cabin(trip.getCabinClass()));
    leg(sheet, "가는 편", trip.getOutbound());
    if (trip.getInbound() != null) {
      leg(sheet, "오는 편", trip.getInbound());
    }
    travelers(sheet, "탑승객", travelers);
    sheet.section("안내");
    sheet.note("출발 · 도착 시각은 공항 현지 시각입니다.");
    sheet.note("탑승권이 아닙니다. 항공사에서 예약번호로 체크인하고 탑승권을 받으세요.");
  }

  private static void leg(PdfSheet sheet, String title, CheckoutTrip.Leg leg) {
    sheet.section(title);
    if (leg.flightNo() != null) {
      sheet.row("편명", leg.flightNo());
    }
    sheet.row("출발", airport(leg.origin()) + "  " + dateTime(leg.departingAt()));
    sheet.row("도착", airport(leg.destination()) + "  " + dateTime(leg.arrivingAt()));
    String stops = leg.stops() == 0 ? "직항" : "경유 " + leg.stops() + "회";
    Integer minutes = leg.durationMinutes();
    sheet.row("소요", minutes == null ? stops : duration(minutes) + " · " + stops);
  }

  private static void stay(PdfSheet sheet, BookedDetail detail, List<BookedTraveler> travelers) {
    CheckoutTrip trip = detail.booked().trip();
    CheckoutTrip.Stay stay = trip.getStay();
    sheet.strongRow("예약번호", bookingNo(detail, OfferCategory.STAY));
    sheet.section("숙소");
    sheet.row("이름", stay.hotelName());
    if (stay.address() != null) {
      sheet.row("주소", stay.address());
    }
    if (stay.roomType() != null) {
      sheet.row("객실", stay.roomType());
    }
    sheet.row("체크인", date(stay.checkIn()));
    sheet.row("체크아웃", date(stay.checkOut()));
    sheet.row("숙박", trip.getNights() + "박 · " + trip.getTravelerCount() + "명");
    sheet.row("조식", stay.breakfastIncluded() ? "포함" : "불포함");
    travelers(sheet, "투숙객", travelers);
    sheet.section("안내");
    sheet.note("체크인 · 체크아웃 시각은 숙소에 확인하세요.");
  }

  private static void travelers(PdfSheet sheet, String title, List<BookedTraveler> travelers) {
    if (travelers.isEmpty()) {
      return;
    }
    sheet.section(title);
    for (int i = 0; i < travelers.size(); i++) {
      BookedTraveler t = travelers.get(i);
      String name = t.familyName() + " / " + t.givenName();
      sheet.row(title + " " + (i + 1), t.nameKo() == null ? name : name + " (" + t.nameKo() + ")");
    }
  }

  private static String label(OfferCategory category) {
    return switch (category) {
      case FLIGHT -> "항공";
      case STAY -> "숙소";
      case EXPERIENCE -> "체험";
    };
  }

  static String bookingNo(BookedDetail detail, OfferCategory category) {
    return detail.items().stream()
        .filter(i -> i.category() == category && i.bookingNo() != null)
        .map(BookedItem::bookingNo)
        .findFirst()
        .orElse("-");
  }

  static String date(LocalDate date) {
    return DATE.format(date);
  }

  private static String dateTime(LocalDateTime at) {
    return DATE_TIME.format(at);
  }

  private static String airport(String code) {
    @Nullable String name = AirportNames.nameOf(code);
    return name == null || name.equals(code) ? code : name + " (" + code + ")";
  }

  private static String duration(int minutes) {
    return minutes < 60 ? minutes + "분" : minutes / 60 + "시간 " + minutes % 60 + "분";
  }

  private static String cabin(String cabinClass) {
    return switch (cabinClass.toUpperCase(Locale.ROOT)) {
      case "ECONOMY" -> "이코노미";
      case "PREMIUM_ECONOMY" -> "프리미엄 이코노미";
      case "BUSINESS" -> "비즈니스";
      case "FIRST" -> "퍼스트";
      default -> cabinClass;
    };
  }

  static String money(long amount, String currency) {
    String number = String.format(Locale.ROOT, "%,d", amount);
    return currency.equals("KRW") ? number + "원" : number + " " + currency;
  }
}
