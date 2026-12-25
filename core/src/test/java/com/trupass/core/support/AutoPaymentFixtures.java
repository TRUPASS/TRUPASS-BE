package com.trupass.core.support;

import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.traveler.dto.TravelerReqDTO;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.domain.traveler.service.TravelerService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** 자동 결제 테스트가 쓰는 카드 · 결제 권한 · 여행자 · 조합. 테스트 클래스에 {@code @Import}해서 주입받는다. */
@TestComponent
public class AutoPaymentFixtures {
  public static final long FLIGHT_AMOUNT = 300_000;
  public static final long STAY_AMOUNT = 200_000;

  private final JdbcTemplate jdbc;
  private final PaymentMethodService paymentMethodService;
  private final TravelerService travelerService;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transaction;

  public AutoPaymentFixtures(
      JdbcTemplate jdbc,
      PaymentMethodService paymentMethodService,
      TravelerService travelerService,
      ApplicationEventPublisher events,
      TransactionTemplate transaction) {
    this.jdbc = jdbc;
    this.paymentMethodService = paymentMethodService;
    this.travelerService = travelerService;
    this.events = events;
    this.transaction = transaction;
  }

  public long card(long userId) {
    String customerKey = paymentMethodService.customerKey(userId);
    return paymentMethodService
        .register(userId, new PaymentMethodReqDTO.Register("bln_" + UUID.randomUUID(), customerKey))
        .paymentMethodId();
  }

  /** 서명 검증 없이 항공 · 숙소를 허용하는 결제 권한 행을 넣는다. 유효기간은 오늘(2026-12-01)부터 1년이다. */
  public long mandate(
      long userId, long cardId, long perPayment, long monthly, String approvalMode) {
    return jdbc.queryForObject(
        """
        INSERT INTO mandates (user_id, payment_method_id, signing_request_id, holder_name, holder_email,
            card_company, card_last4, per_payment_limit, monthly_limit, allow_flight, allow_stay,
            allow_experience, term_type, valid_from, valid_until, approval_mode, signed_payload,
            assertion, passkey_id, audit_location, audit_sha256, status, signed_at, created_at, updated_at)
        VALUES (?, ?, ?, '홍길동', 'hong@example.com', '목업카드', '1234', ?, ?, true, true, false,
            'ONE_YEAR', DATE '2026-12-01', DATE '2027-11-30', ?, '{}', '{}', 1, 'local://test',
            repeat('0', 64), 'ACTIVE', now(), now(), now())
        RETURNING id
        """,
        Long.class,
        userId,
        cardId,
        "sr_" + UUID.randomUUID(),
        perPayment,
        monthly,
        approvalMode);
  }

  /** 여권이 그날 만료되는 여행자. 날짜가 null이면 여권 정보가 없다. */
  public long traveler(long userId, LocalDate passportExpiresOn) {
    return travelerService
        .create(
            userId,
            new TravelerReqDTO.CreateTraveler(
                false,
                "홍길동",
                "HONG",
                "GILDONG",
                LocalDate.of(1990, 1, 1),
                TravelerGender.MALE,
                "KR",
                passportExpiresOn == null
                    ? null
                    : new TravelerReqDTO.TravelerPassport("M12345678", passportExpiresOn, "KR")))
        .travelerId();
  }

  /** 검색 결과를 적는 트랜잭션처럼, 상태를 바꾸며 끝났다고 알린다. */
  public void finishSearch(long searchId, SearchStatus status) {
    transaction.executeWithoutResult(tx -> {
      jdbc.update(
          "UPDATE search_versions SET status = ? WHERE search_id = ? AND version_no = 1",
          status.name(),
          searchId);
      events.publishEvent(new SearchFinishedEvent(searchId, 1, status));
    });
  }

  /** 도쿄 2박(2026-12-18 ~ 20), 항공 30만 원 + 숙소 20만 원. */
  public static SelectedTrip tokyo(long searchId, int passengers) {
    return new SelectedTrip(
        new SearchResDTO.Combination(
            1L,
            searchId,
            1,
            new SearchResDTO.CombinationFlight(
                10L, "대한항공", "KE703", "KE704", "ECONOMY", passengers),
            new SearchResDTO.CombinationStay(20L, "신주쿠 호텔", "스탠더드 트윈", 2, true, null, null, null),
            List.of(),
            FLIGHT_AMOUNT,
            STAY_AMOUNT,
            0,
            FLIGHT_AMOUNT + STAY_AMOUNT,
            null,
            null,
            "KRW",
            ClockOverride.T0,
            ClockOverride.T0),
        901L,
        "TYO",
        "도쿄",
        false,
        new SearchResDTO.FlightLeg(
            "ICN",
            "NRT",
            LocalDateTime.of(2026, 12, 18, 9, 10),
            LocalDateTime.of(2026, 12, 18, 11, 35),
            145,
            0,
            "KE 703"),
        new SearchResDTO.FlightLeg(
            "NRT",
            "ICN",
            LocalDateTime.of(2026, 12, 20, 18, 20),
            LocalDateTime.of(2026, 12, 20, 20, 55),
            155,
            0,
            "KE 704"),
        LocalDate.of(2026, 12, 18),
        LocalDate.of(2026, 12, 20),
        new SelectedTrip.SupplierOffer("DUFFEL_TEST", "off_1"),
        new SelectedTrip.SupplierOffer("LITEAPI_SANDBOX", "rate_1"));
  }
}
