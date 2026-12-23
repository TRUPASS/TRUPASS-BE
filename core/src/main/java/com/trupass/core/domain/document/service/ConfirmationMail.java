package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.config.TrupassProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/** 예약 확정 메일(취소한 여행이면 취소 메일)의 제목과 본문. 여행자 이름과 카드 정보는 본문에 적지 않는다(첨부 문서에만 있다). */
@Component
class ConfirmationMail {

  record Text(String subject, String plain, String html) {}

  private final boolean testNotice;
  private final String appUrl;

  ConfirmationMail(TrupassProperties properties) {
    this.testNotice = properties.documents().testNotice();
    this.appUrl = properties.documents().appUrl().strip();
  }

  Text write(BookedDetail detail) {
    CheckoutTrip trip = detail.booked().trip();
    var checkout = detail.booked().checkout();
    String title = trip.title();
    List<String> lines = new ArrayList<>();
    if (testNotice) {
      lines.add(TripDocumentWriter.TEST_NOTICE);
    }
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
    StringBuilder plain = new StringBuilder(heading).append("\n\n");
    StringBuilder html =
        new StringBuilder("<!DOCTYPE html><html lang=\"ko\"><body><h2>")
            .append(escape(heading))
            .append("</h2>");
    for (String line : lines) {
      plain.append(line).append('\n');
      html.append("<p>").append(escape(line)).append("</p>");
    }
    plain.append('\n').append(attached).append('\n');
    html.append("<p>").append(attached).append("</p>");
    if (!appUrl.isEmpty()) {
      String link = appUrl + "/trips/" + checkout.getId();
      plain.append("내 여행에서 보기: ").append(link).append('\n');
      html.append("<p><a href=\"").append(escape(link)).append("\">내 여행에서 보기</a></p>");
    }
    html.append("</body></html>");
    String subject = "[Trupass] " + (testNotice ? "(테스트) " : "") + heading;
    return new Text(subject, plain.toString(), html.toString());
  }

  private static String escape(String text) {
    return HtmlUtils.htmlEscape(text, "UTF-8");
  }
}
