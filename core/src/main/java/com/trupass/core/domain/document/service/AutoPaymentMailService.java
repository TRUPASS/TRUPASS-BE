package com.trupass.core.domain.document.service;

import com.trupass.core.domain.document.client.MailClient;
import com.trupass.core.domain.document.client.dto.MailClientReqDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * AI 자동 결제 메일. 확정된 예약이 없을 때 보내므로 여행 메일 대기열({@link DocumentMailSender})을 쓰지 않고 바로 보낸다. 부르는 쪽이 발송
 * 서비스가 받았는지 알아야 3분을 셀 수 있다. DB 트랜잭션 안에서 부르지 않는다.
 *
 * <p>여행자 이름과 여권 정보는 적지 않는다.
 */
@Service
public class AutoPaymentMailService {

  /**
   * 조합 안내.
   *
   * @param amount 결제할 금액(판매자 견적)
   * @param searchedAmount 견적이 검색에서 본 금액과 다르면 그 금액, 같으면 null
   * @param cancelToken 멈추기 링크에 넣을 토큰. 메일에만 적고 로그 · DB에 남기지 않는다
   */
  public record Notice(
      Long searchId,
      int versionNo,
      SelectedTrip trip,
      long amount,
      @Nullable Long searchedAmount,
      String currency,
      String cardCompany,
      String cardLast4,
      String cancelToken) {

    /** 토큰이 로그에 남지 않게 한다. */
    @Override
    public String toString() {
      return "Notice[searchId=" + searchId + "]";
    }
  }

  private final UserService userService;
  private final MailClient mailClient;
  private final boolean testNotice;
  private final String appUrl;

  public AutoPaymentMailService(
      UserService userService, MailClient mailClient, TrupassProperties properties) {
    this.userService = userService;
    this.mailClient = mailClient;
    this.testNotice = properties.documents().testNotice();
    this.appUrl = properties.documents().appUrl().strip();
  }

  /**
   * 조합 안내 메일을 보낸다.
   *
   * @throws GeneralException 탈퇴한 회원이면 {@code USER401_1}, 보내지 못하면 {@code DOCUMENT502_1} · {@code
   *     DOCUMENT503_1}
   */
  public void sendNotice(Long userId, Notice notice) {
    send(userId, write(notice));
  }

  private void send(Long userId, MailText text) {
    String to =
        userService
            .findMailAddress(userId)
            .orElseThrow(() -> new GeneralException(UserErrorCode.WITHDRAWN_USER));
    mailClient.send(
        new MailClientReqDTO.Mail(to, text.subject(), text.plain(), text.html(), List.of()));
  }

  MailText write(Notice notice) {
    SelectedTrip trip = notice.trip();
    SearchResDTO.CombinationFlight flight = trip.combination().flight();
    SearchResDTO.CombinationStay stay = trip.combination().stay();
    List<String> lines = new ArrayList<>();
    lines.add("이 메일을 보내고 3분 뒤 자동으로 결제합니다.");
    lines.add("가는 편: " + leg(flight.airlineName(), trip.outbound()));
    if (trip.inbound() != null) {
      lines.add("오는 편: " + leg(flight.airlineName(), trip.inbound()));
    }
    lines.add(
        "숙소: "
            + stay.hotelName()
            + ", "
            + TripDocumentWriter.date(trip.checkIn())
            + " ~ "
            + TripDocumentWriter.date(trip.checkOut())
            + " ("
            + stay.nights()
            + "박)");
    lines.add("인원: " + flight.passengerCount() + "명");
    lines.add("결제 금액: " + TripDocumentWriter.money(notice.amount(), notice.currency()));
    if (notice.searchedAmount() != null) {
      lines.add(
          "검색에서 본 금액은 "
              + TripDocumentWriter.money(notice.searchedAmount(), notice.currency())
              + "이었습니다. 판매자가 확정한 금액으로 결제합니다.");
    }
    lines.add("결제 카드: " + notice.cardCompany() + " (끝 4자리 " + notice.cardLast4() + ")");

    return MailText.of(
        title(trip) + " 조합을 3분 뒤 자동 결제합니다",
        lines,
        List.of(
            "결제를 원하지 않으면 3분 안에 아래 링크에서 멈춰 주세요. 로그인하지 않아도 됩니다.",
            "조합을 바꾸거나, 수정 요청을 보내거나, 직접 결제를 시작해도 자동 결제는 멈춥니다."),
        List.of(
            new MailText.Link(
                "자동 결제 멈추기", appUrl + "/auto-payment/stop#token=" + notice.cancelToken()),
            new MailText.Link("조합 보기", results(notice.searchId(), notice.versionNo()))),
        testNotice);
  }

  private String results(Long searchId, int versionNo) {
    return appUrl + "/results?searchId=" + searchId + "&versionNo=" + versionNo;
  }

  private static String title(SelectedTrip trip) {
    String name = trip.destinationName();
    int nights = trip.combination().stay().nights();
    return (name == null ? "여행" : name + " 여행") + " " + nights + "박 " + (nights + 1) + "일";
  }

  private static String leg(String airlineName, SearchResDTO.FlightLeg leg) {
    return airlineName
        + (leg.flightNo() == null ? "" : " " + leg.flightNo())
        + ", "
        + TripDocumentWriter.dateTime(leg.departingAt())
        + " "
        + TripDocumentWriter.airport(leg.origin())
        + " → "
        + TripDocumentWriter.dateTime(leg.arrivingAt())
        + " "
        + TripDocumentWriter.airport(leg.destination());
  }
}
