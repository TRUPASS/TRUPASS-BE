package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.document.service.MailSheet.Flight;
import com.trupass.core.domain.document.service.MailSheet.Tone;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.config.TrupassProperties;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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
    CheckoutTrip.Stay stay = trip.getStay();
    long days = ChronoUnit.DAYS.between(today, trip.getStartDate());
    boolean tomorrow = days <= 1;

    MailSheet sheet =
        new MailSheet(
            Tone.INFO,
            tomorrow ? "내일 출발" : "출발 " + days + "일 전",
            trip.title() + (tomorrow ? " 여행이 내일 시작됩니다" : " 여행이 " + days + "일 남았습니다"),
            "항공 · 숙소 예약 확정서를 PDF로 첨부했습니다.");
    sheet.flight(Flight.of("가는 편", trip.getAirlineName(), trip.getOutbound()));
    sheet.row(
        "항공",
        trip.getAirlineName(),
        "예약번호 " + TripDocumentWriter.bookingNo(detail, OfferCategory.FLIGHT));
    sheet.row(
        "숙소",
        stay.hotelName(),
        "체크인 "
            + TripDocumentWriter.date(stay.checkIn())
            + ", 예약번호 "
            + TripDocumentWriter.bookingNo(detail, OfferCategory.STAY));
    if (passportExpiring) {
      sheet.warning("입국일부터 6개월 안에 만료되는 여권이 있습니다. 입국할 수 있는 여권 유효기간은 나라마다 다르니 출발 전에 확인해 주세요.");
    }
    sheet.button("내 여행에서 보기", MailText.tripLink(appUrl, trip.getCheckoutId()));
    if (!tomorrow) {
      sheet.note("예약은 출발 전날까지 내 여행에서 취소할 수 있습니다. 수수료는 취소하기 전에 보여 드립니다.");
    }
    sheet.note("출발 · 도착 시각은 공항 현지 시각입니다. 출발 시각과 탑승구는 바뀔 수 있으니 항공사 안내를 함께 확인해 주세요.");
    return sheet.toText(testNotice);
  }
}
