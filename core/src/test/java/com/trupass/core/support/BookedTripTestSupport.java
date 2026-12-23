package com.trupass.core.support;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.repository.CheckoutTripRepository;
import java.time.LocalDate;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.JdbcTemplate;

/** 예약이 끝난 주문과 그 여행을 행으로 직접 넣는 도우미. 테스트 클래스에 {@code @Import}해서 주입받는다. */
@TestComponent
public class BookedTripTestSupport {
  private final JdbcTemplate jdbc;
  private final CheckoutTripRepository tripRepository;

  public BookedTripTestSupport(JdbcTemplate jdbc, CheckoutTripRepository tripRepository) {
    this.jdbc = jdbc;
    this.tripRepository = tripRepository;
  }

  /** {@code start}에 떠나 {@code nights}박 하고 돌아오는 주문과 그 여행. 2026-12-01 00:00(한국)에 승인했다. */
  public long trip(
      long userId, String status, @Nullable String failureCode, String start, int nights) {
    LocalDate from = LocalDate.parse(start);
    LocalDate to = from.plusDays(nights);
    Long card =
        jdbc.queryForObject(
            """
            INSERT INTO payment_methods (user_id, billing_key, card_company, card_type, card_last4,
                status, created_at, updated_at)
            VALUES (?, 'x', '목업카드', 'CREDIT', '1234', 'ACTIVE', now(), now()) RETURNING id
            """,
            Long.class,
            userId);
    long id =
        jdbc.queryForObject(
            """
            INSERT INTO checkouts (public_id, user_id, payment_method_id, payment_provider, order_name,
                total_amount, currency, status, failure_code, search_id, search_version_no,
                created_at, updated_at, approved_at)
            VALUES (?, ?, ?, 'mock', '도쿄 여행', 500000, 'KRW', 'DRAFT', ?, 900, 1,
                TIMESTAMPTZ '2026-11-30T14:00:00Z', now(), TIMESTAMPTZ '2026-11-30T14:59:00Z')
            RETURNING id
            """,
            Long.class,
            "co_" + UUID.randomUUID().toString().replace("-", ""),
            userId,
            card,
            failureCode);
    // 진행 중 주문은 한 사람에 하나라 상태를 나중에 바꾼다.
    jdbc.update("UPDATE checkouts SET status = ? WHERE id = ?", status, id);
    item(id, 1, "A", "FLIGHT", 300_000, "7K2M9Q");
    item(id, 2, "B", "STAY", 200_000, "2093115512");
    step(id, 3, "COLLECT", null, "trupass", "pay_1");
    tripRepository.save(
        new CheckoutTrip(
            id,
            901L,
            902L,
            "TYO",
            "도쿄",
            false,
            nights,
            2,
            "대한항공",
            "ECONOMY",
            new CheckoutTrip.Leg(
                "KE 703", "ICN", "NRT", from.atTime(9, 10), from.atTime(11, 35), 145, 0),
            new CheckoutTrip.Leg(
                "KE 704", "NRT", "ICN", to.atTime(18, 20), to.atTime(20, 55), 155, 0),
            new CheckoutTrip.Stay("신주쿠 호텔", null, null, null, null, true, from, to),
            "목업카드",
            "1234"));
    return id;
  }

  private void item(
      long checkoutId, int seq, String merchant, String category, long amount, String bookingNo) {
    Long itemId =
        jdbc.queryForObject(
            """
            INSERT INTO checkout_items (checkout_id, seq, merchant_id, offer_id, category, title,
                quantity, amount)
            VALUES (?, ?, ?, 'o', ?, ?, 1, ?) RETURNING id
            """,
            Long.class,
            checkoutId,
            seq,
            merchant,
            category,
            category,
            amount);
    step(checkoutId, 3 + seq, "CONFIRM", itemId, merchant, bookingNo);
  }

  private void step(
      long checkoutId, int seq, String type, Long itemId, String merchant, String externalId) {
    jdbc.update(
        """
        INSERT INTO checkout_steps (checkout_id, seq, step_type, item_id, merchant_id, status,
            idempotency_key, amount, external_id, attempts, outcome_unknown, compensation_attempts,
            updated_at)
        VALUES (?, ?, ?, ?, ?, 'SUCCEEDED', ?, 1, ?, 1, false, 0, TIMESTAMPTZ '2026-11-30T15:00:05Z')
        """,
        checkoutId,
        seq,
        type,
        itemId,
        merchant,
        UUID.randomUUID().toString(),
        externalId);
  }

  /** 그 주문의 여행자. 여권번호는 읽으면 복호화에 실패하는 값이라, 이름만 읽는지도 함께 확인된다. */
  public void traveler(
      long checkoutId, int seq, @Nullable String nameKo, String familyName, String givenName) {
    jdbc.update(
        """
        INSERT INTO checkout_travelers (checkout_id, seq, traveler_id, name_ko, family_name,
            given_name, birth_date, gender, nationality, passport_number,
            passport_expires_on, passport_issuing_country)
        VALUES (?, ?, 1, ?, ?, ?, DATE '1990-01-02', 'MALE', 'KR', 'not-encrypted',
            DATE '2030-01-01', 'KR')
        """,
        checkoutId,
        seq,
        nameKo,
        familyName,
        givenName);
  }
}
