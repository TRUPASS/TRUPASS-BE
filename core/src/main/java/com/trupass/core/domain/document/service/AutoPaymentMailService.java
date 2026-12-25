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

  /** 결제하지 못했을 때 돈이 어떻게 됐는지. */
  public enum Money {
    /** 빠지지 않았다. */
    NOT_CHARGED,
    /** 결제했다가 모두 돌려줬다. */
    REFUNDED,
    /** 운영자가 확인한다. */
    UNDER_REVIEW
  }

  /**
   * 결제하지 못함.
   *
   * @param checkoutId 주문을 만들기 전에 끝났으면 null
   * @param orderName 견적을 받기 전에 끝났으면 {@code amount} · {@code currency}와 함께 null
   * @param reason 까닭(문장)
   * @param hasCombination 직접 결제할 조합이 있는가. 검색이 실패했으면 false
   */
  public record NotPaid(
      Long searchId,
      int versionNo,
      @Nullable Long checkoutId,
      @Nullable String orderName,
      @Nullable Long amount,
      @Nullable String currency,
      String reason,
      Money money,
      boolean hasCombination) {}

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

  /**
   * 결제하지 못했다는 메일을 보낸다.
   *
   * @throws GeneralException {@link #sendNotice}와 같다
   */
  public void sendNotPaid(Long userId, NotPaid notPaid) {
    send(userId, write(notPaid));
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

  MailText write(NotPaid notPaid) {
    boolean underReview = notPaid.money() == Money.UNDER_REVIEW;
    List<String> lines = new ArrayList<>();
    if (notPaid.orderName() != null) {
      lines.add("주문: " + notPaid.orderName());
      lines.add("확정 금액: " + TripDocumentWriter.money(notPaid.amount(), notPaid.currency()));
    }
    lines.add("이유: " + notPaid.reason());
    lines.add(
        switch (notPaid.money()) {
          case NOT_CHARGED -> "카드에서 돈이 빠지지 않았습니다.";
          case REFUNDED -> "결제한 금액은 모두 환불했습니다. 카드사에 따라 며칠 걸릴 수 있습니다.";
          case UNDER_REVIEW -> "결제와 예약, 환불을 운영자가 확인하고 있습니다.";
        });

    if (underReview) {
      return MailText.of(
          "AI 자동 결제를 확인하고 있습니다",
          lines,
          List.of("확인이 끝날 때까지 같은 여행을 다시 결제하지 마세요."),
          List.of(
              new MailText.Link(
                  "진행 상태 보기", appUrl + "/pay/processing?checkoutId=" + notPaid.checkoutId())),
          testNotice);
    }
    return MailText.of(
        "AI 자동 결제를 하지 못했습니다",
        lines,
        List.of(
            notPaid.hasCombination()
                ? "자동으로 다시 결제하지 않습니다. 원하면 조합을 확인하고 직접 결제해 주세요."
                : "자동으로 다시 결제하지 않습니다. 원하면 다시 검색해 주세요."),
        List.of(
            notPaid.hasCombination()
                ? new MailText.Link(
                    "조합 보고 직접 결제하기", results(notPaid.searchId(), notPaid.versionNo()))
                : new MailText.Link("다시 검색하기", appUrl + "/search")),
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
