package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.document.service.MailSheet.Flight;
import com.trupass.core.domain.document.service.MailSheet.Tone;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.config.TrupassProperties;
import org.springframework.stereotype.Component;

/** 예약 확정 메일(취소한 여행이면 취소 메일)의 제목과 본문. 여행자 이름과 카드 정보는 본문에 적지 않는다(첨부 문서에만 있다). */
@Component
class ConfirmationMail {

  private final boolean testNotice;
  private final String appUrl;

  ConfirmationMail(TrupassProperties properties) {
    this.testNotice = properties.documents().testNotice();
    this.appUrl = properties.documents().appUrl().strip();
  }

  MailText write(BookedDetail detail) {
    MailSheet sheet = detail.booked().cancelled() ? cancelled(detail) : confirmed(detail);
    sheet.button("내 여행에서 보기", MailText.tripLink(appUrl, detail.booked().checkout().getId()));
    return sheet.toText(testNotice);
  }

  private static MailSheet confirmed(BookedDetail detail) {
    CheckoutTrip trip = detail.booked().trip();
    MailSheet sheet =
        new MailSheet(
            Tone.GOOD,
            "예약 확정",
            trip.title() + " 예약이 확정됐습니다",
            "결제 영수증과 항공 · 숙소 예약 확정서를 PDF로 첨부했습니다.");
    sheet.flight(Flight.of("가는 편", trip.getAirlineName(), trip.getOutbound()));
    if (trip.getInbound() != null) {
      sheet.flight(Flight.of("오는 편", trip.getAirlineName(), trip.getInbound()));
    }
    summary(sheet, detail);
    sheet.total("결제 금액", money(detail, detail.booked().checkout().getTotalAmount()));
    return sheet;
  }

  private static MailSheet cancelled(BookedDetail detail) {
    Checkout checkout = detail.booked().checkout();
    long refunded = checkout.getRefundedAmount();
    MailSheet sheet =
        new MailSheet(
            Tone.MUTED,
            "예약 취소",
            detail.booked().trip().title() + " 예약이 취소됐습니다",
            "환불은 결제한 카드로 처리되며, 카드사에 따라 며칠 걸릴 수 있습니다. 환불 내역이 있는 영수증을 PDF로 첨부했습니다.");
    summary(sheet, detail);
    sheet.row("결제 금액", money(detail, checkout.getTotalAmount()));
    sheet.row("취소 수수료", money(detail, checkout.getTotalAmount() - refunded));
    sheet.total("환불 금액", money(detail, refunded));
    return sheet;
  }

  private static void summary(MailSheet sheet, BookedDetail detail) {
    CheckoutTrip trip = detail.booked().trip();
    sheet.row("주문번호", detail.booked().checkout().orderNo());
    sheet.row(
        "여행 기간",
        TripDocumentWriter.date(trip.getStartDate())
            + " ~ "
            + TripDocumentWriter.date(trip.getEndDate()));
    sheet.row(
        "항공",
        trip.getAirlineName(),
        "예약번호 " + TripDocumentWriter.bookingNo(detail, OfferCategory.FLIGHT));
    sheet.row(
        "숙소",
        trip.getStay().hotelName(),
        "예약번호 " + TripDocumentWriter.bookingNo(detail, OfferCategory.STAY));
  }

  private static String money(BookedDetail detail, long amount) {
    return TripDocumentWriter.money(amount, detail.booked().checkout().getCurrency());
  }
}
