package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.config.TrupassProperties;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 출발 전 안내 메일의 제목과 본문. 확정 메일처럼 여행자 이름과 카드 정보는 적지 않는다. */
@Component
class ReminderMail {
  private final boolean testNotice;
  private final String appUrl;

  ReminderMail(TrupassProperties properties) {
    this.testNotice = properties.documents().testNotice();
    this.appUrl = properties.documents().appUrl().strip();
  }

  /**
   * @param today 보내는 날(한국 날짜)
   * @param passportExpiring 입국일부터 6개월 안에 만료되는 여권이 있는가(국내 여행이면 false)
   */
  MailText write(BookedDetail detail, LocalDate today, boolean passportExpiring) {
    CheckoutTrip trip = detail.booked().trip();
    CheckoutTrip.Leg outbound = trip.getOutbound();
    CheckoutTrip.Stay stay = trip.getStay();
    long days = ChronoUnit.DAYS.between(today, trip.getStartDate());

    List<String> lines = new ArrayList<>();
    lines.add("출발: " + TripDocumentWriter.dateTime(outbound.departingAt()) + " (현지 시각)");
    lines.add(
        "구간: "
            + TripDocumentWriter.airport(outbound.origin())
            + " → "
            + TripDocumentWriter.airport(outbound.destination()));
    lines.add(
        "항공: "
            + trip.getAirlineName()
            + (outbound.flightNo() == null ? "" : " " + outbound.flightNo())
            + " (예약번호 "
            + TripDocumentWriter.bookingNo(detail, OfferCategory.FLIGHT)
            + ")");
    lines.add(
        "숙소: "
            + stay.hotelName()
            + ", 체크인 "
            + TripDocumentWriter.date(stay.checkIn())
            + " (예약번호 "
            + TripDocumentWriter.bookingNo(detail, OfferCategory.STAY)
            + ")");

    List<String> closing = new ArrayList<>();
    if (passportExpiring) {
      closing.add("입국일부터 6개월 안에 만료되는 여권이 있습니다. 입국할 수 있는 여권 유효기간은 나라마다 다르니 출발 전에 확인해 주세요.");
    }
    if (days > 1) {
      closing.add("예약은 출발 전날까지 내 여행에서 취소할 수 있습니다. 수수료는 취소하기 전에 보여 드립니다.");
    }
    closing.add("출발 시각과 탑승구는 바뀔 수 있으니 항공사 안내를 함께 확인해 주세요.");
    closing.add("항공 · 숙소 예약 확정서를 PDF로 첨부했습니다.");
    return MailText.of(
        trip.title() + (days <= 1 ? " 여행이 내일 시작됩니다" : " 여행이 " + days + "일 남았습니다"),
        lines,
        closing,
        MailText.tripLink(appUrl, trip.getCheckoutId()),
        testNotice);
  }
}
