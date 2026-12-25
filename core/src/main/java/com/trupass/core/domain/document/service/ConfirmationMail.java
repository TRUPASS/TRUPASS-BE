package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.config.TrupassProperties;
import java.util.ArrayList;
import java.util.List;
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
    CheckoutTrip trip = detail.booked().trip();
    var checkout = detail.booked().checkout();
    String title = trip.title();
    List<String> lines = new ArrayList<>();
    lines.add("주문번호: " + checkout.orderNo());
    lines.add(
        "여행 기간: "
            + TripDocumentWriter.date(trip.getStartDate())
            + " ~ "
            + TripDocumentWriter.date(trip.getEndDate()));
    lines.add(
        "항공: "
            + trip.getAirlineName()
            + " (예약번호 "
            + TripDocumentWriter.bookingNo(detail, OfferCategory.FLIGHT)
            + ")");
    lines.add(
        "숙소: "
            + trip.getStay().hotelName()
            + " (예약번호 "
            + TripDocumentWriter.bookingNo(detail, OfferCategory.STAY)
            + ")");
    lines.add(
        "결제 금액: " + TripDocumentWriter.money(checkout.getTotalAmount(), checkout.getCurrency()));

    boolean cancelled = detail.booked().cancelled();
    if (cancelled) {
      long refunded = checkout.getRefundedAmount();
      lines.add("환불 금액: " + TripDocumentWriter.money(refunded, checkout.getCurrency()));
      lines.add(
          "취소 수수료: "
              + TripDocumentWriter.money(
                  checkout.getTotalAmount() - refunded, checkout.getCurrency()));
    }

    String heading = title + (cancelled ? " 예약이 취소됐습니다" : " 예약이 확정됐습니다");
    String attached =
        cancelled
            ? "환불은 결제한 카드로 처리되며, 카드사에 따라 며칠 걸릴 수 있습니다. 환불 내역이 있는 영수증을 PDF로 첨부했습니다."
            : "결제 영수증과 항공 · 숙소 예약 확정서를 PDF로 첨부했습니다.";
    return MailText.of(
        heading, lines, List.of(attached), MailText.tripLink(appUrl, checkout.getId()), testNotice);
  }
}
